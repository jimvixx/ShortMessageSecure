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

import static org.junit.Assert.*;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Xml;
import org.jimvixx.smsecure.database.EncryptedBackupExporter;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlSerializer;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.jimvixx.smsecure.crypto.IdentityKeyUtil;
import org.jimvixx.smsecure.crypto.MasterCipher;
import org.jimvixx.smsecure.crypto.MasterSecret;
import org.jimvixx.smsecure.crypto.MasterSecretUtil;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.whispersystems.libsignal.IdentityKey;
import org.whispersystems.libsignal.IdentityKeyPair;
import org.whispersystems.libsignal.SessionBuilder;
import org.whispersystems.libsignal.SessionCipher;
import org.whispersystems.libsignal.SignalProtocolAddress;
import org.whispersystems.libsignal.ecc.Curve;
import org.whispersystems.libsignal.ecc.ECKeyPair;
import org.whispersystems.libsignal.protocol.CiphertextMessage;
import org.whispersystems.libsignal.protocol.PreKeySignalMessage;
import org.whispersystems.libsignal.protocol.SignalMessage;
import org.whispersystems.libsignal.state.PreKeyBundle;
import org.whispersystems.libsignal.state.PreKeyRecord;
import org.whispersystems.libsignal.state.SessionRecord;
import org.whispersystems.libsignal.state.SignedPreKeyRecord;
import org.whispersystems.libsignal.state.impl.InMemorySignalProtocolStore;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Incremental linked payload test; no restore or production session-store access yet. */
@RunWith(AndroidJUnit4.class)
public class Silence211SyntheticRestoreTest {
  @Test public void generatedIdentityNegotiatesAndDecryptsReconstructedSessionFrame() throws Throwable {
    Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
    String name = "synthetic-identity-" + UUID.randomUUID();
    assertTrue(name.matches("synthetic-identity-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
    SharedPreferences prefs = target.getSharedPreferences(name, Context.MODE_PRIVATE);
    assertTrue(prefs.getAll().isEmpty());
    // Claim the generated namespace only if it is empty; an existing empty collision is indistinguishable.
    boolean claimed = true;
    Context isolated = new ContextWrapper(target) {
      @Override public Context getApplicationContext() { return this; }
      @Override public SharedPreferences getSharedPreferences(String requested, int mode) {
        if (!MasterSecretUtil.PREFERENCES_NAME.equals(requested) || mode != Context.MODE_PRIVATE) throw new AssertionError("Unexpected preference access");
        return prefs;
      }
    };
    Throwable failure = null;
    try {
      MasterSecret master = MasterSecretUtil.generateMasterSecret(isolated, "synthetic-passphrase");
      assertNotNull(master);
      IdentityKeyUtil.generateIdentityKeys(isolated, master, 1, false);
      IdentityKeyPair identity = IdentityKeyUtil.getIdentityKeyPair(isolated, master, 1);
      assertNotNull(identity);
      assertNull(IdentityKeyUtil.getIdentityKeyPair(isolated, master, 2));
      InMemorySignalProtocolStore alice = new InMemorySignalProtocolStore(identity, 101);
      ECKeyPair bobKeys = Curve.generateKeyPair();
      IdentityKeyPair bobIdentity = new IdentityKeyPair(new IdentityKey(bobKeys.getPublicKey()), bobKeys.getPrivateKey());
      InMemorySignalProtocolStore bob = new InMemorySignalProtocolStore(bobIdentity, 202);
      ECKeyPair preKey = Curve.generateKeyPair(), signed = Curve.generateKeyPair();
      byte[] signature = Curve.calculateSignature(bobIdentity.getPrivateKey(), signed.getPublicKey().serialize());
      bob.storePreKey(7, new PreKeyRecord(7, preKey));
      bob.storeSignedPreKey(8, new SignedPreKeyRecord(8, 0, signed, signature));
      SignalProtocolAddress bobAddress = new SignalProtocolAddress("synthetic-bob", 1);
      SignalProtocolAddress aliceAddress = new SignalProtocolAddress("synthetic-alice", 1);
      new SessionBuilder(alice, bobAddress).process(new PreKeyBundle(202, 1, 7, preKey.getPublicKey(), 8, signed.getPublicKey(), signature, bobIdentity.getPublicKey()));
      SessionCipher aliceCipher = new SessionCipher(alice, bobAddress), bobCipher = new SessionCipher(bob, aliceAddress);
      byte[] first = "synthetic-first".getBytes(StandardCharsets.UTF_8);
      CiphertextMessage outgoing = aliceCipher.encrypt(first);
      assertEquals(CiphertextMessage.PREKEY_TYPE, outgoing.getType());
      assertArrayEquals(first, bobCipher.decrypt(new PreKeySignalMessage(outgoing.serialize())));
      byte[] response = "synthetic-response".getBytes(StandardCharsets.UTF_8);
      assertArrayEquals(response, aliceCipher.decrypt(new SignalMessage(bobCipher.encrypt(response).serialize())));
      byte[] record = alice.loadSession(bobAddress).serialize();
      byte[] encrypted = new MasterCipher(master).encryptBytes(record);
      ByteArrayOutputStream raw = new ByteArrayOutputStream();
      try (DataOutputStream out = new DataOutputStream(raw)) { out.writeInt(2); out.writeInt(encrypted.length); out.write(encrypted); }
      MasterSecret reopened = MasterSecretUtil.getMasterSecret(isolated, "synthetic-passphrase");
      assertArrayEquals(identity.serialize(), IdentityKeyUtil.getIdentityKeyPair(isolated, reopened, 1).serialize());
      try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw.toByteArray()))) {
        assertEquals(2, in.readInt());
        byte[] ciphertext = new byte[in.readInt()];
        in.readFully(ciphertext);
        assertEquals(-1, in.read());
        byte[] decoded = new MasterCipher(reopened).decryptBytes(ciphertext);
        assertArrayEquals(record, new SessionRecord(decoded).serialize());
        alice.storeSession(bobAddress, new SessionRecord(decoded));
      }
      exerciseSyntheticRestore(target, prefs.getAll(), raw.toByteArray(), record, reopened);
      byte[] after = "synthetic-after".getBytes(StandardCharsets.UTF_8);
      assertArrayEquals(after, bobCipher.decrypt(new SignalMessage(aliceCipher.encrypt(after).serialize())));
      byte[] afterResponse = "synthetic-after-response".getBytes(StandardCharsets.UTF_8);
      assertArrayEquals(afterResponse, aliceCipher.decrypt(new SignalMessage(bobCipher.encrypt(afterResponse).serialize())));
    } catch (Throwable t) {
      failure = t;
      throw t;
    } finally {
      try {
        if (!claimed) throw new AssertionError("Synthetic namespace was not claimed");
        assertTrue(name.matches("synthetic-identity-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
        Throwable clearFailure = null;
        try { assertTrue(prefs.edit().clear().commit()); }
        catch (Throwable t) { clearFailure = t; }
        try { if (Build.VERSION.SDK_INT >= 24) assertTrue(target.deleteSharedPreferences(name)); }
        catch (Throwable t) {
          if (clearFailure == null) throw t;
          clearFailure.addSuppressed(t);
        }
        if (clearFailure != null) throw clearFailure;
      } catch (Throwable cleanup) {
        if (failure != null) failure.addSuppressed(cleanup); else throw cleanup;
      }
    }
  }

  private static void exerciseSyntheticRestore(Context target, Map<String, ?> secureValues, byte[] frame,
                                                byte[] session, MasterSecret master) throws Throwable {
    Map<String, Object> defaults = new HashMap<>();
    defaults.put("last_version_code", 211);
    defaults.put("last_app_subscription_id", 1);
    defaults.put("number_for_app_subscription_id_1", "synthetic-number<&");
    byte[] secureXml = xml(secureValues), defaultXml = xml(defaults);
    assertEquals(secureValues, parseXml(secureXml));
    assertEquals(defaults, parseXml(defaultXml));
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(frame))) {
      assertEquals(2, in.readInt());
      byte[] ciphertext = new byte[in.readInt()]; in.readFully(ciphertext);
      assertEquals(-1, in.read());
      assertArrayEquals(session, new MasterCipher(master).decryptBytes(ciphertext));
    }

    File parent = target.getCacheDir().getCanonicalFile();
    File root = new File(parent, "silence211-restore-" + UUID.randomUUID());
    Context isolated = new ContextWrapper(target) {
      @Override public File getFilesDir() { return new File(root, "files"); }
      @Override public File getCacheDir() { return new File(root, "cache"); }
      @Override public File getNoBackupFilesDir() { return new File(root, "no_backup"); }
    };
    Uri provider = Uri.parse("content://" + SilenceExportTestProvider.AUTHORITY);
    Uri tree = DocumentsContract.buildTreeDocumentUri(SilenceExportTestProvider.AUTHORITY, "SilenceExport");
    Bundle files = new Bundle();
    files.putByteArray("databases/messages.db", new byte[]{1, 2, 3}); // Not a real database.
    files.putByteArray("shared_prefs/org.smssecure.smssecure_preferences.xml", defaultXml);
    files.putByteArray("shared_prefs/SecureSMS-Preferences.xml", secureXml);
    files.putByteArray("files/sessions-v2/123.1", frame); // Synthetic recipient association only.
    Bundle config = new Bundle(); config.putBundle("files", files);
    config.putStringArrayList("directories", new ArrayList<>(Arrays.asList("files", "files/sessions-v2", "databases", "shared_prefs")));
    config.putString("fault", "");
    Throwable failure = null;
    boolean rootOwned = false;
    boolean providerAttempted = false;
    try {
      guard(root, parent);
      if (!root.mkdir()) throw new IOException("Cannot create unique restore root");
      rootOwned = true;
      guard(root, parent);
      assertTrue(isolated.getFilesDir().mkdir());
      assertTrue(isolated.getCacheDir().mkdir());
      assertTrue(isolated.getNoBackupFilesDir().mkdir());
      for (String dir : Arrays.asList("files", "databases", "shared_prefs")) {
        File destination = new File(root, dir);
        if (!destination.exists()) assertTrue(destination.mkdir());
        write(new File(destination, "synthetic-old-sentinel"), new byte[]{8});
      }
      File keep = new File(root, "outside-included-sentinel"); write(keep, new byte[]{9});
      providerAttempted = true;
      if (target.getContentResolver().call(provider, "configure", null, config) == null) throw new IOException("Provider configuration unverified");
      guard(root, parent);
      File archive = SilenceBackupAdapter.createArchive(isolated, tree);
      Map<String, byte[]> archiveFiles = unzip(archive);
      assertFalse(archiveFiles.containsKey("shared_prefs/org.smssecure.smssecure_preferences.xml"));
      assertArrayEquals(defaultXml, archiveFiles.get("shared_prefs/org.jimvixx.smsecure_preferences.xml"));
      assertArrayEquals(secureXml, archiveFiles.get("shared_prefs/SecureSMS-Preferences.xml"));
      assertArrayEquals(frame, archiveFiles.get("files/sessions-v2/123.1"));
      assertArrayEquals(files.getByteArray("databases/messages.db"), archiveFiles.get("databases/messages.db"));
      guard(root, parent);
      if (!archive.getCanonicalPath().equals(archive.getAbsolutePath()) || !archive.getParentFile().getCanonicalFile().equals(isolated.getCacheDir().getCanonicalFile())) throw new IOException("Unsafe archive path");
      assertTrue(archive.delete());
      guard(root, parent);
      SilenceBackupAdapter.stageImport(isolated, tree);
      File marker = new File(root, "no_backup/pending_encrypted_restore.marker");
      assertTrue(marker.isFile());
      assertArrayEquals(frame, read(new File(root, "no_backup/restore_staging/files/sessions-v2/123.1")));
      assertArrayEquals(secureXml, read(new File(root, "no_backup/restore_staging/shared_prefs/SecureSMS-Preferences.xml")));
      assertArrayEquals(defaultXml, read(new File(root, "no_backup/restore_staging/shared_prefs/org.jimvixx.smsecure_preferences.xml")));
      assertArrayEquals(files.getByteArray("databases/messages.db"), read(new File(root, "no_backup/restore_staging/databases/messages.db")));
      guard(root, parent);
      EncryptedBackupExporter.applyPendingRestoreIfAny(isolated);
      assertFalse(marker.exists());
      assertFalse(new File(root, "no_backup/restore_staging").exists());
      String[] cacheFiles = isolated.getCacheDir().list();
      assertNotNull("Cannot list isolated archive cache", cacheFiles);
      assertEquals(0, cacheFiles.length);
      assertArrayEquals(defaultXml, read(new File(root, "shared_prefs/org.jimvixx.smsecure_preferences.xml")));
      assertArrayEquals(secureXml, read(new File(root, "shared_prefs/SecureSMS-Preferences.xml")));
      assertArrayEquals(frame, read(new File(root, "files/sessions-v2/123.1")));
      assertArrayEquals(files.getByteArray("databases/messages.db"), read(new File(root, "databases/messages.db")));
      assertEquals(secureValues, parseXml(read(new File(root, "shared_prefs/SecureSMS-Preferences.xml"))));
      assertEquals(defaults, parseXml(read(new File(root, "shared_prefs/org.jimvixx.smsecure_preferences.xml"))));
      try (DataInputStream restored = new DataInputStream(new FileInputStream(new File(root, "files/sessions-v2/123.1")))) {
        assertEquals(2, restored.readInt());
        byte[] ciphertext = new byte[restored.readInt()]; restored.readFully(ciphertext);
        assertEquals(-1, restored.read());
        assertArrayEquals(session, new MasterCipher(master).decryptBytes(ciphertext));
      }
      for (String dir : Arrays.asList("files", "databases", "shared_prefs")) assertFalse(new File(root, dir + "/synthetic-old-sentinel").exists());
      assertArrayEquals(new byte[]{9}, read(keep));
    } catch (Throwable t) { failure = t; throw t; }
    finally {
      Throwable cleanupFailure = null;
      if (providerAttempted) try {
        Bundle empty = new Bundle(); empty.putBundle("files", new Bundle());
        empty.putStringArrayList("directories", new ArrayList<>()); empty.putString("fault", "");
        if (target.getContentResolver().call(provider, "configure", null, empty) == null) throw new IOException("Provider reset unverified");
      } catch (Throwable t) { cleanupFailure = t; }
      if (rootOwned) try { guard(root, parent); deleteTree(root); }
      catch (Throwable t) { if (cleanupFailure == null) cleanupFailure = t; else cleanupFailure.addSuppressed(t); }
      if (cleanupFailure != null) {
        if (failure != null) failure.addSuppressed(cleanupFailure); else throw cleanupFailure;
      }
    }
  }

  private static void guard(File root, File parent) throws IOException {
    if (!root.getName().startsWith("silence211-restore-") || !root.getParentFile().getCanonicalFile().equals(parent)
            || !root.getCanonicalFile().equals(root.getAbsoluteFile())) throw new IOException("Unsafe restore root");
    guardTree(root);
    for (String path : Arrays.asList("files", "cache", "no_backup", "databases", "shared_prefs", "no_backup/restore_staging", "no_backup/pending_encrypted_restore.marker")) {
      File child = new File(root, path);
      if (!child.getCanonicalPath().equals(child.getAbsolutePath()) || !child.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator)) throw new IOException("Unsafe path: " + path);
    }
  }
  private static void guardTree(File file) throws IOException {
    if (!file.getCanonicalFile().equals(file.getAbsoluteFile())) throw new IOException("Symlink in fixture");
    if (file.isDirectory()) { File[] children = file.listFiles(); if (children == null) throw new IOException("Cannot list fixture"); for (File child : children) guardTree(child); }
  }
  private static void deleteTree(File file) throws IOException {
    if (file.isDirectory()) { File[] children = file.listFiles(); if (children == null) throw new IOException("Cannot list fixture"); for (File child : children) deleteTree(child); }
    if (!file.delete()) throw new IOException("Cannot delete synthetic fixture");
  }
  private static void write(File file, byte[] bytes) throws IOException { try (FileOutputStream out = new FileOutputStream(file)) { out.write(bytes); } }
  private static byte[] read(File file) throws IOException {
    try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[4096]; int count; while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count); return out.toByteArray();
    }
  }
  private static Map<String, byte[]> unzip(File file) throws IOException {
    Map<String, byte[]> result = new HashMap<>();
    try (ZipInputStream zip = new ZipInputStream(new FileInputStream(file))) {
      ZipEntry entry; byte[] buffer = new byte[4096];
      while ((entry = zip.getNextEntry()) != null) { ByteArrayOutputStream out = new ByteArrayOutputStream(); int count; while ((count = zip.read(buffer)) != -1) out.write(buffer, 0, count); assertNull(result.put(entry.getName(), out.toByteArray())); }
    }
    return result;
  }
  private static byte[] xml(Map<String, ?> values) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream(); XmlSerializer xml = Xml.newSerializer();
    xml.setOutput(out, "UTF-8"); xml.startDocument("UTF-8", true); xml.startTag(null, "map");
    for (Map.Entry<String, ?> entry : values.entrySet()) {
      Object value = entry.getValue();
      if (value instanceof String) { xml.startTag(null, "string"); xml.attribute(null, "name", entry.getKey()); xml.text((String) value); xml.endTag(null, "string"); }
      else if (value instanceof Integer || value instanceof Boolean) { String type = value instanceof Integer ? "int" : "boolean"; xml.startTag(null, type); xml.attribute(null, "name", entry.getKey()); xml.attribute(null, "value", value.toString()); xml.endTag(null, type); }
      else throw new IOException("Unsupported preference type");
    }
    xml.endTag(null, "map"); xml.endDocument(); return out.toByteArray();
  }
  private static Map<String, Object> parseXml(byte[] bytes) throws Exception {
    Map<String, Object> result = new HashMap<>(); XmlPullParser parser = Xml.newPullParser(); parser.setInput(new ByteArrayInputStream(bytes), "UTF-8");
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
      if (parser.getEventType() != XmlPullParser.START_TAG || "map".equals(parser.getName())) continue;
      String type = parser.getName(), name = parser.getAttributeValue(null, "name"), value = parser.getAttributeValue(null, "value");
      Object parsed; if ("string".equals(type)) parsed = parser.nextText(); else if ("int".equals(type)) parsed = Integer.parseInt(value); else if ("boolean".equals(type)) parsed = Boolean.parseBoolean(value); else throw new IOException("Unexpected preference type");
      if (name == null || result.put(name, parsed) != null) throw new IOException("Duplicate preference");
    }
    return result;
  }
}
