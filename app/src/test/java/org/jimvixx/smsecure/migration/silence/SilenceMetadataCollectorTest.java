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

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;
import static org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner.*;

public class SilenceMetadataCollectorTest {
  @Test public void highWaterRetainsInactiveReservationsAndNeverDecreases() throws Exception {
    assertEquals(19,SilenceBackupAdapter.updatedHighWater(3,19,1));
    assertEquals(25,SilenceBackupAdapter.updatedHighWater(25,19,1));
    assertEquals(Integer.MAX_VALUE,SilenceBackupAdapter.updatedHighWater(3,Integer.MAX_VALUE,1));
    try { SilenceBackupAdapter.updatedHighWater(3,0,1); fail("Expected invalid high-water rejection"); }
    catch (java.io.IOException expected) { }
  }
  @Test public void subscriptionEvidenceDistinguishesUnavailableAndEmpty() {
    android.content.Context context=org.mockito.Mockito.mock(android.content.Context.class);
    android.telephony.SubscriptionManager manager=org.mockito.Mockito.mock(android.telephony.SubscriptionManager.class);
    try (org.mockito.MockedStatic<androidx.core.content.ContextCompat> permissions=org.mockito.Mockito.mockStatic(androidx.core.content.ContextCompat.class)) {
      permissions.when(() -> androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.READ_PHONE_STATE))
          .thenReturn(android.content.pm.PackageManager.PERMISSION_DENIED,android.content.pm.PackageManager.PERMISSION_GRANTED,android.content.pm.PackageManager.PERMISSION_GRANTED);
      assertEquals(Evidence.UNKNOWN,SilenceBackupAdapter.captureSubscriptionEvidence(context).telephonyEvidence);
      org.mockito.Mockito.when(context.getSystemService(android.content.Context.TELEPHONY_SUBSCRIPTION_SERVICE)).thenReturn(manager);
      org.mockito.Mockito.when(manager.getActiveSubscriptionInfoList()).thenReturn(null,java.util.Collections.emptyList());
      assertEquals(Evidence.UNKNOWN,SilenceBackupAdapter.captureSubscriptionEvidence(context).telephonyEvidence);
      Snapshot empty=SilenceBackupAdapter.captureSubscriptionEvidence(context);
      assertEquals(Evidence.KNOWN,empty.telephonyEvidence); assertEquals(Evidence.ABSENT,empty.iccEvidence); assertTrue(empty.active.isEmpty());
    }
  }
  @Test public void subscriptionEvidenceComparisonDetectsChangedSimOrAvailability() {
    Snapshot original=new Snapshot(java.util.Collections.singletonMap(1,"icc-a"),Evidence.KNOWN,Evidence.KNOWN);
    assertTrue(SilenceBackupAdapter.sameSubscriptionEvidence(original,new Snapshot(java.util.Collections.singletonMap(1,"icc-a"),Evidence.KNOWN,Evidence.KNOWN)));
    assertFalse(SilenceBackupAdapter.sameSubscriptionEvidence(original,new Snapshot(java.util.Collections.singletonMap(1,"icc-b"),Evidence.KNOWN,Evidence.KNOWN)));
    assertFalse(SilenceBackupAdapter.sameSubscriptionEvidence(original,new Snapshot(java.util.Collections.singletonMap(1,"icc-a"),Evidence.UNKNOWN,Evidence.KNOWN)));
  }
  @org.junit.Test public void silenceJobQueueExclusionIsExact() {
    for (String queue : new String[]{"_jobqueue-SilenceJobs", "_jobqueue-SMSecureJobs"}) {
      for (String suffix : new String[]{"", "-wal", "-shm", "-journal"})
        org.junit.Assert.assertTrue(SilenceBackupAdapter.isExcludedJobQueue("databases/" + queue + suffix));
      org.junit.Assert.assertFalse(SilenceBackupAdapter.isExcludedJobQueue("databases/" + queue + "-other"));
      org.junit.Assert.assertFalse(SilenceBackupAdapter.isExcludedJobQueue("files/" + queue));
    }
    org.junit.Assert.assertFalse(SilenceBackupAdapter.isExcludedJobQueue("databases/SMSecureJobs"));
    org.junit.Assert.assertFalse(SilenceBackupAdapter.isExcludedJobQueue("databases/SilenceJobs"));
  }
  private static SilenceBackupAdapter.PreparedMetadata syntheticPreparation(java.io.File directory, java.io.File archive, byte[] digest, SilenceMetadataCollector.Observation observation) throws Exception {
    java.lang.reflect.Constructor<SilenceBackupAdapter.PreparedMetadata> constructor=SilenceBackupAdapter.PreparedMetadata.class.getDeclaredConstructor(java.io.File.class,java.io.File.class,byte[].class,SilenceMetadataCollector.Observation.class);
    constructor.setAccessible(true);
    return constructor.newInstance(directory,archive,digest,observation);
  }
  private static void file(SilenceMetadataCollector c, String name, String data) throws Exception {
    byte[] bytes=data.getBytes(StandardCharsets.UTF_8); c.beginFile(name); c.written(bytes,0,bytes.length); c.endFile();
  }
  @Test public void capturesExactlyWrittenBuffersOnlyAfterCompletion() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector();
    file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map><string name='icc_id_for_app_subscription_id_1'>x</string></map>");
    file(c,"shared_prefs/SecureSMS-Preferences.xml","<map><string name='pref_identity_public_curve25519_1'>p</string><string name='pref_identity_private_curve25519_1'>q</string></map>");
    file(c,"files/sessions-v2/1.1","session");
    assertNull(c.result()); c.complete();
    assertNotNull(c.result()); assertEquals(Source.SILENCE,c.result().backup.source);
    assertEquals(Evidence.UNKNOWN,c.result().backup.namespaces.get(1).identityValidity);
    assertEquals(Evidence.UNKNOWN,c.result().backup.namespaces.get(1).sessionValidity);
  }
  @Test public void incompleteOrOversizedInputCannotComplete() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); c.beginFile("shared_prefs/SecureSMS-Preferences.xml");
    try { c.written(new byte[1048577],0,1048577); fail(); } catch (java.io.IOException expected) { }
    try { c.complete(); fail(); } catch (java.io.IOException expected) { }
    assertNull(c.result());
  }
  @Test public void changedBuffersAfterWriteDoNotAlterObservation() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); byte[] data="<map/>".getBytes(StandardCharsets.UTF_8);
    c.beginFile("shared_prefs/org.jimvixx.smsecure_preferences.xml"); c.written(data,0,data.length); c.endFile(); data[0]=0;
    file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); c.complete();
    assertEquals('<',c.result().snapshot.file("shared_prefs/org.jimvixx.smsecure_preferences.xml")[0]);
  }
  @Test public void preparationRejectsChangedArchiveAndCleansOnlyItsOwnDirectory() throws Exception {
    java.io.File parent=java.nio.file.Files.createTempDirectory("metadata-test").toFile(); java.io.File operation=new java.io.File(parent,"operation"); assertTrue(operation.mkdir()); java.io.File archive=new java.io.File(operation,"prepared.zip");
    java.nio.file.Files.write(archive.toPath(),new byte[]{1,2,3});
    SilenceMetadataCollector c=new SilenceMetadataCollector(); file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>"); file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); c.complete();
    SilenceBackupAdapter.PreparedMetadata prepared=syntheticPreparation(operation,archive,java.security.MessageDigest.getInstance("SHA-256").digest(new byte[]{1,2,3}),c.result());
    assertNotNull(prepared.observation());
    Snapshot captured=new Snapshot(java.util.Collections.singletonMap(1,null),Evidence.KNOWN,Evidence.ABSENT);
    org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Choice cached=prepared.choice(captured,1,1);
    assertNotNull(prepared.assess(captured,cached));
    java.nio.file.Files.write(archive.toPath(),new byte[]{1,2,4});
    try { prepared.observation(); fail(); } catch (java.io.IOException expected) { }
    try { prepared.assess(captured,cached); fail(); } catch (java.io.IOException expected) { }
    prepared.close();
    try { prepared.assess(captured,cached); fail(); } catch (java.io.IOException expected) { }
    try { prepared.choice(new Snapshot(java.util.Collections.singletonMap(1,null),Evidence.KNOWN,Evidence.ABSENT),1,1); fail(); } catch (java.io.IOException expected) { }
    assertFalse(operation.exists()); assertTrue(parent.delete());
  }
  @Test public void incompleteCaptureAndDuplicateNamesFailClosed() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); c.beginFile("files/sessions-v2/1.1");
    try { c.complete(); fail(); } catch (java.io.IOException expected) { }
    assertNull(c.result());
    SilenceMetadataCollector duplicate=new SilenceMetadataCollector(); file(duplicate,"files/sessions-v2/1.1","a");
    try { duplicate.beginFile("files/sessions-v2/1.1"); fail(); } catch (java.io.IOException expected) { }
    assertNull(duplicate.result());
  }
  @Test public void invalidSessionNameDoesNotProduceObservation() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>"); file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>");
    try { file(c,"files/sessions-v2/1.01","data"); c.complete(); fail(); } catch (java.io.IOException expected) { } assertNull(c.result());
  }
  @Test public void interleavedCollectorsRemainIndependent() throws Exception {
    SilenceMetadataCollector a=new SilenceMetadataCollector(),b=new SilenceMetadataCollector();
    file(a,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map><int name='last_app_subscription_id' value='1'/></map>");
    file(b,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map><int name='last_app_subscription_id' value='2'/></map>");
    file(a,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); file(b,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); a.complete(); b.complete();
    assertEquals(1,a.result().backup.lastId); assertEquals(2,b.result().backup.lastId);
  }
  @Test public void capturesReversedMappingWithoutInversion() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector();
    file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map><int name='app_subscription_id_for_device_subscription_id_1' value='7'/></map>");
    file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); c.complete(); assertEquals(Integer.valueOf(7),c.result().backup.bindings.get(1));
  }
  @Test public void detectsConflictFlag() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map><boolean name='subscription_mapping_conflict_1' value='true'/></map>");
    file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); c.complete(); assertTrue(c.result().backup.conflicts);
  }
  @Test public void missingRequiredPreferenceDoesNotComplete() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>");
    try { c.complete(); fail(); } catch (java.io.IOException expected) { } assertNull(c.result());
  }
  @Test public void malformedPreferencesDoNotComplete() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map>"); file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>");
    try { c.complete(); fail(); } catch (java.io.IOException expected) { } assertNull(c.result());
  }
  @Test public void emptySessionDoesNotComplete() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>"); file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>");
    try { file(c,"files/sessions-v2/1.1",""); c.complete(); fail(); } catch (java.io.IOException expected) { } assertNull(c.result());
  }
  @Test public void zeroLengthWritesPreserveMetadata() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); c.beginFile("shared_prefs/org.jimvixx.smsecure_preferences.xml"); c.written(new byte[0],0,0);
    byte[] p="<map/>".getBytes(StandardCharsets.UTF_8); c.written(p,0,p.length); c.endFile(); file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); c.complete(); assertNotNull(c.result());
  }
  @Test public void sessionSubdirectoryFailsClosed() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); c.directory("files/sessions-v2");
    try { c.directory("files/sessions-v2/nested"); fail(); } catch (java.io.IOException expected) { } assertNull(c.result());
  }
  @Test public void writeWithoutOpenFileFailsClosed() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector();
    try { c.written(new byte[]{1},0,1); fail(); } catch (java.io.IOException expected) { }
    try { c.complete(); fail(); } catch (java.io.IOException expected) { } assertNull(c.result());
  }
  @Test public void syntheticPreparedAssociationMatchesIccOrRequiresChoice() throws Exception {
    for (boolean hasIcc : new boolean[]{true,false}) {
      SilenceMetadataCollector c=new SilenceMetadataCollector();
      String defaults=hasIcc?"<map><string name='icc_id_for_app_subscription_id_1'>x</string></map>":"<map><string name='number_for_app_subscription_id_1'>not-evidence</string></map>";
      file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml",defaults);
      file(c,"shared_prefs/SecureSMS-Preferences.xml","<map><string name='pref_identity_public_curve25519_1'>a</string><string name='pref_identity_private_curve25519_1'>b</string></map>");
      file(c,"files/sessions-v2/1.1","session"); c.complete();
      java.io.File parent=java.nio.file.Files.createTempDirectory("metadata-assoc").toFile(), operation=new java.io.File(parent,"operation"); assertTrue(operation.mkdir()); java.io.File archive=new java.io.File(operation,"prepared.zip");
      java.nio.file.Files.write(archive.toPath(),new byte[]{7});
      SilenceBackupAdapter.PreparedMetadata prepared=syntheticPreparation(operation,archive,java.security.MessageDigest.getInstance("SHA-256").digest(new byte[]{7}),c.result());
      Snapshot snapshot=new Snapshot(java.util.Collections.singletonMap(1,hasIcc?"x":null),Evidence.KNOWN,hasIcc?Evidence.KNOWN:Evidence.ABSENT);
      org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Result result=prepared.assess(snapshot,null);
      assertEquals(hasIcc?org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Decision.PRESERVE:org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Decision.NEEDS_CONFIRMATION,result.decision);
      assertEquals(Evidence.UNKNOWN,result.cryptoValidity); assertEquals(Evidence.UNKNOWN,result.databaseValidity);
      if (!hasIcc) {
        org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Choice choice=prepared.choice(snapshot,1,1);
        assertEquals(org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Decision.PRESERVE,prepared.assess(snapshot,choice).decision);
        Snapshot changed=new Snapshot(java.util.Collections.singletonMap(2,null),Evidence.KNOWN,Evidence.ABSENT);
        assertEquals(org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.Decision.AMBIGUOUS,prepared.assess(changed,choice).decision);
      }
      prepared.close(); assertTrue(parent.delete());
    }
  }
  @Test public void failedCleanupIsReportedAndCanBeRetried() throws Exception {
    java.io.File parent=java.nio.file.Files.createTempDirectory("metadata-cleanup").toFile(),operation=new java.io.File(parent,"operation"); assertTrue(operation.mkdir());
    java.io.File archive=new java.io.File(operation,"prepared.zip"), blocker=new java.io.File(operation,"other"); java.nio.file.Files.write(archive.toPath(),new byte[]{1}); assertTrue(blocker.createNewFile());
    SilenceMetadataCollector c=new SilenceMetadataCollector(); file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>"); file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); c.complete();
    SilenceBackupAdapter.PreparedMetadata p=syntheticPreparation(operation,archive,java.security.MessageDigest.getInstance("SHA-256").digest(new byte[]{1}),c.result());
    try { p.close(); fail(); } catch (java.io.IOException expected) { } assertTrue(blocker.delete()); p.close(); assertTrue(parent.delete());
  }
  @Test public void preparedArchiveDigestMismatchNeverPublishesMarker() throws Exception {
    java.io.File parent=java.nio.file.Files.createTempDirectory("metadata-stage").toFile();
    java.io.File operation=new java.io.File(parent,"operation"); assertTrue(operation.mkdir());
    java.io.File archive=new java.io.File(operation,"prepared.zip");
    try (java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(archive))) {
      zip.putNextEntry(new java.util.zip.ZipEntry("databases/messages.db")); zip.write(1); zip.closeEntry();
    }
    SilenceMetadataCollector collector=new SilenceMetadataCollector();
    file(collector,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>");
    file(collector,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); collector.complete();
    SilenceBackupAdapter.PreparedMetadata prepared=syntheticPreparation(operation,archive,new byte[32],collector.result());
    java.io.File noBackup=new java.io.File(parent,"no_backup"); assertTrue(noBackup.mkdir());
    android.content.Context context=org.mockito.Mockito.mock(android.content.Context.class);
    org.mockito.Mockito.when(context.getNoBackupFilesDir()).thenReturn(noBackup);
    try (org.mockito.MockedStatic<org.jimvixx.smsecure.logging.Log> log=org.mockito.Mockito.mockStatic(org.jimvixx.smsecure.logging.Log.class)) {
      try { prepared.stage(context,root -> fail("Digest mismatch must precede preparation")); fail("Expected digest rejection"); }
      catch (java.io.IOException expected) { }
    }
    assertFalse(new java.io.File(noBackup,"pending_encrypted_restore.marker").exists());
    assertFalse(new java.io.File(noBackup,"restore_staging").exists());
    prepared.close(); assertTrue(noBackup.delete()); assertTrue(parent.delete());
  }
  @Test public void cleanupFailureAfterPublicationKeepsCommittedState() throws Exception {
    java.io.File parent=java.nio.file.Files.createTempDirectory("metadata-committed").toFile();
    java.io.File operation=new java.io.File(parent,"operation"); assertTrue(operation.mkdir());
    java.io.File archive=new java.io.File(operation,"prepared.zip");
    try (java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(archive))) {
      zip.putNextEntry(new java.util.zip.ZipEntry("databases/messages.db")); zip.write(1); zip.closeEntry();
    }
    SilenceMetadataCollector collector=new SilenceMetadataCollector();
    file(collector,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>");
    file(collector,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); collector.complete();
    byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(archive.toPath()));
    SilenceBackupAdapter.PreparedMetadata prepared=syntheticPreparation(operation,archive,digest,collector.result());
    java.io.File noBackup=new java.io.File(parent,"no_backup"); assertTrue(noBackup.mkdir());
    android.content.Context context=org.mockito.Mockito.mock(android.content.Context.class);
    org.mockito.Mockito.when(context.getNoBackupFilesDir()).thenReturn(noBackup);
    java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean(), committed=new java.util.concurrent.atomic.AtomicBoolean();
    java.io.File blocker=new java.io.File(operation,"blocker"); assertTrue(blocker.createNewFile());
    try (org.mockito.MockedStatic<org.jimvixx.smsecure.logging.Log> log=org.mockito.Mockito.mockStatic(org.jimvixx.smsecure.logging.Log.class)) {
      prepared.stage(context,stage -> { },cancelled,committed);
      try { prepared.close(); fail("Expected cleanup failure"); } catch (java.io.IOException expected) { }
    }
    assertTrue(committed.get()); assertTrue(new java.io.File(noBackup,"pending_encrypted_restore.marker").isFile());
    assertTrue(blocker.delete()); prepared.close();
    java.nio.file.Files.delete(new java.io.File(noBackup,"pending_encrypted_restore.marker").toPath());
    java.nio.file.Files.delete(new java.io.File(noBackup,"restore_staging/databases/messages.db").toPath());
    assertTrue(new java.io.File(noBackup,"restore_staging/databases").delete());
    assertTrue(new java.io.File(noBackup,"restore_staging").delete()); assertTrue(noBackup.delete()); assertTrue(parent.delete());
  }
  @Test public void relevantPreferenceBackupsPreventObservation() throws Exception {
    for (String backup : new String[]{"shared_prefs/org.smssecure.smssecure_preferences.xml.bak","shared_prefs/org.jimvixx.smsecure_preferences.xml.bak","shared_prefs/SecureSMS-Preferences.xml.bak"}) {
      SilenceMetadataCollector c=new SilenceMetadataCollector();
      file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>"); file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>");
      try { file(c,backup,"<map/>"); c.complete(); fail(); } catch (java.io.IOException expected) { } assertNull(c.result());
    }
  }
  @Test public void sessionContentsAreNotRetainedInSnapshot() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>");
    file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); file(c,"files/sessions-v2/1.1","secret-session"); c.complete();
    assertNull(c.result().snapshot.file("files/sessions-v2/1.1"));
    assertEquals(Presence.PRESENT,c.result().backup.namespaces.get(1).sessions);
  }
  @Test public void duplicateDocumentIdsAndCyclesFailClosed() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); c.document("root"); c.document("child");
    try { c.document("root"); fail(); } catch (java.io.IOException expected) { } assertNull(c.result());
  }
  @Test public void unrelatedPreferenceBackupIsNotRejected() throws Exception {
    SilenceMetadataCollector c=new SilenceMetadataCollector(); file(c,"shared_prefs/unrelated.xml.bak","synthetic");
    file(c,"shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>"); file(c,"shared_prefs/SecureSMS-Preferences.xml","<map/>"); c.complete(); assertNotNull(c.result());
  }
}
