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
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;

import org.jimvixx.smsecure.database.EncryptedBackupExporter;
import org.jimvixx.smsecure.logging.Log;
import org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner;
import org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Packages a selected SilenceExport directory for the existing encrypted restore. */
public final class SilenceBackupAdapter {
  private static final String TEMP_PREFIX = "silence-restore-";
  private static final String LEGACY_PREFS = "shared_prefs/org.smssecure.smssecure_preferences.xml";
  private static final String TARGET_PREFS = "shared_prefs/org.jimvixx.smsecure_preferences.xml";
  private static final String[] ROOTS = {"files", "databases", "shared_prefs"};
  private static final String[] REQUIRED = {
          "databases/messages.db", "shared_prefs/SecureSMS-Preferences.xml", LEGACY_PREFS
  };
  private static final String[] COLUMNS = {
          DocumentsContract.Document.COLUMN_DOCUMENT_ID,
          DocumentsContract.Document.COLUMN_DISPLAY_NAME,
          DocumentsContract.Document.COLUMN_MIME_TYPE
  };

  private SilenceBackupAdapter() {}

  /** Reads framework subscription evidence without resolving or updating app bindings. */
  @android.annotation.SuppressLint("HardwareIds")
  public static RestoreSubscriptionPlanner.Snapshot captureSubscriptionEvidence(Context context) {
    java.util.Map<Integer,String> active = new java.util.HashMap<>();
    RestoreSubscriptionPlanner.Evidence unknown=RestoreSubscriptionPlanner.Evidence.UNKNOWN;
    try {
      if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_PHONE_STATE)
          != android.content.pm.PackageManager.PERMISSION_GRANTED)
        return new RestoreSubscriptionPlanner.Snapshot(active,unknown,unknown);
      android.telephony.SubscriptionManager manager=(android.telephony.SubscriptionManager)
          context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
      if (manager == null) return new RestoreSubscriptionPlanner.Snapshot(active,unknown,unknown);
      java.util.List<android.telephony.SubscriptionInfo> subscriptions=manager.getActiveSubscriptionInfoList();
      if (subscriptions == null) return new RestoreSubscriptionPlanner.Snapshot(active,unknown,unknown);
      boolean hasIcc=false, missingIcc=false;
      for (android.telephony.SubscriptionInfo info : subscriptions) {
        if (info == null || info.getSubscriptionId() < 0 || active.containsKey(info.getSubscriptionId()))
          return new RestoreSubscriptionPlanner.Snapshot(java.util.Collections.emptyMap(),unknown,unknown);
        String icc=info.getIccId();
        if (icc == null || icc.isEmpty()) { icc=null; missingIcc=true; }
        else hasIcc=true;
        active.put(info.getSubscriptionId(),icc);
      }
      RestoreSubscriptionPlanner.Evidence iccEvidence=hasIcc && missingIcc ? unknown :
          hasIcc ? RestoreSubscriptionPlanner.Evidence.KNOWN : RestoreSubscriptionPlanner.Evidence.ABSENT;
      return new RestoreSubscriptionPlanner.Snapshot(active,RestoreSubscriptionPlanner.Evidence.KNOWN,iccEvidence);
    } catch (RuntimeException e) {
      return new RestoreSubscriptionPlanner.Snapshot(java.util.Collections.emptyMap(),unknown,unknown);
    }
  }

  public static boolean sameSubscriptionEvidence(RestoreSubscriptionPlanner.Snapshot first,
                                                  RestoreSubscriptionPlanner.Snapshot second) {
    return first.active.equals(second.active) && first.telephonyEvidence == second.telephonyEvidence
        && first.iccEvidence == second.iccEvidence;
  }

  /** Applies a confirmed association only inside the private restore staging directory. */
  public static void applyConfirmedAssociation(File stagingRoot, int deviceId, int historicalId, int highWater) throws IOException {
    if (deviceId < 0 || historicalId < 0 || highWater < historicalId) throw new IOException("Invalid subscription association");
    File preferences=new File(stagingRoot,TARGET_PREFS);
    File temporary=File.createTempFile("association-", ".xml", preferences.getParentFile());
    String binding="app_subscription_id_for_device_subscription_id_" + deviceId;
    boolean foundBinding=false, foundLast=false;
    try {
      org.xmlpull.v1.XmlPullParser parser=android.util.Xml.newPullParser();
      parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
      try (InputStream input=new FileInputStream(preferences); FileOutputStream output=new FileOutputStream(temporary)) {
        parser.setInput(input,null);
        org.xmlpull.v1.XmlSerializer serializer=android.util.Xml.newSerializer();
        serializer.setOutput(output,"UTF-8"); serializer.startDocument("UTF-8",true);
        int event;
        while ((event=parser.next()) != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
          checkCancelled();
          if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
            String name=parser.getName();
            serializer.startTag(null,name);
            String key=parser.getDepth() == 2 ? parser.getAttributeValue(null,"name") : null;
            boolean mapping=binding.equals(key), last="last_app_subscription_id".equals(key);
            if ((mapping || last) && !"int".equals(name)) throw new IOException("Unexpected association preference type");
            String existing=parser.getAttributeValue(null,"value");
            if (mapping) foundBinding=true;
            if (last) foundLast=true;
            for (int i=0;i<parser.getAttributeCount();i++) {
              String attribute=parser.getAttributeName(i), value=parser.getAttributeValue(i);
              if ("value".equals(attribute) && mapping) value=Integer.toString(historicalId);
              if ("value".equals(attribute) && last) value=Integer.toString(updatedHighWater(Integer.parseInt(existing),highWater,historicalId));
              serializer.attribute(null,attribute,value);
            }
          } else if (event == org.xmlpull.v1.XmlPullParser.END_TAG) {
            if (parser.getDepth() == 1) {
              if (!foundBinding) writeIntegerPreference(serializer,binding,historicalId);
              if (!foundLast) writeIntegerPreference(serializer,"last_app_subscription_id",updatedHighWater(0,highWater,historicalId));
            }
            serializer.endTag(null,parser.getName());
          } else if (event == org.xmlpull.v1.XmlPullParser.TEXT) serializer.text(parser.getText());
        }
        serializer.endDocument(); serializer.flush(); output.getFD().sync();
      }
      if (!temporary.renameTo(preferences)) throw new IOException("Cannot update staged preferences");
    } catch (org.xmlpull.v1.XmlPullParserException | NumberFormatException e) {
      throw new IOException("Cannot update staged association",e);
    } finally {
      if (temporary.exists() && !temporary.delete()) throw new IOException("Cannot clean staged association temporary file");
    }
    File database=new File(stagingRoot,"databases/messages.db");
    android.database.sqlite.SQLiteDatabase db=null;
    try {
      db=android.database.sqlite.SQLiteDatabase.openDatabase(database.getAbsolutePath(),null,
          android.database.sqlite.SQLiteDatabase.OPEN_READWRITE | android.database.sqlite.SQLiteDatabase.NO_LOCALIZED_COLLATORS);
      try (Cursor triggers=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'recipient_preferences' LIMIT 1",null)) {
        if (triggers.moveToFirst()) throw new IOException("Unexpected staged recipient trigger");
      }
      android.content.ContentValues values=new android.content.ContentValues(); values.put("default_subscription_id",-1);
      db.update("recipient_preferences",values,"default_subscription_id = ?",new String[]{Integer.toString(historicalId)});
    } catch (android.database.SQLException e) { throw new IOException("Cannot update staged recipient preferences",e); }
    finally { if (db != null) db.close(); }
  }

  static int updatedHighWater(int existing, int assessed, int historical) throws IOException {
    if (existing < 0 || historical < 0 || assessed < historical) throw new IOException("Invalid subscription high-water mark");
    return Math.max(existing,assessed);
  }

  private static void writeIntegerPreference(org.xmlpull.v1.XmlSerializer serializer, String name, int value) throws IOException {
    serializer.startTag(null,"int"); serializer.attribute(null,"name",name);
    serializer.attribute(null,"value",Integer.toString(value)); serializer.endTag(null,"int");
  }

  public static synchronized void stageImport(Context context, Uri directory) throws IOException {
    File archive = createArchive(context, directory);
    try {
      checkCancelled();
      EncryptedBackupExporter.stageImportFromUri(context, Uri.fromFile(archive));
    } finally {
      deleteArchive(archive);
    }
  }

  // Package-visible so tests can verify the archive without scheduling a restore.
  static synchronized File createArchive(Context context, Uri directory) throws IOException {
    // stageImport holds the same lock through handoff: never remove an active archive.
    File[] abandoned = context.getCacheDir().listFiles(file -> file.isFile() &&
            file.getName().startsWith(TEMP_PREFIX) && file.getName().endsWith(".zip"));
    if (abandoned == null) throw new IOException("Cannot list temporary Silence archives");
    for (File file : abandoned) {
      if (!file.delete()) throw new IOException("Cannot remove abandoned Silence archive");
    }
    File archive = File.createTempFile(TEMP_PREFIX, ".zip", context.getCacheDir());
    FileOutputStream output;
    try {
      output = new FileOutputStream(archive);
    } catch (IOException e) {
      deleteArchive(archive);
      throw e;
    }
    return createArchive(context, directory, archive, output);
  }

  // Stream overload permits deterministic write-failure/interruption tests, not a second adapter path.
  static File createArchive(Context context, Uri directory, File archive, OutputStream output) throws IOException {
    return createArchive(context, directory, archive, output, null);
  }

  private static File createArchive(Context context, Uri directory, File archive, OutputStream output,
                                    SilenceMetadataCollector observer) throws IOException {
    boolean complete = false;
    try {
      try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(output))) {
        checkCancelled();
        String rootId = DocumentsContract.getTreeDocumentId(directory);
        if (observer != null) observer.document(rootId);
        Set<String> directories = new HashSet<>();
        Set<String> nonemptyFiles = new HashSet<>();
        copyDirectory(context, directory, rootId, "", zip, directories, nonemptyFiles, 0, observer);
        for (String root : ROOTS) {
          if (!directories.contains(root)) throw new IOException("Missing Silence directory: " + root);
        }
        for (String required : REQUIRED) {
          if (!nonemptyFiles.contains(required)) throw new IOException("Missing or empty Silence file: " + required);
        }
      }
      checkCancelled();
      if (observer != null) observer.complete();
      complete = true;
      return archive;
    } catch (RuntimeException e) {
      throw new IOException("Cannot read the selected Silence export", e);
    } finally {
      if (!complete) deleteArchive(archive);
    }
  }

  private static void copyDirectory(Context context, Uri tree, String id, String prefix,
                                    ZipOutputStream zip, Set<String> directories,
                                    Set<String> nonemptyFiles, int depth,
                                    SilenceMetadataCollector observer) throws IOException {
    checkCancelled();
    if (depth > 64) throw new IOException("Silence directory nesting is too deep");
    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
    try (Cursor cursor = context.getContentResolver().query(children, COLUMNS, null, null, null)) {
      if (cursor == null) throw new IOException("Cannot list Silence directory");
      Bundle extras = cursor.getExtras();
      if (extras != null && (extras.getBoolean(DocumentsContract.EXTRA_LOADING, false) ||
              extras.containsKey(DocumentsContract.EXTRA_ERROR))) {
        throw new IOException("Incomplete or failed Silence directory listing");
      }
      Set<String> names = new HashSet<>();
      while (cursor.moveToNext()) {
        checkCancelled();
        String childId = cursor.getString(0);
        String name = cursor.getString(1);
        String mime = cursor.getString(2);
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..") ||
                name.contains("/") || name.contains("\\") || name.indexOf('\0') >= 0 || !names.add(name)) {
          throw new IOException("Invalid or duplicate Silence entry name");
        }
        if (childId == null || mime == null) throw new IOException("Incomplete Silence document metadata");
        if (prefix.isEmpty() && !name.equals("files") && !name.equals("databases") && !name.equals("shared_prefs")) {
          continue; // Match the existing backup's three data roots, not unrelated export siblings.
        }
        if (observer != null) observer.document(childId);
        String source = prefix.isEmpty() ? name : prefix + "/" + name;
        // Never import persisted job queues or their SQLite sidecars from Silence.
        if (isExcludedJobQueue(source)) continue;
        if (source.equals(TARGET_PREFS)) throw new IOException("Conflicting preferences filenames in Silence export");
        boolean isDirectory = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
        if (prefix.isEmpty() && !isDirectory) throw new IOException("Silence data root is not a directory");
        String target = source.equals(LEGACY_PREFS) ? TARGET_PREFS : source;
        zip.putNextEntry(new ZipEntry(target + (isDirectory ? "/" : "")));
        if (isDirectory) {
          if (observer != null) observer.directory(target);
          directories.add(source);
          zip.closeEntry();
          copyDirectory(context, tree, childId, source, zip, directories, nonemptyFiles, depth + 1, observer);
        } else {
          if (observer != null) observer.beginFile(target);
          Uri file = DocumentsContract.buildDocumentUriUsingTree(tree, childId);
          try (InputStream input = context.getContentResolver().openInputStream(file)) {
            if (input == null) throw new IOException("Cannot open Silence file");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
              checkCancelled();
              zip.write(buffer, 0, read);
              if (observer != null) observer.written(buffer, 0, read);
              if (read > 0) nonemptyFiles.add(source);
            }
          }
          zip.closeEntry();
          if (observer != null) observer.endFile();
        }
      }
      if (observer != null) {
        Bundle finalExtras = cursor.getExtras();
        if (finalExtras != null && (finalExtras.getBoolean(DocumentsContract.EXTRA_LOADING, false) ||
                finalExtras.containsKey(DocumentsContract.EXTRA_ERROR))) throw new IOException("Incomplete Silence directory listing");
      }
    }
  }

  static boolean isExcludedJobQueue(String path) {
    for (String database : new String[]{"databases/_jobqueue-SilenceJobs", "databases/_jobqueue-SMSecureJobs"}) {
      if (path.equals(database) || path.equals(database + "-wal") || path.equals(database + "-shm") || path.equals(database + "-journal")) return true;
    }
    return false;
  }

  /** Isolated preparation only; it does not stage a restore or publish a marker. */
  public static synchronized PreparedMetadata prepareWithMetadata(Context context, Uri directory) throws IOException {
    File operation = new File(context.getCacheDir(), "silence-prepared-" + UUID.randomUUID());
    if (!operation.mkdir()) throw new IOException("Cannot create private preparation directory");
    File archive = new File(operation, "prepared.zip");
    try {
      MessageDigest digest = newDigest();
      SilenceMetadataCollector collector = new SilenceMetadataCollector();
      createArchive(context, directory, archive, new DigestOutputStream(new FileOutputStream(archive), digest), collector);
      return new PreparedMetadata(operation, archive, digest.digest(), collector.result());
    } catch (IOException | RuntimeException e) {
      try { cleanupPreparation(operation, archive); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
      throw e;
    }
  }

  /**
   * Detached observations and recommendations never authorize restore. The stage method
   * checks the consumed archive bytes; its caller must revalidate consent and SIM evidence.
   * Only the two named job queues are excluded: unknown legacy queues and jobs already in
   * flight in the running app remain outside this preparation's control. Startup still uses
   * the existing pending-restore lifecycle and its existing failure/recovery behavior.
   */
  public static final class PreparedMetadata implements AutoCloseable {
    private final File operation, archive;
    private final byte[] digest;
    private final long archiveLength;
    private final SilenceMetadataCollector.Observation observation;
    private final RestoreAssociationPlanner.Input association;
    private boolean closed;
    private PreparedMetadata(File operation, File archive, byte[] digest, SilenceMetadataCollector.Observation observation) {
      this.operation=operation; this.archive=archive; this.digest=digest.clone(); this.archiveLength=archive.length(); this.observation=observation;
      // These flags describe successful traversal reported by the provider, not a
      // point-in-time source snapshot or validation of keys, sessions or database.
      // KNOWN inventory refers solely to the entries observed into this archive.
      RestoreSubscriptionPlanner.Backup b=observation.backup;
      RestoreSubscriptionPlanner.Backup traversed=new RestoreSubscriptionPlanner.Backup(b.source,true,true,true,
              b.bindings,b.iccs,b.namespaces,b.lastId,b.mappingsEvidence,b.conflictEvidence,
              RestoreSubscriptionPlanner.Evidence.KNOWN,b.iccEvidence,b.conflicts);
      this.association=new RestoreAssociationPlanner.Input(traversed,RestoreSubscriptionPlanner.Evidence.KNOWN,
              RestoreSubscriptionPlanner.Evidence.KNOWN);
    }
    synchronized SilenceMetadataCollector.Observation observation() throws IOException {
      if (closed || !archive.isFile() || archive.length() != archiveLength) throw new IOException("Preparation unavailable");
      MessageDigest actual=newDigest(); long total=0;
      try (InputStream input=new FileInputStream(archive)) {
        byte[] buffer=new byte[8192]; int read;
        while ((read=input.read(buffer)) != -1) {
          total+=read;
          if (total > archiveLength) throw new IOException("Preparation changed");
          actual.update(buffer,0,read);
        }
      }
      if (total != archiveLength || !MessageDigest.isEqual(digest,actual.digest())) throw new IOException("Preparation changed");
      return observation;
    }
    public synchronized RestoreSubscriptionPlanner.Backup backup() throws IOException {
      return observation().backup;
    }
    public synchronized RestoreAssociationPlanner.Choice choice(RestoreSubscriptionPlanner.Snapshot snapshot,
                                                         int device, int historical) throws IOException {
      observation();
      return new RestoreAssociationPlanner.Choice(association,snapshot,device,historical);
    }
    public synchronized RestoreAssociationPlanner.Result assess(RestoreSubscriptionPlanner.Snapshot snapshot,
                                                        RestoreAssociationPlanner.Choice choice) throws IOException {
      observation();
      return RestoreAssociationPlanner.plan(association,snapshot,choice);
    }
    public synchronized void stage(Context context, EncryptedBackupExporter.PreparedRestoreCheck check) throws IOException {
      stage(context,check,null,null);
    }
    public synchronized void stage(Context context, EncryptedBackupExporter.PreparedRestoreCheck check,
                                   java.util.concurrent.atomic.AtomicBoolean cancelled,
                                   java.util.concurrent.atomic.AtomicBoolean committed) throws IOException {
      if ((cancelled == null) != (committed == null)) throw new IOException("Invalid restore operation state");
      if (closed || !archive.isFile() || archive.length() != archiveLength) throw new IOException("Preparation unavailable");
      MessageDigest actual=newDigest();
      try (InputStream input=new java.security.DigestInputStream(new FileInputStream(archive),actual)) {
        EncryptedBackupExporter.PreparedRestoreCheck verified=stagingRoot -> {
          if (!MessageDigest.isEqual(digest,actual.digest())) throw new IOException("Preparation changed");
          check.verifyAndPrepare(stagingRoot);
        };
        if (cancelled == null) EncryptedBackupExporter.stagePreparedImport(context,input,verified);
        else EncryptedBackupExporter.stagePreparedImport(context,input,verified,cancelled,committed);
      }
    }
    @Override public synchronized void close() throws IOException {
      if (!closed) { cleanupPreparation(operation,archive); closed=true; }
    }
  }

  private static MessageDigest newDigest() throws IOException {
    try { return MessageDigest.getInstance("SHA-256"); }
    catch (NoSuchAlgorithmException e) { throw new IOException("Digest unavailable",e); }
  }
  private static void cleanupPreparation(File operation, File archive) throws IOException {
    boolean archiveRemoved = !archive.exists() || archive.delete();
    boolean directoryRemoved = !operation.exists() || operation.delete();
    if (!archiveRemoved || !directoryRemoved) throw new IOException("Cannot clean preparation");
  }

  private static void checkCancelled() throws InterruptedIOException {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Silence restore cancelled");
  }

  private static void deleteArchive(File archive) {
    if (!archive.delete() && archive.exists()) Log.w("SilenceBackupAdapter", "Cannot remove temporary archive");
  }
}
