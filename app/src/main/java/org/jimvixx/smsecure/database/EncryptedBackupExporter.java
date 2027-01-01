/*
 * Copyright (C) 2015 Open Whisper Systems
 * Copyright (C) 2025 Jimvixx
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

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.jimvixx.smsecure.logging.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class EncryptedBackupExporter {

  private static final String TAG = EncryptedBackupExporter.class.getSimpleName();

  private static final String[] INCLUDED_TOP_LEVEL_DIRS = new String[]{
          "files",
          "databases",
          "shared_prefs",
  };

  private static final String[] EXCLUDED_TOP_LEVEL_DIRS = new String[]{
          "cache",
          "code_cache",
          "app_webview",
          "app_textures",
          "lib"
  };

  private static final String MARKER_FILE_NAME = "pending_encrypted_restore.marker";
  private static final String STAGING_DIR_NAME = "restore_staging";

  // -------------------------
  // EXPORT (SAF ZIP)
  // -------------------------

  public static void exportToUri(@NonNull Context context, @NonNull Uri outputUri) throws IOException {
    File parentDir = getAppDataParentDir(context);

    OutputStream raw = context.getContentResolver().openOutputStream(outputUri, "w");
    if (raw == null) throw new IOException("openOutputStream() returned null for: " + outputUri);

    ZipOutputStream zos = null;
    try {
      zos = new ZipOutputStream(new BufferedOutputStream(raw) {
        @Override
        public void close() {
          // The exporter flushes the ZIP and closes the provider stream explicitly.
        }
      });

      for (String name : INCLUDED_TOP_LEVEL_DIRS) {
        File dir = new File(parentDir, name);
        if (!dir.exists() || !dir.isDirectory()) {
          Log.w(TAG, "Missing dir for export: " + dir.getAbsolutePath());
          continue;
        }

        ZipEntry de = new ZipEntry(name + "/");
        zos.putNextEntry(de);
        zos.closeEntry();

        zipDirectoryRecursive(dir, name, zos);
      }

      zos.finish();
      zos.flush();
      zos.close();
    } catch (Throwable failure) {
      if (zos != null) closeAfterFailure(zos, failure);
      closeAfterFailure(raw, failure);
      throw failure;
    }
    raw.close();
  }

  private static void closeAfterFailure(Closeable stream, Throwable failure) {
    try {
      stream.close();
    } catch (Throwable closeFailure) {
      if (closeFailure != failure) failure.addSuppressed(closeFailure);
    }
  }

  private static void zipDirectoryRecursive(@NonNull File directory,
                                            @NonNull String zipPrefix,
                                            @NonNull ZipOutputStream zos) throws IOException {

    File[] contents = directory.listFiles();
    if (contents == null) return;

    for (File f : contents) {
      String entryName = zipPrefix + "/" + f.getName();
      if (isExcludedPath(entryName)) continue;
      if (f.getName().contains("libcurve25519.so")) continue;

      if (f.isDirectory()) {
        ZipEntry dirEntry = new ZipEntry(entryName + "/");
        zos.putNextEntry(dirEntry);
        zos.closeEntry();
        zipDirectoryRecursive(f, entryName, zos);
      } else if (f.isFile()) {
        ZipEntry e = new ZipEntry(entryName);
        zos.putNextEntry(e);

        boolean writingToZip = false;
        try (FileInputStream fis = new FileInputStream(f);
             BufferedInputStream bis = new BufferedInputStream(fis)) {

          byte[] buffer = new byte[64 * 1024];
          int read;
          while ((read = bis.read(buffer)) != -1) {
            writingToZip = true;
            zos.write(buffer, 0, read);
            writingToZip = false;
          }

        } catch (IOException ioe) {
          if (writingToZip) throw ioe;
          // Unreadable files should not fail the whole export.
          Log.w(TAG, "Skipping unreadable file: " + f.getAbsolutePath(), ioe);
        }
        zos.closeEntry();
      }
    }
  }

  // -------------------------
  // IMPORT (STAGE NOW, APPLY ON NEXT START)
  // -------------------------

  public static synchronized void stageImportFromUri(@NonNull Context context, @NonNull Uri inputUri) throws IOException {
    stageImport(context, inputUri, null, null, null, null);
  }

  /** Called after extraction and validation, before a pending restore is published. */
  public interface PreparedRestoreCheck {
    void verifyAndPrepare(File stagingRoot) throws IOException;
  }

  /** Consumes the supplied prepared stream once and validates it before publishing. */
  public static synchronized void stagePreparedImport(@NonNull Context context, @NonNull InputStream input,
                                                      @NonNull PreparedRestoreCheck check) throws IOException {
    stageImport(context, null, input, check, null, null);
  }

  public static synchronized void stagePreparedImport(@NonNull Context context, @NonNull InputStream input,
      @NonNull PreparedRestoreCheck check, @NonNull java.util.concurrent.atomic.AtomicBoolean cancelled,
      @NonNull java.util.concurrent.atomic.AtomicBoolean committed) throws IOException {
    if (cancelled == null || committed == null) throw new IOException("Invalid restore operation state");
    stageImport(context,null,input,check,cancelled,committed);
  }

  private static void stageImport(Context context, Uri inputUri, InputStream preparedInput,
                                  PreparedRestoreCheck check, java.util.concurrent.atomic.AtomicBoolean cancelled,
                                  java.util.concurrent.atomic.AtomicBoolean committed) throws IOException {
    File stagingRoot = getStagingRoot(context);

    File marker = getMarkerFile(context);
    // A prior pending restore must remain available until applied or explicitly handled.
    if (marker.exists()) throw new IOException("A restore is already pending");
    boolean staged = false;
    try {
      deleteRecursive(stagingRoot);
      if (!stagingRoot.mkdirs() && !stagingRoot.exists()) {
        throw new IOException("Failed to create staging dir: " + stagingRoot.getAbsolutePath());
      }

      // Extract ZIP into stagingRoot with strong validation.
      try (InputStream is = preparedInput != null ? preparedInput : context.getContentResolver().openInputStream(inputUri)) {
        if (is == null) throw new IOException("openInputStream() returned null for: " + inputUri);

        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(is))) {
          ZipEntry entry;
          byte[] buffer = new byte[64 * 1024];

          while ((entry = zis.getNextEntry()) != null) {
            checkImportCancelled();
            String name = entry.getName();
            if (name == null || name.trim().isEmpty()) {
              zis.closeEntry();
              continue;
            }

            name = name.replace('\\', '/');
            while (name.startsWith("/")) name = name.substring(1);

            if (!isAllowedTopLevel(name)) {
              Log.w(TAG, "Skipping entry outside allowed roots: " + name);
              zis.closeEntry();
              continue;
            }

            if (isExcludedPath(name)) {
              zis.closeEntry();
              continue;
            }

            File outFile = new File(stagingRoot, name);

            // ZipSlip protection (within stagingRoot)
            String stagingCanonical = stagingRoot.getCanonicalPath();
            String outCanonical = outFile.getCanonicalPath();
            if (!outCanonical.startsWith(stagingCanonical + File.separator) && !outCanonical.equals(stagingCanonical)) {
              Log.w(TAG, "Blocked ZipSlip entry: " + name);
              zis.closeEntry();
              continue;
            }

            if (entry.isDirectory() || name.endsWith("/")) {
              if (!outFile.exists() && !outFile.mkdirs()) {
                throw new IOException("Failed to create directory: " + outFile.getAbsolutePath());
              }
              zis.closeEntry();
              continue;
            }

            File p = outFile.getParentFile();
            if (p != null && !p.exists() && !p.mkdirs()) {
              throw new IOException("Failed to create directory: " + p.getAbsolutePath());
            }

            try (FileOutputStream fos = new FileOutputStream(outFile);
                 BufferedOutputStream bos = new BufferedOutputStream(fos)) {
              int read;
              while ((read = zis.read(buffer)) != -1) {
                checkImportCancelled();
                bos.write(buffer, 0, read);
              }
              bos.flush();
            }

            zis.closeEntry();
          }
          // ZipInputStream stops at the central directory; consume the remaining
          // source bytes so a digest covers the complete archive.
          if (preparedInput != null) while (is.read(buffer) != -1) checkImportCancelled();
        }
      }

      // Minimal validation: must contain at least one of the core artifacts
      File msgDb = new File(stagingRoot, "databases/messages.db");
      File prefs = new File(stagingRoot, "shared_prefs/org.jimvixx.smsecure_preferences.xml");
      if (!msgDb.exists() && !prefs.exists()) {
        deleteRecursive(stagingRoot);
        throw new IOException("Staged restore does not look like a valid SMSecure backup (missing core files).");
      }

      checkImportCancelled();
      if (check != null) check.verifyAndPrepare(stagingRoot);
      checkImportCancelled();
      if (cancelled == null) publishRestoreMarker(marker, "staged=" + stagingRoot.getAbsolutePath());
      else synchronized (cancelled) {
        if (cancelled.get()) throw new IOException("Restore cancelled");
        checkImportCancelled();
        publishRestoreMarker(marker, "staged=" + stagingRoot.getAbsolutePath());
        committed.set(true);
      }
      staged = true;
      Log.i(TAG, "Restore staged at: " + stagingRoot.getAbsolutePath());
    } finally {
      if (!staged) {
        // Preserve the original staging failure while trying to remove partial data.
        try {
          // Never delete a marker belonging to another pending operation.
          if (!marker.exists()) deleteRecursive(stagingRoot);
        } catch (IOException cleanup) {
          Log.w(TAG, "Could not clean incomplete restore", cleanup);
        }
      }
    }
  }

  private static void checkImportCancelled() throws InterruptedIOException {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Restore cancelled");
  }

  /** Returns false when a pending restore could not be applied or acknowledged. */
  public static synchronized boolean applyPendingRestoreIfAny(@NonNull Context context) {
    File marker = getMarkerFile(context);
    File stagingRoot = getStagingRoot(context);
    if (marker.exists() && !marker.isFile()) {
      Log.w(TAG, "Pending restore marker is not a file");
      return false;
    }
    if (!marker.isFile()) {
      try {
        deleteRecursive(stagingRoot);
      } catch (IOException e) {
        Log.w(TAG, "Could not clean abandoned restore staging", e);
      }
      return true;
    }

    try {
      File parentDir = getAppDataParentDir(context);
      if (!stagingRoot.isDirectory()) throw new IOException("Pending restore staging missing");
      if (!new File(stagingRoot, "databases/messages.db").isFile() &&
              !new File(stagingRoot, "shared_prefs/org.jimvixx.smsecure_preferences.xml").isFile()) {
        throw new IOException("Pending restore core data missing");
      }
      Log.i(TAG, "Applying staged restore...");
      for (String top : INCLUDED_TOP_LEVEL_DIRS) {
        File staged = new File(stagingRoot, top);
        if (!staged.exists()) continue;
        File target = new File(parentDir, top);
        deleteRecursive(target);
        if (!target.mkdirs() && !target.isDirectory()) {
          throw new IOException("Failed to create restore target directory");
        }
        copyRecursive(staged, target);
      }
      // Keep staging intact until completion has been acknowledged. A failed
      // acknowledgement leaves both marker and payload available for retry.
      if (!marker.delete()) throw new IOException("Cannot clear pending restore marker");
      try {
        deleteRecursive(stagingRoot);
      } catch (IOException cleanup) {
        Log.w(TAG, "Could not clean completed restore staging", cleanup);
      }
      Log.i(TAG, "Staged restore applied successfully.");
      return true;
    } catch (IOException | RuntimeException e) {
      Log.w(TAG, "Failed to apply staged restore", e);
      return false;
    }
  }

  // -------------------------
  // Helpers
  // -------------------------

  private static File getAppDataParentDir(@NonNull Context context) throws IOException {
    File filesDir = context.getFilesDir();
    File parent = filesDir.getParentFile();
    if (parent == null)
      throw new IOException("Files directory has no parent: " + filesDir.getAbsolutePath());
    return parent;
  }

  private static File getMarkerFile(@NonNull Context context) {
    return new File(context.getNoBackupFilesDir(), MARKER_FILE_NAME);
  }

  private static File getStagingRoot(@NonNull Context context) {
    return new File(context.getNoBackupFilesDir(), STAGING_DIR_NAME);
  }

  private static boolean isAllowedTopLevel(@NonNull String entryName) {
    String top = entryName;
    int slash = top.indexOf('/');
    if (slash >= 0) top = top.substring(0, slash);

    for (String allowed : INCLUDED_TOP_LEVEL_DIRS) {
      if (allowed.equals(top)) return true;
    }
    return false;
  }

  private static boolean isExcludedPath(@NonNull String entryName) {
    String normalized = entryName.replace('\\', '/');
    String top = normalized;
    int slash = top.indexOf('/');
    if (slash >= 0) top = top.substring(0, slash);

    for (String excluded : EXCLUDED_TOP_LEVEL_DIRS) {
      if (excluded.equals(top)) return true;
    }

    if (normalized.contains("libcurve25519.so")) return true;
    return normalized.equals("lib") || normalized.startsWith("lib/");
  }

  private static void copyRecursive(@NonNull File from, @NonNull File to) throws IOException {
    if (from.isDirectory()) {
      File[] children = from.listFiles();
      if (children == null) throw new IOException("Cannot list restore directory");
      for (File c : children) {
        File dest = new File(to, c.getName());
        if (c.isDirectory()) {
          if (!dest.mkdirs() && !dest.exists())
            throw new IOException("Failed to mkdir: " + dest.getAbsolutePath());
          copyRecursive(c, dest);
        } else {
          copyFile(c, dest);
        }
      }
    } else {
      copyFile(from, to);
    }
  }

  private static void copyFile(@NonNull File from, @NonNull File to) throws IOException {
    try (FileInputStream fis = new FileInputStream(from);
         BufferedInputStream bis = new BufferedInputStream(fis);
         FileOutputStream fos = new FileOutputStream(to);
         BufferedOutputStream bos = new BufferedOutputStream(fos)) {
      byte[] buffer = new byte[64 * 1024];
      int read;
      while ((read = bis.read(buffer)) != -1) {
        bos.write(buffer, 0, read);
      }
      bos.flush();
    }
  }

  private static void deleteRecursive(@NonNull File f) throws IOException {
    if (!f.exists()) return;
    if (f.isDirectory()) {
      File[] children = f.listFiles();
      if (children == null) throw new IOException("Cannot list directory for deletion");
      for (File c : children) deleteRecursive(c);
    }
    if (!f.delete()) throw new IOException("Cannot delete restore path");
  }

  private static void publishRestoreMarker(@NonNull File marker, @NonNull String content) throws IOException {
    File parent = marker.getParentFile();
    if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
      throw new IOException("Cannot create restore marker directory");
    }
    File temporary = File.createTempFile("restore-marker-", ".tmp", parent);
    try {
      try (FileOutputStream stream = new FileOutputStream(temporary)) {
        stream.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        stream.flush();
      }
      checkImportCancelled();
      if (marker.exists() || !temporary.renameTo(marker)) {
        throw new IOException("Cannot publish restore marker");
      }
    } finally {
      if (temporary.exists() && !temporary.delete()) Log.w(TAG, "Cannot clean temporary restore marker");
    }
  }
}
