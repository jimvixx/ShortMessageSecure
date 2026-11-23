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

import android.content.Context;
import android.content.ContextWrapper;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.media.MediaPlayer;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.jimvixx.smsecure.MmsAudioPlaybackLoader;
import org.jimvixx.smsecure.crypto.EncryptingPartOutputStream;
import org.jimvixx.smsecure.crypto.MasterSecret;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(AndroidJUnit4.class)
public final class MmsAudioPlaybackLoaderTest {
  private static final long MMS_ID = 6101;
  private static final long PART_ID = 7101;
  private static final long UNIQUE_ID = 9101;

  private Context baseContext;
  private Context fileContext;
  private File testRoot;
  private File partsDirectory;
  private File cacheDirectory;
  private File databaseFile;
  private SQLiteOpenHelper helper;
  private AttachmentDatabase attachments;
  private MasterSecret masterSecret;
  private final List<File> fixtureFiles = new ArrayList<>();

  @Before public void setUp() throws Exception {
    baseContext = ApplicationProvider.getApplicationContext();
    testRoot = new File(baseContext.getCacheDir(), "mms-audio-" + System.nanoTime());
    assertTrue(testRoot.mkdirs());
    cacheDirectory = new File(testRoot, "cache");
    assertTrue(cacheDirectory.mkdirs());
    partsDirectory = baseContext.getDir("parts", Context.MODE_PRIVATE).getCanonicalFile();
    final String prefix = Long.toHexString(System.nanoTime());
    fileContext = new ContextWrapper(baseContext) {
      @Override public File getDir(String name, int mode) {
        return "parts".equals(name) ? partsDirectory : super.getDir(name, mode);
      }
      @Override public File getCacheDir() { return cacheDirectory; }
      @Override public Context getApplicationContext() { return this; }
    };
    databaseFile = new File(testRoot, "isolated-audio.db");
    helper = isolatedHelper();
    SQLiteDatabase db = helper.getWritableDatabase();
    db.execSQL("INSERT INTO mms (_id, thread_id, date, date_received, msg_box, read, m_type, " +
            "body, address, part_count) VALUES (?, 61, 100, 100, 1, 1, 132, 'synthetic', '+15550061', 1)",
            new Object[]{MMS_ID});
    db.execSQL("INSERT INTO mms (_id, thread_id, date, date_received, msg_box, read, m_type, " +
            "body, address, part_count) VALUES (6102, 62, 200, 200, 1, 1, 132, 'other', '+15550062', 1)");
    db.execSQL("INSERT INTO sms (_id, thread_id, date, date_sent, read, status, type, body, address) " +
            "VALUES (6101, 61, 100, 100, 1, 0, 20, 'collision', '+15550061')");
    masterSecret = secret(2);
    attachments = new AttachmentDatabase(fileContext, helper);
  }

  @After public void tearDown() {
    if (helper != null) helper.close();
    for (File file : fixtureFiles) {
      if (file.exists()) assertTrue("Could not remove fixture attachment", file.delete());
    }
    if (testRoot != null) deleteTree(testRoot);
  }

  @Test public void authenticatedWavPreparesFromMemoryAndSourceIsWipedOnClose() throws Exception {
    byte[] wav = wavBytes(4000);
    File encrypted = writeEncryptedPart("audio.wav", wav, "audio/wav", wav.length);
    byte[] ciphertextBefore = readFile(encrypted);

    MmsAudioPlaybackLoader.Result result = load(MMS_ID, PART_ID, UNIQUE_ID, masterSecret);

    assertEquals(MmsAudioPlaybackLoader.Status.READY, result.status);
    MmsAudioPlaybackLoader.AudioDataSource source = result.takeDataSource();
    result.close();
    assertNotNull(source);
    assertEquals(wav.length, source.getSize());
    byte[] loaded = new byte[wav.length];
    assertEquals(wav.length, source.readAt(0, loaded, 0, loaded.length));
    assertArrayEquals(wav, loaded);
    assertArrayEquals(ciphertextBefore, readFile(encrypted));
    assertEquals(0, countCacheArtifacts());

    MediaPlayer player = new MediaPlayer();
    CountDownLatch prepared = new CountDownLatch(1);
    CountDownLatch failed = new CountDownLatch(1);
    player.setOnPreparedListener(ignored -> prepared.countDown());
    player.setOnErrorListener((ignored, what, extra) -> {
      failed.countDown();
      return true;
    });
    try {
      player.setDataSource(source);
      player.prepareAsync();
      assertTrue("Authenticated WAV did not prepare", prepared.await(10, TimeUnit.SECONDS));
      assertEquals(1L, failed.getCount());
    } finally {
      player.release();
      source.close();
    }
    assertEquals(-1, source.getSize());
    try {
      source.readAt(0, new byte[1], 0, 1);
      fail("Closed plaintext source remained readable");
    } catch (IOException expected) {
      assertEquals(0, countCacheArtifacts());
    }
  }

  @Test public void invalidHmacAndWrongMasterKeyFailBeforePlaybackPreparation() throws Exception {
    byte[] wav = wavBytes(2000);
    File encrypted = writeEncryptedPart("badmac.wav", wav, "audio/wav", wav.length);
    corruptLastByte(encrypted);

    assertEquals(MmsAudioPlaybackLoader.Status.AUTHENTICATION_FAILED,
            load(MMS_ID, PART_ID, UNIQUE_ID, masterSecret).status);

    writeEncrypted(encrypted, wav);
    assertEquals(MmsAudioPlaybackLoader.Status.AUTHENTICATION_FAILED,
            load(MMS_ID, PART_ID, UNIQUE_ID, secret(90)).status);
  }

  @Test public void missingMmsPartAndMismatchedUniqueIdAreNotFound() throws Exception {
    byte[] wav = wavBytes(1000);
    writeEncryptedPart("identity.wav", wav, "audio/wav", wav.length);

    assertEquals(MmsAudioPlaybackLoader.Status.NOT_FOUND,
            load(MMS_ID, PART_ID + 1, UNIQUE_ID, masterSecret).status);
    assertEquals(MmsAudioPlaybackLoader.Status.NOT_FOUND,
            load(MMS_ID, PART_ID, UNIQUE_ID + 1, masterSecret).status);
    assertEquals(MmsAudioPlaybackLoader.Status.NOT_FOUND,
            load(6102, PART_ID, UNIQUE_ID, masterSecret).status);
  }

  @Test public void oversizedActualPlaintextIsRejectedEvenWhenPartSizeUnderReports() throws Exception {
    byte[] oversized = new byte[MmsAudioPlaybackLoader.MAX_AUDIO_BYTES + 1];
    Arrays.fill(oversized, (byte) 4);
    writeEncryptedPart("oversized.wav", oversized, "audio/wav", 1);

    assertEquals(MmsAudioPlaybackLoader.Status.RESOURCE_LIMIT_EXCEEDED,
            load(MMS_ID, PART_ID, UNIQUE_ID, masterSecret).status);
    assertEquals(0, countCacheArtifacts());
  }

  @Test public void unsupportedMimeAndEmptyMalformedAudioRemainUnavailable() throws Exception {
    writeEncryptedPart("unsupported.bin", new byte[]{1, 2, 3}, "application/pdf", 3);
    assertEquals(MmsAudioPlaybackLoader.Status.UNSUPPORTED_TYPE,
            load(MMS_ID, PART_ID, UNIQUE_ID, masterSecret).status);

    writeEncryptedPart("empty.wav", new byte[0], "audio/wav", 0);
    assertEquals(MmsAudioPlaybackLoader.Status.MALFORMED_AUDIO,
            load(MMS_ID, PART_ID, UNIQUE_ID, masterSecret).status);
  }

  @Test public void authenticatedButMalformedAudioFailsMediaPlayerPreparation() throws Exception {
    writeEncryptedPart("malformed.wav", new byte[]{1, 2, 3, 4}, "audio/wav", 4);
    MmsAudioPlaybackLoader.Result result = load(MMS_ID, PART_ID, UNIQUE_ID, masterSecret);
    assertEquals(MmsAudioPlaybackLoader.Status.READY, result.status);
    MmsAudioPlaybackLoader.AudioDataSource source = result.takeDataSource();
    result.close();
    assertNotNull(source);

    MediaPlayer player = new MediaPlayer();
    CountDownLatch failed = new CountDownLatch(1);
    CountDownLatch prepared = new CountDownLatch(1);
    player.setOnErrorListener((ignored, what, extra) -> {
      failed.countDown();
      return true;
    });
    player.setOnPreparedListener(ignored -> prepared.countDown());
    try {
      player.setDataSource(source);
      player.prepareAsync();
      assertTrue("Malformed audio unexpectedly prepared", failed.await(10, TimeUnit.SECONDS));
      assertEquals(1L, prepared.getCount());
    } finally {
      try {
        player.release();
      } finally {
        source.close();
      }
    }
    assertEquals(-1, source.getSize());
  }

  @Test public void cancellationRepeatedLoadsAndNoPlaintextArtifacts() throws Exception {
    byte[] cancellationPayload = new byte[MmsAudioPlaybackLoader.MAX_AUDIO_BYTES - 1024];
    File encrypted = writeEncryptedPart("cancel.wav", cancellationPayload, "audio/wav",
            cancellationPayload.length);
    CountDownLatch cancelledCallback = new CountDownLatch(1);
    MmsAudioPlaybackLoader.Request cancelled = new MmsAudioPlaybackLoader(attachments)
            .load(MMS_ID, PART_ID, UNIQUE_ID, masterSecret,
                    result -> { result.close(); cancelledCallback.countDown(); });
    cancelled.cancel();
    assertTrue(cancelled.isCancelled());
    assertFalse("Cancelled request delivered a result", cancelledCallback.await(200, TimeUnit.MILLISECONDS));

    byte[] wav = wavBytes(1500);
    encrypted = writeEncryptedPart("repeated.wav", wav, "audio/wav", wav.length);

    for (int i = 0; i < 3; i++) {
      MmsAudioPlaybackLoader.Result result = load(MMS_ID, PART_ID, UNIQUE_ID, masterSecret);
      assertEquals(MmsAudioPlaybackLoader.Status.READY, result.status);
      MmsAudioPlaybackLoader.AudioDataSource source = result.takeDataSource();
      result.close();
      assertNotNull(source);
      source.close();
      assertEquals(-1, source.getSize());
      assertEquals(0, countCacheArtifacts());
    }
    assertTrue(encrypted.isFile());
  }

  private MmsAudioPlaybackLoader.Result load(long mmsId, long partId, long uniqueId,
                                             MasterSecret secret) throws Exception {
    CountDownLatch completed = new CountDownLatch(1);
    AtomicReference<MmsAudioPlaybackLoader.Result> result = new AtomicReference<>();
    new MmsAudioPlaybackLoader(attachments).load(mmsId, partId, uniqueId, secret, loaded -> {
      result.set(loaded);
      completed.countDown();
    });
    assertTrue("Audio preparation timed out", completed.await(15, TimeUnit.SECONDS));
    return result.get();
  }

  private File writeEncryptedPart(String name, byte[] plaintext, String mime, long declaredSize)
          throws Exception {
    File file = new File(partsDirectory, "part" + Long.toHexString(System.nanoTime()) + ".mms");
    fixtureFiles.add(file);
    assertEquals(partsDirectory.getAbsolutePath(), file.getAbsoluteFile().getParent());
    writeEncrypted(file, plaintext);
    insertPart(file, mime, declaredSize);
    return file;
  }

  private void writeEncrypted(File file, byte[] plaintext) throws Exception {
    try (EncryptingPartOutputStream output = new EncryptingPartOutputStream(file, masterSecret)) {
      output.write(plaintext);
    }
  }

  private void insertPart(File file, String mime, long declaredSize) {
    SQLiteDatabase db = helper.getWritableDatabase();
    db.delete("part", "_id = ?", new String[]{String.valueOf(PART_ID)});
    db.execSQL("INSERT INTO part (_id, mid, seq, ct, unique_id, name, data_size, _data, encrypted) " +
            "VALUES (?, ?, 0, ?, ?, 'synthetic.wav', ?, ?, 1)",
            new Object[]{PART_ID, MMS_ID, mime, UNIQUE_ID, declaredSize, file.getAbsolutePath()});
  }

  private void corruptLastByte(File file) throws Exception {
    try (java.io.RandomAccessFile random = new java.io.RandomAccessFile(file, "rw")) {
      long position = random.length() - 1;
      random.seek(position);
      int value = random.read();
      random.seek(position);
      random.write(value ^ 0x01);
    }
  }

  private int countCacheArtifacts() {
    File[] files = cacheDirectory.listFiles();
    return files == null ? 0 : files.length;
  }

  private byte[] wavBytes(int samples) {
    int dataLength = samples * 2;
    ByteArrayOutputStream output = new ByteArrayOutputStream(44 + dataLength);
    writeAscii(output, "RIFF");
    writeLittleEndian(output, 36 + dataLength, 4);
    writeAscii(output, "WAVEfmt ");
    writeLittleEndian(output, 16, 4);
    writeLittleEndian(output, 1, 2);
    writeLittleEndian(output, 1, 2);
    writeLittleEndian(output, 8000, 4);
    writeLittleEndian(output, 16000, 4);
    writeLittleEndian(output, 2, 2);
    writeLittleEndian(output, 16, 2);
    writeAscii(output, "data");
    writeLittleEndian(output, dataLength, 4);
    for (int i = 0; i < samples; i++) writeLittleEndian(output, 0, 2);
    return output.toByteArray();
  }

  private void writeAscii(ByteArrayOutputStream output, String text) {
    for (int i = 0; i < text.length(); i++) output.write((byte) text.charAt(i));
  }

  private void writeLittleEndian(ByteArrayOutputStream output, int value, int bytes) {
    for (int i = 0; i < bytes; i++) output.write((value >>> (8 * i)) & 0xff);
  }

  private MasterSecret secret(int seed) {
    byte[] aes = new byte[16];
    byte[] mac = new byte[20];
    for (int i = 0; i < aes.length; i++) aes[i] = (byte) (seed + i);
    for (int i = 0; i < mac.length; i++) mac[i] = (byte) (seed + i + 30);
    return new MasterSecret(new SecretKeySpec(aes, "AES"),
            new SecretKeySpec(mac, "HmacSHA1"));
  }

  private SQLiteOpenHelper isolatedHelper() throws Exception {
    Class<?> helperClass = DatabaseFactory.class.getDeclaredClasses()[0];
    Constructor<?> constructor = helperClass.getDeclaredConstructor(Context.class, String.class,
            SQLiteDatabase.CursorFactory.class, int.class);
    constructor.setAccessible(true);
    return (SQLiteOpenHelper) constructor.newInstance(baseContext, databaseFile.getPath(), null, 38);
  }

  private byte[] readFile(File file) throws Exception {
    try (InputStream input = new FileInputStream(file)) {
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int count;
      while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
      return output.toByteArray();
    }
  }

  private void deleteTree(File file) {
    File[] children = file.listFiles();
    if (children != null) for (File child : children) deleteTree(child);
    file.delete();
  }
}
