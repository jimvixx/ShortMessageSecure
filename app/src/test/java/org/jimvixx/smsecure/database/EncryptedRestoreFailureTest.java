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

package org.jimvixx.smsecure.database;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.jimvixx.smsecure.logging.Log;
import org.mockito.MockedStatic;
import org.mockito.MockedConstruction;
import java.io.FileOutputStream;
import android.content.Context;
import java.nio.file.Files;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Exercises restore filesystem error handling with synthetic files only. */
public class EncryptedRestoreFailureTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();
  private void expectIOException(String name, Class<?>[] types, Object... args) throws Exception {
    Method method = EncryptedBackupExporter.class.getDeclaredMethod(name, types);
    method.setAccessible(true);
    try {
      method.invoke(null, args);
      fail("Restore must report " + name + " failure");
    } catch (InvocationTargetException e) {
      assertTrue("Expected IOException", e.getCause() instanceof IOException);
    }
  }

  @Test public void failedDeleteIsReported() throws Exception {
    File file = mock(File.class);
    when(file.exists()).thenReturn(true);
    when(file.delete()).thenReturn(false);
    expectIOException("deleteRecursive", new Class<?>[]{File.class}, file);
  }

  @Test public void unreadableDirectoryCannotAppearCopied() throws Exception {
    File directory = mock(File.class);
    when(directory.isDirectory()).thenReturn(true);
    when(directory.listFiles()).thenReturn(null);
    expectIOException("copyRecursive", new Class<?>[]{File.class, File.class}, directory, mock(File.class));
  }
  @Test public void unreadableDirectoryCannotAppearDeleted() throws Exception {
    File directory = mock(File.class);
    when(directory.exists()).thenReturn(true); when(directory.isDirectory()).thenReturn(true);
    when(directory.listFiles()).thenReturn(null);
    expectIOException("deleteRecursive", new Class<?>[]{File.class}, directory);
    verify(directory, never()).delete();
  }

  @Test public void pendingMissingStageIsFailureAndMarkerRemains() throws Exception {
    File root = temporaryFolder.newFolder(); File noBackup = new File(root, "no_backup"); assertTrue(noBackup.mkdir());
    File marker = new File(noBackup, "pending_encrypted_restore.marker"); assertTrue(marker.createNewFile());
    Context context = mock(Context.class); when(context.getNoBackupFilesDir()).thenReturn(noBackup);
    when(context.getFilesDir()).thenReturn(new File(root, "files"));
    try (MockedStatic<Log> log = mockStatic(Log.class)) {
      assertFalse(EncryptedBackupExporter.applyPendingRestoreIfAny(context));
      assertTrue(marker.isFile());
    }
  }

  @Test public void failedTargetResolutionPreservesStageAndRetryApplies() throws Exception {
    File root = temporaryFolder.newFolder(); File noBackup = new File(root, "no_backup"); assertTrue(noBackup.mkdir());
    File marker = new File(noBackup, "pending_encrypted_restore.marker"); assertTrue(marker.createNewFile());
    File staged = new File(noBackup, "restore_staging/databases/messages.db"); assertTrue(staged.getParentFile().mkdirs());
    Files.write(staged.toPath(), new byte[]{7, 8, 9});
    Context context = mock(Context.class); when(context.getNoBackupFilesDir()).thenReturn(noBackup);
    when(context.getFilesDir()).thenReturn(new File("/"), new File(root, "files"));
    try (MockedStatic<Log> log = mockStatic(Log.class)) {
      assertFalse(EncryptedBackupExporter.applyPendingRestoreIfAny(context));
      assertTrue(marker.isFile()); assertArrayEquals(new byte[]{7, 8, 9}, Files.readAllBytes(staged.toPath()));
      assertTrue(EncryptedBackupExporter.applyPendingRestoreIfAny(context));
      assertFalse(marker.exists()); assertFalse(staged.exists());
      assertArrayEquals(new byte[]{7, 8, 9}, Files.readAllBytes(new File(root, "databases/messages.db").toPath()));
    }
  }

  @Test public void failedCopyAfterPriorRootPreservesMarkerAndFullStagingForRetry() throws Exception {
    File root = temporaryFolder.newFolder(); File noBackup = new File(root, "no_backup"); assertTrue(noBackup.mkdir());
    File marker = new File(noBackup, "pending_encrypted_restore.marker"); assertTrue(marker.createNewFile());
    File stage = new File(noBackup, "restore_staging");
    File files = new File(stage, "files"); assertTrue(files.mkdirs());
    File databases = new File(stage, "databases"); assertTrue(databases.mkdir());
    Files.write(new File(files, "synthetic").toPath(), new byte[]{1});
    Files.write(new File(databases, "messages.db").toPath(), new byte[]{2});
    File broken = new File(databases, "broken");
    Files.createSymbolicLink(broken.toPath(), new File(root, "nonexistent-synthetic").toPath());
    Context context = mock(Context.class); when(context.getNoBackupFilesDir()).thenReturn(noBackup);
    when(context.getFilesDir()).thenReturn(new File(root, "files"));
    try (MockedStatic<Log> log = mockStatic(Log.class)) {
      assertFalse(EncryptedBackupExporter.applyPendingRestoreIfAny(context));
      assertTrue(marker.isFile()); assertTrue(stage.isDirectory());
      assertArrayEquals(new byte[]{1}, Files.readAllBytes(new File(files, "synthetic").toPath()));
      assertArrayEquals(new byte[]{2}, Files.readAllBytes(new File(databases, "messages.db").toPath()));
      Files.delete(broken.toPath());
      assertTrue(EncryptedBackupExporter.applyPendingRestoreIfAny(context));
      assertArrayEquals(new byte[]{1}, Files.readAllBytes(new File(root, "files/synthetic").toPath()));
      assertArrayEquals(new byte[]{2}, Files.readAllBytes(new File(root, "databases/messages.db").toPath()));
      assertFalse(marker.exists()); assertFalse(stage.exists());
    }
  }

  @Test public void markerWriteFailureNeverPublishes() throws Exception {
    File marker = new File(temporaryFolder.newFolder(), "pending.marker");
    try (MockedStatic<Log> log = mockStatic(Log.class);
         MockedConstruction<FileOutputStream> streams = mockConstruction(FileOutputStream.class,
                 (stream, context) -> doThrow(new IOException("synthetic write failure")).when(stream).write(any(byte[].class)))) {
      expectIOException("publishRestoreMarker", new Class<?>[]{File.class, String.class}, marker, "staged");
      assertFalse(marker.exists()); assertEquals(0, marker.getParentFile().list().length);
    }
  }

  @Test public void markerCloseFailureNeverPublishes() throws Exception {
    File marker = new File(temporaryFolder.newFolder(), "pending.marker");
    try (MockedStatic<Log> log = mockStatic(Log.class);
         MockedConstruction<FileOutputStream> streams = mockConstruction(FileOutputStream.class,
                 (stream, context) -> doThrow(new IOException("synthetic close failure")).when(stream).close())) {
      expectIOException("publishRestoreMarker", new Class<?>[]{File.class, String.class}, marker, "staged");
      assertFalse(marker.exists()); assertEquals(0, marker.getParentFile().list().length);
    }
  }

  @Test public void markerPublicationConflictPreservesExistingMarker() throws Exception {
    File marker = new File(temporaryFolder.newFolder(), "pending.marker");
    Files.write(marker.toPath(), new byte[]{3, 4});
    try (MockedStatic<Log> log = mockStatic(Log.class)) {
      expectIOException("publishRestoreMarker", new Class<?>[]{File.class, String.class}, marker, "staged");
      assertArrayEquals(new byte[]{3, 4}, Files.readAllBytes(marker.toPath()));
      assertEquals(1, marker.getParentFile().list().length);
    }
  }

  @Test public void pendingMarkerRejectsNewStageBeforeOpeningInput() throws Exception {
    File root = temporaryFolder.newFolder(); File noBackup = new File(root, "no_backup"); assertTrue(noBackup.mkdir());
    File marker = new File(noBackup, "pending_encrypted_restore.marker"); Files.write(marker.toPath(), new byte[]{3});
    File staged = new File(noBackup, "restore_staging/databases/messages.db"); assertTrue(staged.getParentFile().mkdirs());
    Files.write(staged.toPath(), new byte[]{4});
    Context context = mock(Context.class); when(context.getNoBackupFilesDir()).thenReturn(noBackup);
    try { EncryptedBackupExporter.stageImportFromUri(context, mock(android.net.Uri.class)); fail("Expected conflict"); }
    catch (IOException expected) { /* Expected. */ }
    assertArrayEquals(new byte[]{3}, Files.readAllBytes(marker.toPath()));
    assertArrayEquals(new byte[]{4}, Files.readAllBytes(staged.toPath()));
    verify(context, never()).getContentResolver();
  }

  @Test public void preparedCheckFailureCleansStageAndDoesNotPublish() throws Exception {
    File root=temporaryFolder.newFolder(); File noBackup=new File(root,"no_backup"); assertTrue(noBackup.mkdir());
    Context context=mock(Context.class); when(context.getNoBackupFilesDir()).thenReturn(noBackup);
    java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
    try (java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(bytes)) {
      zip.putNextEntry(new java.util.zip.ZipEntry("databases/messages.db")); zip.write(new byte[]{1}); zip.closeEntry();
    }
    java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
    byte[] expectedDigest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray());
    try (MockedStatic<Log> log=mockStatic(Log.class)) {
      try {
        EncryptedBackupExporter.stagePreparedImport(context,
            new java.security.DigestInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()),digest), stage -> {
              assertTrue(new File(stage,"databases/messages.db").isFile());
              assertArrayEquals(expectedDigest,digest.digest());
              throw new IOException("synthetic rejection");
            });
        fail("Expected rejection");
      } catch (IOException expected) { }
    }
    assertFalse(new File(noBackup,"pending_encrypted_restore.marker").exists());
    assertFalse(new File(noBackup,"restore_staging").exists());
  }

  @Test public void preparedCancellationBeforePublicationDoesNotPublish() throws Exception {
    File root=temporaryFolder.newFolder(); File noBackup=new File(root,"no_backup"); assertTrue(noBackup.mkdir());
    Context context=mock(Context.class); when(context.getNoBackupFilesDir()).thenReturn(noBackup);
    java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
    try (java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(bytes)) {
      zip.putNextEntry(new java.util.zip.ZipEntry("databases/messages.db")); zip.write(1); zip.closeEntry();
    }
    java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
    java.util.concurrent.atomic.AtomicBoolean committed=new java.util.concurrent.atomic.AtomicBoolean();
    try (MockedStatic<Log> log=mockStatic(Log.class)) {
      try {
        EncryptedBackupExporter.stagePreparedImport(context,new java.io.ByteArrayInputStream(bytes.toByteArray()),
            stage -> { synchronized (cancelled) { cancelled.set(true); } },cancelled,committed);
        fail("Expected cancellation");
      } catch (IOException expected) { }
    }
    assertFalse(new File(noBackup,"pending_encrypted_restore.marker").exists());
    assertFalse(committed.get());
    assertFalse(new File(noBackup,"restore_staging").exists());
  }

  @Test public void interruptedMarkerPublicationLeavesNoFinalMarker() throws Exception {
    File marker = new File(temporaryFolder.newFolder(), "pending.marker");
    try (MockedStatic<Log> log = mockStatic(Log.class)) {
      Thread.currentThread().interrupt();
      try { expectIOException("publishRestoreMarker", new Class<?>[]{File.class, String.class}, marker, "staged"); }
      finally { Thread.interrupted(); }
      assertFalse(marker.exists()); assertEquals(0, marker.getParentFile().list().length);
    }
  }

}
