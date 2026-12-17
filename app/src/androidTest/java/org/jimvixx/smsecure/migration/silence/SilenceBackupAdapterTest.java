/*
 * Copyright (C) 2026 Jimvixx
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.jimvixx.smsecure.migration.silence;

import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.jimvixx.smsecure.database.EncryptedBackupExporter;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SilenceBackupAdapterTest {
  private static final String LEGACY = "shared_prefs/org.smssecure.smssecure_preferences.xml";
  private static final String TARGET = "shared_prefs/org.jimvixx.smsecure_preferences.xml";
  private final Uri tree = DocumentsContract.buildTreeDocumentUri(SilenceExportTestProvider.AUTHORITY, "SilenceExport");
  private File root;
  private Context context;
  private Bundle files;
  private ArrayList<String> directories;

  @Before public void setUp() throws Exception {
    Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
    root = File.createTempFile("adapter-test-", "", base.getCacheDir());
    assertTrue(root.delete()); assertTrue(root.mkdir());
    context = new ContextWrapper(base) {
      private File dir(String name) { File file = new File(root, name); file.mkdirs(); return file; }
      @Override public File getFilesDir() { return dir("files"); }
      @Override public File getCacheDir() { return dir("cache"); }
      @Override public File getNoBackupFilesDir() { return dir("no_backup"); }
    };
    directories = new ArrayList<>(Arrays.asList("files", "files/sessions-v2", "databases", "shared_prefs"));
    files = new Bundle();
    files.putByteArray("databases/messages.db", new byte[]{0, 1, -1, 42});
    files.putByteArray(LEGACY, "<map/>".getBytes(StandardCharsets.UTF_8));
    files.putByteArray("shared_prefs/SecureSMS-Preferences.xml", "<map>keys</map>".getBytes(StandardCharsets.UTF_8));
    files.putByteArray("files/blob", new byte[]{4, 0, 7});
    files.putByteArray("files/sessions-v2/44.1", new byte[]{-1, 0, 9});
    files.putByteArray("files/org.smssecure.smssecure_preferences.xml", new byte[]{10});
    files.putByteArray("files/empty", new byte[0]);
    configure("");
  }

  @After public void tearDown() {
    Thread.interrupted();
    delete(root);
  }

  private void configure(String fault) {
    Bundle config = new Bundle(); config.putBundle("files", files);
    config.putStringArrayList("directories", directories); config.putString("fault", fault);
    context.getContentResolver().call(Uri.parse("content://" + SilenceExportTestProvider.AUTHORITY), "configure", null, config);
  }

  @Test public void normalizesRootAndOnlyRenamesLegacyPreferencesPreservingEveryByte() throws Exception {
    File archive = SilenceBackupAdapter.createArchive(context, tree);
    Map<String, byte[]> actual = unzip(archive);
    assertEquals(files.size() + directories.size(), actual.size());
    for (String dir : directories) assertTrue(actual.containsKey(dir + "/"));
    for (String path : files.keySet()) assertArrayEquals(files.getByteArray(path), actual.get(path.equals(LEGACY) ? TARGET : path));
    assertFalse(actual.containsKey(LEGACY));
    for (String path : actual.keySet()) assertFalse(path.startsWith("SilenceExport/"));
    // Re-read the provider: the adapter must not rename or write anything in the source.
    File second = SilenceBackupAdapter.createArchive(context, tree);
    Map<String, byte[]> again = unzip(second);
    for (String path : actual.keySet()) assertArrayEquals(actual.get(path), again.get(path));
    assertFalse(archive.exists()); assertTrue(second.delete()); assertNoArchive();
  }

  @Test public void archiveExcludesOnlyNamedJobQueuesAndSidecars() throws Exception {
    for (String queue : new String[]{"_jobqueue-SilenceJobs", "_jobqueue-SMSecureJobs"}) {
      for (String suffix : new String[]{"", "-wal", "-shm", "-journal"})
        files.putByteArray("databases/" + queue + suffix, new byte[]{1});
    }
    files.putByteArray("databases/SMSecureJobs-other", new byte[]{2});
    configure("");
    File archive=SilenceBackupAdapter.createArchive(context,tree);
    try {
      Map<String,byte[]> actual=unzip(archive);
      for (String queue : new String[]{"_jobqueue-SilenceJobs", "_jobqueue-SMSecureJobs"})
        for (String suffix : new String[]{"", "-wal", "-shm", "-journal"})
          assertFalse(actual.containsKey("databases/" + queue + suffix));
      assertArrayEquals(new byte[]{2},actual.get("databases/SMSecureJobs-other"));
      assertArrayEquals(files.getByteArray("databases/messages.db"),actual.get("databases/messages.db"));
    } finally { assertTrue(archive.delete()); }
  }

  @Test public void copiedWalSurvivesPreparedStageTransformApplyAndReopen() throws Exception {
    // All restore destinations are synthetic children of the isolated wrapper root.
    String rootPath=root.getCanonicalPath()+File.separator;
    for (File target : new File[]{context.getFilesDir(),context.getNoBackupFilesDir(),new File(root,"databases"),new File(root,"shared_prefs")})
      assertTrue(target.getCanonicalPath().startsWith(rootPath));
    File sourceDir=new File(root,"wal-source"); assertTrue(sourceDir.mkdir());
    File source=new File(sourceDir,"messages.db");
    byte[] mainBytes, walBytes, shmBytes;
    try (android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(source,null)) {
      assertTrue(db.enableWriteAheadLogging());
      db.execSQL("CREATE TABLE recipient_preferences (default_subscription_id INTEGER)");
      db.execSQL("CREATE TABLE synthetic_messages (subscription_id INTEGER, body TEXT)");
      try (Cursor checkpoint=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)) { assertTrue(checkpoint.moveToFirst()); assertEquals(0,checkpoint.getInt(0)); }
      db.execSQL("INSERT INTO recipient_preferences VALUES (1), (2)");
      db.execSQL("INSERT INTO synthetic_messages VALUES (1, 'wal-only')");
      File wal=new File(sourceDir,"messages.db-wal"), shm=new File(sourceDir,"messages.db-shm");
      assertTrue(wal.isFile()); assertTrue(wal.length() > 32); assertTrue(shm.isFile());
      mainBytes=read(source); walBytes=read(wal); shmBytes=read(shm);
    }
    // The independently copied main database cannot see the rows without its WAL.
    File proofDir=new File(root,"wal-proof"); assertTrue(proofDir.mkdir());
    File proof=new File(proofDir,"messages.db"); try (FileOutputStream out=new FileOutputStream(proof)) { out.write(mainBytes); }
    try (android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(proof.getAbsolutePath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
         Cursor c=db.rawQuery("SELECT count(*) FROM synthetic_messages",null)) { assertTrue(c.moveToFirst()); assertEquals(0,c.getInt(0)); }
    String xml="<map><int name='last_app_subscription_id' value='3'/><string name='icc_id_for_app_subscription_id_1'>synthetic</string><string name='number_for_app_subscription_id_1'>number</string><string name='number_for_app_subscription_id_19'>inactive</string><string name='pref_subscriptions'>saved &amp; kept</string><boolean name='flag' value='true'/><long name='long' value='17'/><float name='float' value='1.5'/><set name='set'><string>one</string><string>two &amp; three</string></set></map>";
    byte[] secure={4,5}, session={6,7};
    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
    try (java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(bytes)) {
      zipEntry(zip,"databases/messages.db",mainBytes); zipEntry(zip,"databases/messages.db-wal",walBytes);
      zipEntry(zip,"databases/messages.db-shm",shmBytes); zipEntry(zip,TARGET,xml.getBytes(StandardCharsets.UTF_8));
      zipEntry(zip,"shared_prefs/SecureSMS-Preferences.xml",secure); zipEntry(zip,"files/sessions-v2/1.1",session);
    }
    EncryptedBackupExporter.stagePreparedImport(context,new java.io.ByteArrayInputStream(bytes.toByteArray()),
        stage -> SilenceBackupAdapter.applyConfirmedAssociation(stage,7,1,19));
    assertTrue(new File(context.getNoBackupFilesDir(),"pending_encrypted_restore.marker").isFile());
    assertTrue(EncryptedBackupExporter.applyPendingRestoreIfAny(context));
    assertFalse(new File(context.getNoBackupFilesDir(),"pending_encrypted_restore.marker").exists());
    File restoredPrefs=new File(root,TARGET);
    Map<String,Object> expected=new HashMap<>();
    expected.put("last_app_subscription_id",19); expected.put("app_subscription_id_for_device_subscription_id_7",1);
    expected.put("icc_id_for_app_subscription_id_1","synthetic"); expected.put("number_for_app_subscription_id_1","number");
    expected.put("number_for_app_subscription_id_19","inactive"); expected.put("pref_subscriptions","saved & kept");
    expected.put("flag",true); expected.put("long",17L); expected.put("float",1.5f);
    expected.put("set",new java.util.HashSet<>(Arrays.asList("one","two & three")));
    assertEquals(expected,readTypedPreferences(restoredPrefs));
    assertArrayEquals(secure,read(new File(root,"shared_prefs/SecureSMS-Preferences.xml")));
    assertArrayEquals(session,read(new File(root,"files/sessions-v2/1.1")));
    File restored=new File(root,"databases/messages.db");
    try (android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(restored.getAbsolutePath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
         Cursor cursor=db.rawQuery("SELECT default_subscription_id FROM recipient_preferences ORDER BY rowid",null)) {
      assertTrue(cursor.moveToNext()); assertEquals(-1,cursor.getInt(0));
      assertTrue(cursor.moveToNext()); assertEquals(2,cursor.getInt(0)); assertFalse(cursor.moveToNext());
      try (Cursor history=db.rawQuery("SELECT subscription_id,body FROM synthetic_messages",null)) {
        assertTrue(history.moveToFirst()); assertEquals(1,history.getInt(0)); assertEquals("wal-only",history.getString(1)); assertFalse(history.moveToNext());
      }
    }
  }

  private static void zipEntry(java.util.zip.ZipOutputStream zip,String path,byte[] data) throws IOException {
    zip.putNextEntry(new java.util.zip.ZipEntry(path)); zip.write(data); zip.closeEntry();
  }

  private static Map<String,Object> readTypedPreferences(File file) throws Exception {
    Map<String,Object> result=new HashMap<>();
    org.xmlpull.v1.XmlPullParser parser=android.util.Xml.newPullParser();
    try (FileInputStream input=new FileInputStream(file)) {
      parser.setInput(input,null);
      while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
        if (parser.getEventType() != org.xmlpull.v1.XmlPullParser.START_TAG || parser.getDepth()!=2) continue;
        String type=parser.getName(), key=parser.getAttributeValue(null,"name"), value=parser.getAttributeValue(null,"value");
        Object parsed;
        if ("string".equals(type)) parsed=parser.nextText();
        else if ("int".equals(type)) parsed=Integer.valueOf(value);
        else if ("long".equals(type)) parsed=Long.valueOf(value);
        else if ("float".equals(type)) parsed=Float.valueOf(value);
        else if ("boolean".equals(type)) parsed=Boolean.valueOf(value);
        else if ("set".equals(type)) {
          java.util.Set<String> set=new java.util.HashSet<>();
          while (parser.next() != org.xmlpull.v1.XmlPullParser.END_TAG || parser.getDepth()!=2) {
            if (parser.getEventType()==org.xmlpull.v1.XmlPullParser.START_TAG && parser.getDepth()==3) {
              assertEquals("string",parser.getName()); assertTrue(set.add(parser.nextText()));
            }
          }
          parsed=set;
        } else throw new AssertionError("Unexpected preference type: "+type);
        assertNotNull(key); assertNull(result.put(key,parsed));
      }
    }
    return result;
  }

  @Test public void malformedDatabaseAndRecipientTriggerDoNotPublishMarker() throws Exception {
    File destinationDb=new File(root,"databases/messages.db"); assertTrue(destinationDb.getParentFile().mkdirs());
    try (FileOutputStream out=new FileOutputStream(destinationDb)) { out.write(new byte[]{8,9}); }
    File destinationPrefs=new File(root,TARGET); assertTrue(destinationPrefs.getParentFile().mkdirs());
    try (FileOutputStream out=new FileOutputStream(destinationPrefs)) { out.write(new byte[]{5,6}); }
    File dbFile=new File(root,"trigger.db");
    try (android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile,null)) {
      db.execSQL("CREATE TABLE recipient_preferences (default_subscription_id INTEGER)");
      db.execSQL("CREATE TRIGGER unexpected AFTER UPDATE ON recipient_preferences BEGIN SELECT 1; END");
    }
    for (byte[] database : new byte[][]{read(dbFile),new byte[]{1,2,3}}) {
      ByteArrayOutputStream bytes=new ByteArrayOutputStream();
      try (java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(bytes)) {
        zip.putNextEntry(new java.util.zip.ZipEntry("databases/messages.db")); zip.write(database); zip.closeEntry();
        zip.putNextEntry(new java.util.zip.ZipEntry(TARGET)); zip.write("<map/>".getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
      }
      try {
        EncryptedBackupExporter.stagePreparedImport(context,new java.io.ByteArrayInputStream(bytes.toByteArray()),
            stage -> SilenceBackupAdapter.applyConfirmedAssociation(stage,7,1,19));
        fail("Invalid staged database must be rejected");
      } catch (IOException expected) { }
      assertFalse(new File(context.getNoBackupFilesDir(),"pending_encrypted_restore.marker").exists());
      assertFalse(new File(context.getNoBackupFilesDir(),"restore_staging").exists());
      assertArrayEquals(new byte[]{8,9},read(destinationDb)); assertArrayEquals(new byte[]{5,6},read(destinationPrefs));
    }
  }

  @Test public void isolatedMetadataPreparationKeepsOperationsAndSourceSeparate() throws Exception {
    byte[] defaults="<map><string name='icc_id_for_app_subscription_id_1'>synthetic</string></map>".getBytes(StandardCharsets.UTF_8);
    byte[] secure="<map><string name='pref_identity_public_curve25519_1'>p</string><string name='pref_identity_private_curve25519_1'>q</string></map>".getBytes(StandardCharsets.UTF_8);
    files.putByteArray(LEGACY,defaults); files.putByteArray("shared_prefs/SecureSMS-Preferences.xml",secure); configure("");
    try (SilenceBackupAdapter.PreparedMetadata first=SilenceBackupAdapter.prepareWithMetadata(context,tree);
         SilenceBackupAdapter.PreparedMetadata second=SilenceBackupAdapter.prepareWithMetadata(context,tree)) {
      assertArrayEquals(defaults,first.observation().snapshot.file(TARGET));
      assertArrayEquals(secure,first.observation().snapshot.file("shared_prefs/SecureSMS-Preferences.xml"));
      assertNull(first.observation().snapshot.file("files/sessions-v2/44.1"));
      assertEquals(org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner.Presence.PRESENT,first.observation().backup.namespaces.get(1).sessions);
      File legacyArchive=SilenceBackupAdapter.createArchive(context,tree);
      assertNotNull(first.observation()); assertNotNull(second.observation()); assertTrue(legacyArchive.delete());
      assertFalse(new File(context.getNoBackupFilesDir(),"pending_encrypted_restore.marker").exists());
    }
  }

  @Test public void unchangedSelfBindingWithMatchingIccStagesWithoutTransformation() throws Exception {
    byte[] defaults=("<map><int name='app_subscription_id_for_device_subscription_id_1' value='1'/>" +
        "<int name='last_app_subscription_id' value='19'/>" +
        "<string name='icc_id_for_app_subscription_id_1'>synthetic-icc</string></map>").getBytes(StandardCharsets.UTF_8);
    byte[] secure=("<map><string name='pref_identity_public_curve25519_1'>synthetic-public</string>" +
        "<string name='pref_identity_private_curve25519_1'>synthetic-private</string></map>").getBytes(StandardCharsets.UTF_8);
    byte[] session=new byte[]{9,8,7};
    File sourceDb=new File(root,"synthetic-source.db");
    try (android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(sourceDb,null)) {
      db.execSQL("CREATE TABLE recipient_preferences (default_subscription_id INTEGER)");
      db.execSQL("INSERT INTO recipient_preferences VALUES (1)");
    }
    byte[] database=read(sourceDb);
    files.putByteArray(LEGACY,defaults); files.putByteArray("shared_prefs/SecureSMS-Preferences.xml",secure);
    files.putByteArray("files/sessions-v2/44.1",session); files.putByteArray("databases/messages.db",database);
    files.putByteArray("databases/_jobqueue-SilenceJobs",new byte[]{1});
    files.putByteArray("databases/_jobqueue-SMSecureJobs-wal",new byte[]{2}); configure("");
    org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner.Snapshot active=
        new org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner.Snapshot(
            java.util.Collections.singletonMap(1,"synthetic-icc"),
            org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner.Evidence.KNOWN,
            org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner.Evidence.KNOWN);
    try (SilenceBackupAdapter.PreparedMetadata prepared=SilenceBackupAdapter.prepareWithMetadata(context,tree)) {
      org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner.Backup backup=prepared.backup();
      org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Result result=prepared.assess(active,null);
      assertEquals(org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Decision.PRESERVE,result.decision);
      assertEquals(backup.bindings,result.bindings); assertEquals(Integer.valueOf(1),result.bindings.get(1));
      assertEquals(19,backup.lastId); assertEquals(19,result.highWater);
      prepared.stage(context,stage -> {
        org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Result checked=prepared.assess(active,null);
        assertEquals(org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Decision.PRESERVE,checked.decision);
        assertEquals(backup.bindings,checked.bindings); assertEquals(19,checked.highWater);
        assertArrayEquals(defaults,read(new File(stage,TARGET)));
        assertArrayEquals(secure,read(new File(stage,"shared_prefs/SecureSMS-Preferences.xml")));
        assertArrayEquals(session,read(new File(stage,"files/sessions-v2/44.1")));
        assertArrayEquals(database,read(new File(stage,"databases/messages.db")));
        assertFalse(new File(stage,"databases/_jobqueue-SilenceJobs").exists());
        assertFalse(new File(stage,"databases/_jobqueue-SMSecureJobs-wal").exists());
      });
    }
    assertTrue(EncryptedBackupExporter.applyPendingRestoreIfAny(context));
    assertArrayEquals(defaults,read(new File(root,TARGET)));
    assertArrayEquals(secure,read(new File(root,"shared_prefs/SecureSMS-Preferences.xml")));
    assertArrayEquals(session,read(new File(root,"files/sessions-v2/44.1")));
    assertFalse(new File(root,"databases/_jobqueue-SilenceJobs").exists());
    assertFalse(new File(root,"databases/_jobqueue-SMSecureJobs-wal").exists());
    try (android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
        new File(root,"databases/messages.db").getAbsolutePath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
         Cursor cursor=db.rawQuery("SELECT default_subscription_id FROM recipient_preferences",null)) {
      assertTrue(cursor.moveToFirst()); assertEquals(1,cursor.getInt(0)); assertFalse(cursor.moveToNext());
    }
  }

  @Test public void isolatedMetadataPreparationRejectsProviderFaultsAndPreferenceBackups() throws Exception {
    files.putByteArray("shared_prefs/SecureSMS-Preferences.xml", "<map/>".getBytes(StandardCharsets.UTF_8));
    for (String fault : Arrays.asList("listing", "unreadable", "loading", "error", "null-error", "duplicate")) {
      configure(fault);
      try { SilenceBackupAdapter.prepareWithMetadata(context,tree); fail("Expected provider failure"); }
      catch (java.io.IOException expected) { }
      File[] remaining=context.getCacheDir().listFiles(file -> file.getName().startsWith("silence-prepared-"));
      assertNotNull(remaining); assertEquals(0,remaining.length);
    }
    configure("");
    for (String backup : Arrays.asList("shared_prefs/org.smssecure.smssecure_preferences.xml.bak", "shared_prefs/org.jimvixx.smsecure_preferences.xml.bak", "shared_prefs/SecureSMS-Preferences.xml.bak")) {
      files.putByteArray(backup,"<map/>".getBytes(StandardCharsets.UTF_8)); configure("");
      try { SilenceBackupAdapter.prepareWithMetadata(context,tree); fail("Expected backup preference refusal"); }
      catch (java.io.IOException expected) { }
      files.remove(backup);
    }
  }

  @Test public void isolatedMetadataPreparationCancellationLeavesNoMarkerOrOperation() throws Exception {
    files.putByteArray("shared_prefs/SecureSMS-Preferences.xml", "<map/>".getBytes(StandardCharsets.UTF_8)); configure("");
    Thread.currentThread().interrupt();
    try { SilenceBackupAdapter.prepareWithMetadata(context,tree); fail("Expected cancellation"); }
    catch (java.io.InterruptedIOException expected) { }
    finally { Thread.interrupted(); }
    File[] remaining=context.getCacheDir().listFiles(file -> file.getName().startsWith("silence-prepared-"));
    assertNotNull(remaining); assertEquals(0,remaining.length);
    assertFalse(new File(context.getNoBackupFilesDir(),"pending_encrypted_restore.marker").exists());
  }

  @Test public void missingOrEmptyRequiredFilesFailWithoutStaging() throws Exception {
    for (String path : Arrays.asList("databases/messages.db", LEGACY, "shared_prefs/SecureSMS-Preferences.xml")) {
      byte[] saved = files.getByteArray(path);
      files.remove(path); configure(""); expectFailure();
      files.putByteArray(path, new byte[0]); configure(""); expectFailure();
      files.putByteArray(path, saved);
    }
  }

  @Test public void missingDirectoryAndWrongRootTypeFail() throws Exception {
    directories.remove("files"); configure(""); expectFailure();
    files.putByteArray("files", new byte[]{1}); configure(""); expectFailure();
  }

  @Test public void conflictingPreferencesFailWithoutOverwriting() throws Exception {
    files.putByteArray(TARGET, new byte[]{2}); configure(""); expectFailure();
  }

  @Test public void unreadableListingUnsafeAndDuplicateNamesFailAndCleanUp() throws Exception {
    for (String fault : Arrays.asList("unreadable", "listing", "unsafe", "duplicate")) {
      configure(fault); expectFailure();
    }
  }

  @Test public void cancellationRemovesAdapterArchive() throws Exception {
    Thread.currentThread().interrupt();
    try { SilenceBackupAdapter.stageImport(context, tree); fail("Expected cancellation"); }
    catch (InterruptedIOException expected) { /* Expected. */ }
    finally { Thread.interrupted(); }
    assertNoArchive(); assertNoPendingRestore();
  }

  @Test public void adapterHandsOffToExistingRestoreAndCleansArchive() throws Exception {
    SilenceBackupAdapter.stageImport(context, tree);
    assertNoArchive();
    assertTrue(new File(context.getNoBackupFilesDir(), "pending_encrypted_restore.marker").isFile());
    for (String path : files.keySet()) {
      String target = path.equals(LEGACY) ? TARGET : path;
      assertArrayEquals(files.getByteArray(path), read(new File(context.getNoBackupFilesDir(), "restore_staging/" + target)));
    }
    EncryptedBackupExporter.applyPendingRestoreIfAny(context);
    assertNoPendingRestore();
    for (String path : files.keySet()) assertArrayEquals(files.getByteArray(path), read(new File(root, path.equals(LEGACY) ? TARGET : path)));
  }

  @Test public void handoffFailureStillDeletesAdapterArchive() throws Exception {
    File blocked = new File(root, "not-a-directory");
    assertTrue(blocked.createNewFile());
    Context unavailable = new ContextWrapper(context) {
      @Override public File getNoBackupFilesDir() { return blocked; }
    };
    try { SilenceBackupAdapter.stageImport(unavailable, tree); fail("Expected staging failure"); }
    catch (IOException expected) { /* Expected. */ }
    assertNoArchive(); assertNoPendingRestore();
  }

  @Test public void extractionFailureRemovesAlreadyWrittenFiles() throws Exception {
    File archive = new File(root, "broken.zip");
    try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
      zip.putNextEntry(new ZipEntry("databases/messages.db")); zip.write(1); zip.closeEntry();
      zip.putNextEntry(new ZipEntry("files/collision")); zip.write(2); zip.closeEntry();
      zip.putNextEntry(new ZipEntry("files/collision/child")); zip.write(3); zip.closeEntry();
    }
    try { EncryptedBackupExporter.stageImportFromUri(context, Uri.fromFile(archive)); fail("Expected extraction failure"); }
    catch (IOException expected) { /* Expected. */ }
    assertNoPendingRestore();
  }

  @Test public void ordinarySmsSecureRestoreStillStagesAndAppliesUnchangedBytes() throws Exception {
    File archive = normalArchive();
    EncryptedBackupExporter.stageImportFromUri(context, Uri.fromFile(archive));
    EncryptedBackupExporter.applyPendingRestoreIfAny(context);
    assertArrayEquals(new byte[]{7, 8, 9}, read(new File(root, "databases/messages.db")));
    assertArrayEquals(new byte[]{5}, read(new File(root, TARGET)));
    assertNoPendingRestore();
  }

  @Test public void pendingRestoreRejectsNativeAndSilenceWithoutChangingBytes() throws Exception {
    EncryptedBackupExporter.stageImportFromUri(context, Uri.fromFile(normalArchive()));
    File marker = new File(context.getNoBackupFilesDir(), "pending_encrypted_restore.marker");
    File staged = new File(context.getNoBackupFilesDir(), "restore_staging/databases/messages.db");
    byte[] markerBefore = read(marker), stagedBefore = read(staged);
    try { EncryptedBackupExporter.stageImportFromUri(context, Uri.fromFile(normalArchive())); fail("Expected pending restore conflict"); }
    catch (IOException expected) { /* Expected. */ }
    assertArrayEquals(markerBefore, read(marker)); assertArrayEquals(stagedBefore, read(staged));
    try { SilenceBackupAdapter.stageImport(context, tree); fail("Expected pending restore conflict"); }
    catch (IOException expected) { /* Expected. */ }
    assertArrayEquals(markerBefore, read(marker)); assertArrayEquals(stagedBefore, read(staged));
  }

  @Test public void interruptedRestoreClearsStagingAndMarker() throws Exception {
    File archive = normalArchive();
    Thread.currentThread().interrupt();
    try { EncryptedBackupExporter.stageImportFromUri(context, Uri.fromFile(archive)); fail("Expected cancellation"); }
    catch (InterruptedIOException expected) { /* Expected. */ }
    finally { Thread.interrupted(); }
    assertNoPendingRestore();
  }

  @Test public void requiredFilesPresentButLoadingListingFailsClosed() throws Exception {
    configure("loading");
    expectFailure();
  }

  @Test public void directoryErrorExtraFailsClosedEvenWithNullMessage() throws Exception {
    configure("error"); expectFailure();
    configure("null-error"); expectFailure();
  }

  @Test public void interruptionDuringCopyDeletesPartialZip() throws Exception {
    addLargeFile();
    File archive = File.createTempFile("silence-restore-", ".zip", context.getCacheDir());
    long[] bytesWritten = {0};
    OutputStream output = new FilterOutputStream(new FileOutputStream(archive)) {
      @Override public void write(byte[] bytes, int offset, int length) throws IOException {
        out.write(bytes, offset, length);
        bytesWritten[0] += length;
        Thread.currentThread().interrupt();
      }
    };
    assertFalse(Thread.currentThread().isInterrupted());
    try { SilenceBackupAdapter.createArchive(context, tree, archive, output); fail("Expected cancellation during copy"); }
    catch (InterruptedIOException expected) { /* Expected. */ }
    finally { Thread.interrupted(); }
    assertTrue("Some ZIP bytes must have reached disk before interruption", bytesWritten[0] > 0);
    assertTrue("Copy must stop before consuming the large file", bytesWritten[0] < 256 * 1024);
    assertFalse(archive.exists()); assertNoArchive(); assertNoPendingRestore();
  }

  @Test public void zipWriteFailureAfterPartialOutputDeletesPartialZip() throws Exception {
    addLargeFile();
    File archive = File.createTempFile("silence-restore-", ".zip", context.getCacheDir());
    long[] bytesWritten = {0};
    OutputStream output = new FilterOutputStream(new FileOutputStream(archive)) {
      @Override public void write(byte[] bytes, int offset, int length) throws IOException {
        if (bytesWritten[0] == 0) {
          out.write(bytes, offset, Math.min(length, 1024));
          bytesWritten[0] = archive.length();
        }
        throw new IOException("Injected ZIP output failure");
      }
    };
    try { SilenceBackupAdapter.createArchive(context, tree, archive, output); fail("Expected ZIP write failure"); }
    catch (IOException expected) { assertEquals("Injected ZIP output failure", expected.getMessage()); }
    assertTrue("Partial output must exist before failure", bytesWritten[0] > 0);
    assertFalse(archive.exists()); assertNoArchive(); assertNoPendingRestore();
  }

  @Test public void nextAdapterUseCleansOnlyAbandonedZipAndPreservesPendingRestore() throws Exception {
    EncryptedBackupExporter.stageImportFromUri(context, Uri.fromFile(normalArchive()));
    File marker = new File(context.getNoBackupFilesDir(), "pending_encrypted_restore.marker");
    File staged = new File(context.getNoBackupFilesDir(), "restore_staging/databases/messages.db");
    byte[] markerBefore = read(marker), stagedBefore = read(staged);
    File abandoned = new File(context.getCacheDir(), "silence-restore-previous-process.zip");
    try (FileOutputStream out = new FileOutputStream(abandoned)) { out.write(new byte[]{1, 2}); }
    File unrelated = new File(context.getCacheDir(), "other-backup.zip");
    File differentSuffix = new File(context.getCacheDir(), "silence-restore-note.txt");
    File directory = new File(context.getCacheDir(), "silence-restore-directory.zip");
    assertTrue(unrelated.createNewFile()); assertTrue(differentSuffix.createNewFile()); assertTrue(directory.mkdir());
    File archive = SilenceBackupAdapter.createArchive(context, tree);
    assertFalse(abandoned.exists()); assertTrue(archive.isFile());
    assertTrue(unrelated.isFile()); assertTrue(differentSuffix.isFile()); assertTrue(directory.isDirectory());
    assertArrayEquals(markerBefore, read(marker)); assertArrayEquals(stagedBefore, read(staged));
    assertTrue(archive.delete());
  }

  @Test public void startupRemovesAbandonedStagingWithoutMarker() throws Exception {
    File staged = new File(context.getNoBackupFilesDir(), "restore_staging/databases/messages.db");
    assertTrue(staged.getParentFile().mkdirs());
    try (FileOutputStream out = new FileOutputStream(staged)) { out.write(new byte[]{1, 2}); }
    File unrelated = new File(context.getNoBackupFilesDir(), "keep-me");
    assertTrue(unrelated.createNewFile());
    EncryptedBackupExporter.applyPendingRestoreIfAny(new ContextWrapper(context));
    assertNoPendingRestore(); assertTrue(unrelated.isFile());
    assertFalse(new File(root, "databases/messages.db").exists());
  }

  @Test public void validPendingRestoreSurvivesRestartAndStillApplies() throws Exception {
    EncryptedBackupExporter.stageImportFromUri(context, Uri.fromFile(normalArchive()));
    File marker = new File(context.getNoBackupFilesDir(), "pending_encrypted_restore.marker");
    File staged = new File(context.getNoBackupFilesDir(), "restore_staging/databases/messages.db");
    // Startup cannot resolve a target: valid pending data must remain available to retry.
    Context temporarilyUnavailable = new ContextWrapper(context) {
      @Override public File getFilesDir() { return new File("/"); }
    };
    EncryptedBackupExporter.applyPendingRestoreIfAny(temporarilyUnavailable);
    assertTrue(marker.isFile()); assertArrayEquals(new byte[]{7, 8, 9}, read(staged));
    EncryptedBackupExporter.applyPendingRestoreIfAny(new ContextWrapper(context));
    assertArrayEquals(new byte[]{7, 8, 9}, read(new File(root, "databases/messages.db")));
    assertArrayEquals(new byte[]{5}, read(new File(root, TARGET)));
    assertNoPendingRestore();
  }

  private void addLargeFile() {
    byte[] data = new byte[256 * 1024];
    new Random(481).nextBytes(data); // Incompressible enough to force writes during copying.
    files.putByteArray("files/blob", data); configure("");
  }

  private void expectFailure() throws Exception {
    try { SilenceBackupAdapter.stageImport(context, tree); fail("Expected invalid export"); }
    catch (IOException expected) { /* Expected. */ }
    assertNoArchive(); assertNoPendingRestore();
  }
  private void assertNoArchive() { assertEquals(0, context.getCacheDir().list().length); }
  private void assertNoPendingRestore() {
    assertFalse(new File(context.getNoBackupFilesDir(), "pending_encrypted_restore.marker").exists());
    assertFalse(new File(context.getNoBackupFilesDir(), "restore_staging").exists());
  }
  private File normalArchive() throws Exception {
    File file = new File(root, "normal.zip");
    try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
      zip.putNextEntry(new ZipEntry("databases/messages.db")); zip.write(new byte[]{7, 8, 9}); zip.closeEntry();
      zip.putNextEntry(new ZipEntry(TARGET)); zip.write(new byte[]{5}); zip.closeEntry();
    }
    return file;
  }
  private static Map<String, byte[]> unzip(File file) throws Exception {
    Map<String, byte[]> result = new HashMap<>();
    try (ZipInputStream zip = new ZipInputStream(new FileInputStream(file))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096]; int read;
        while ((read = zip.read(buffer)) != -1) out.write(buffer, 0, read);
        assertNull(result.put(entry.getName(), out.toByteArray()));
      }
    }
    return result;
  }
  private static byte[] read(File file) throws IOException {
    try (FileInputStream input = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[4096]; int read;
      while ((read = input.read(buffer)) != -1) out.write(buffer, 0, read);
      return out.toByteArray();
    }
  }
  private static void delete(File file) {
    if (file == null) return;
    File[] children = file.listFiles();
    if (children != null) for (File child : children) delete(child);
    file.delete();
  }
}
