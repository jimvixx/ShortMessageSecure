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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.jimvixx.smsecure.logging.Log;
import org.mockito.MockedStatic;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public class EncryptedBackupExporterTest {

  @Rule public final TemporaryFolder appData = new TemporaryFolder();

  private final Context context = mock(Context.class);
  private final ContentResolver resolver = mock(ContentResolver.class);
  private final Uri uri = mock(Uri.class);

  @Before
  public void setUp() throws IOException {
    when(context.getContentResolver()).thenReturn(resolver);
    when(context.getFilesDir()).thenReturn(appData.newFolder("files"));
    appData.newFolder("databases");
    appData.newFolder("shared_prefs");
  }

  @Test
  public void exportsReadableZipAndClosesDestination() throws IOException {
    appData.newFolder("files", "nested");
    appData.newFolder("cache");
    byte[] attachment = {1, 2, 3};
    byte[] database = {4, 5};
    byte[] preferences = {6};
    writeInput("files/nested/attachment", attachment);
    writeInput("databases/messages.db", database);
    writeInput("shared_prefs/settings.xml", preferences);
    writeInput("files/nested/libcurve25519.so", new byte[]{7});
    writeInput("cache/excluded", new byte[]{8});
    writeInput("excluded-root-file", new byte[]{9});

    Destination destination = new Destination();
    export(destination);

    assertEquals(1, destination.closeCalls);
    verify(resolver).openOutputStream(uri, "w");
    File archive = appData.newFile("backup.zip");
    Files.write(archive.toPath(), destination.bytes.toByteArray());
    try (ZipFile zip = new ZipFile(archive)) {
      Set<String> entryNames = new HashSet<>();
      zip.stream().forEach(entry -> entryNames.add(entry.getName()));
      assertEquals(Set.of("files/", "files/nested/", "files/nested/attachment", "databases/",
                          "databases/messages.db", "shared_prefs/", "shared_prefs/settings.xml"),
                   entryNames);
      assertArrayEquals(attachment, zip.getInputStream(zip.getEntry("files/nested/attachment")).readAllBytes());
      assertArrayEquals(database, zip.getInputStream(zip.getEntry("databases/messages.db")).readAllBytes());
      assertArrayEquals(preferences, zip.getInputStream(zip.getEntry("shared_prefs/settings.xml")).readAllBytes());
    }
  }

  @Test
  public void propagatesWriteFailureFromNestedFileInLaterRoot() throws IOException {
    appData.newFolder("databases", "nested");
    byte[] payload = new byte[128 * 1024];
    new Random(1).nextBytes(payload);
    writeInput("databases/nested/payload", payload);
    Destination destination = new Destination();
    destination.writeFailure = new IOException("destination write");
    destination.closeFailure = new IOException("destination close");

    IOException failure = assertThrows(IOException.class, () -> export(destination));

    assertSame(destination.writeFailure, failure);
    assertZipWritePhase(destination, "write");
    assertArrayEquals(new Throwable[]{destination.closeFailure}, failure.getSuppressed());
    assertEquals(1, destination.closeCalls);
  }

  @Test
  public void propagatesWriteFailureDuringFileEntryClose() throws IOException {
    // This payload forces a buffered write when the deflater finishes the file entry.
    byte[] payload = new byte[8 * 1024];
    new Random(1).nextBytes(payload);
    writeInput("files/payload", payload);
    Destination destination = new Destination();
    destination.writeFailure = new IOException("file entry close write");

    assertSame(destination.writeFailure, assertThrows(IOException.class, () -> export(destination)));
    assertZipWritePhase(destination, "closeEntry");
    assertEquals(1, destination.closeCalls);
  }

  @Test
  public void propagatesWriteFailureDuringZipFinish() throws IOException {
    // Local entries fit in the buffer. The central directory forces its first write to the destination.
    for (int i = 100; i < 200; i++) {
      writeInput("files/" + i, new byte[]{1});
    }
    Destination destination = new Destination();
    destination.writeFailure = new IOException("central directory write");

    assertSame(destination.writeFailure, assertThrows(IOException.class, () -> export(destination)));
    assertZipWritePhase(destination, "finish");
    assertEquals(1, destination.closeCalls);
  }

  @Test
  public void propagatesBufferedWriteFailure() {
    Destination destination = new Destination();
    destination.writeFailure = new IOException("buffered archive write");
    destination.closeFailure = destination.writeFailure;

    assertSame(destination.writeFailure, assertThrows(IOException.class, () -> export(destination)));
    assertEquals(1, destination.closeCalls);
  }

  @Test
  public void propagatesDestinationFlushFailure() {
    Destination destination = new Destination();
    destination.flushFailure = new IOException("destination flush");

    assertSame(destination.flushFailure, assertThrows(IOException.class, () -> export(destination)));
    assertEquals(1, destination.closeCalls);
  }

  @Test
  public void propagatesDestinationCloseFailure() {
    Destination destination = new Destination();
    destination.closeFailure = new IOException("destination close");

    assertSame(destination.closeFailure, assertThrows(IOException.class, () -> export(destination)));
    assertEquals(1, destination.closeCalls);
  }

  private void writeInput(String path, byte[] bytes) throws IOException {
    Files.write(new File(appData.getRoot(), path).toPath(), bytes);
  }

  private void export(Destination destination) throws IOException {
    when(resolver.openOutputStream(uri, "w")).thenReturn(destination);
    try (MockedStatic<Log> ignored = mockStatic(Log.class)) {
      EncryptedBackupExporter.exportToUri(context, uri);
    }
  }

  private static void assertZipWritePhase(Destination destination, String method) {
    assertTrue(Arrays.stream(destination.failedWriteStack)
                     .anyMatch(frame -> frame.getClassName().equals(ZipOutputStream.class.getName()) &&
                                        frame.getMethodName().equals(method)));
  }

  private static final class Destination extends OutputStream {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private IOException writeFailure;
    private StackTraceElement[] failedWriteStack;
    private IOException flushFailure;
    private IOException closeFailure;
    private int closeCalls;

    @Override
    public void write(int value) throws IOException {
      write(new byte[]{(byte) value}, 0, 1);
    }

    @Override
    public void write(byte[] data, int offset, int length) throws IOException {
      if (writeFailure != null && failedWriteStack == null) {
        failedWriteStack = Thread.currentThread().getStackTrace();
        throw writeFailure;
      }
      bytes.write(data, offset, length);
    }

    @Override
    public void flush() throws IOException {
      if (flushFailure != null) {
        throw flushFailure;
      }
    }

    @Override
    public void close() throws IOException {
      closeCalls++;
      if (closeFailure != null) {
        throw closeFailure;
      }
    }
  }
}
