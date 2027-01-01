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

package org.jimvixx.smsecure.crypto;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.jimvixx.smsecure.util.Base64;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;

@RunWith(AndroidJUnit4.class)
public class MasterSecretInitializationTest {
  private Context context;
  private SharedPreferences preferences;

  @Before
  public void setUp() {
    Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
    preferences = base.getSharedPreferences("master-secret-test-" + UUID.randomUUID(), 0);
    context = new ContextWrapper(base) {
      @Override
      public SharedPreferences getSharedPreferences(String name, int mode) {
        return preferences;
      }
    };
  }

  @After
  public void tearDown() {
    assertTrue(preferences.edit().clear().commit());
  }

  @Test
  public void repeatedInitializationPreservesKeysAndMessages() throws Exception {
    MasterSecret original = MasterSecretUtil.generateMasterSecret(context, "unencrypted");
    assertNotNull(original);
    MasterSecretUtil.generateAsymmetricMasterSecret(context, original);
    String body = new MasterCipher(original).encryptBody("synthetic message");
    Map<String, ?> before = preferences.getAll();
    assertNull(MasterSecretUtil.generateMasterSecret(context, "unencrypted"));
    assertEquals(before, preferences.getAll());
    assertEquals("synthetic message", new MasterCipher(
            MasterSecretUtil.getMasterSecret(context, "unencrypted")).decryptBody(body));
  }

  @Test
  public void passwordChangeStillPreservesMessages() throws Exception {
    MasterSecret original = MasterSecretUtil.generateMasterSecret(context, "first password");
    assertNotNull(original);
    String body = new MasterCipher(original).encryptBody("protected message");
    Map<String, ?> before = preferences.getAll();
    assertNull(MasterSecretUtil.generateMasterSecret(context, "unencrypted"));
    assertEquals(before, preferences.getAll());
    MasterSecretUtil.changeMasterSecretPassphrase(context, "first password", "second password");
    assertEquals("protected message", new MasterCipher(
            MasterSecretUtil.getMasterSecret(context, "second password")).decryptBody(body));
  }

  @Test
  public void wrongPasswordFailsMacVerification() throws Exception {
    MasterSecret original = MasterSecretUtil.generateMasterSecret(context, "correct password");
    assertNotNull(original);
    MasterSecret recovered = MasterSecretUtil.getMasterSecret(context, "correct password");
    assertArrayEquals(original.getEncryptionKey().getEncoded(), recovered.getEncryptionKey().getEncoded());
    assertArrayEquals(original.getMacKey().getEncoded(), recovered.getMacKey().getEncoded());

    try {
      MasterSecretUtil.getMasterSecret(context, "incorrect password");
      fail("Expected InvalidPassphraseException");
    } catch (InvalidPassphraseException expected) {
      assertEquals("MAC Error", expected.getMessage());
    }
  }

  @Test
  public void emptyEncryptedMasterSecretIsReportedMissing() throws Exception {
    assertNotNull(MasterSecretUtil.generateMasterSecret(context, "correct password"));
    assertMasterSecretRejected("", "Missing master_secret");
  }

  @Test
  public void invalidBase64IsReportedAsInvalidPassphrase() throws Exception {
    assertNotNull(MasterSecretUtil.generateMasterSecret(context, "correct password"));

    for (String encoded : new String[] {"A", "!!!!", "Zg=", "Zg==A"}) {
      assertTrue(preferences.edit().putString("master_secret", encoded).commit());

      try {
        MasterSecretUtil.getMasterSecret(context, "correct password");
        fail("Expected InvalidPassphraseException for malformed Base64");
      } catch (InvalidPassphraseException expected) {
        assertTrue(expected.getCause() instanceof IOException);
        assertTrue(expected.getCause().getCause() instanceof IllegalArgumentException);
      }
    }
  }

  @Test
  public void asciiWhitespaceInStoredMasterSecretIsAccepted() throws Exception {
    MasterSecret original = MasterSecretUtil.generateMasterSecret(context, "correct password");
    assertNotNull(original);
    String stored = preferences.getString("master_secret", "");
    assertTrue(preferences.edit().putString("master_secret",
            " \t" + stored.substring(0, 4) + "\r\n" + stored.substring(4)).commit());

    MasterSecret restored = MasterSecretUtil.getMasterSecret(context, "correct password");
    assertArrayEquals(original.getEncryptionKey().getEncoded(), restored.getEncryptionKey().getEncoded());
    assertArrayEquals(original.getMacKey().getEncoded(), restored.getMacKey().getEncoded());
  }

  @Test
  public void oneByteEncryptedMasterSecretFailsLengthValidation() throws Exception {
    assertNotNull(MasterSecretUtil.generateMasterSecret(context, "correct password"));
    assertMasterSecretRejected(Base64.encodeBytes(new byte[1]), "Invalid MAC data length");
  }

  @Test
  public void encryptedMasterSecretOneByteShortOfMacFailsLengthValidation() throws Exception {
    assertNotNull(MasterSecretUtil.generateMasterSecret(context, "correct password"));
    int macLength = Mac.getInstance("HmacSHA1").getMacLength();
    assertMasterSecretRejected(Base64.encodeBytes(new byte[macLength - 1]), "Invalid MAC data length");
  }

  @Test
  public void macWithoutCiphertextFailsAuthentication() throws Exception {
    assertNotNull(MasterSecretUtil.generateMasterSecret(context, "correct password"));
    byte[] stored = Base64.decode(preferences.getString("master_secret", ""));
    int macLength = Mac.getInstance("HmacSHA1").getMacLength();
    byte[] mac = Arrays.copyOfRange(stored, stored.length - macLength, stored.length);
    assertMasterSecretRejected(Base64.encodeBytes(mac), "MAC Error");
  }

  @Test
  public void corruptedMacFailsAuthentication() throws Exception {
    assertNotNull(MasterSecretUtil.generateMasterSecret(context, "correct password"));
    byte[] stored = Base64.decode(preferences.getString("master_secret", ""));
    stored[stored.length - 1] ^= 1;
    assertMasterSecretRejected(Base64.encodeBytes(stored), "MAC Error");
  }

  private void assertMasterSecretRejected(String encoded, String expectedMessage) throws Exception {
    assertTrue(preferences.edit().putString("master_secret", encoded).commit());

    try {
      MasterSecretUtil.getMasterSecret(context, "correct password");
      fail("Expected InvalidPassphraseException");
    } catch (InvalidPassphraseException expected) {
      assertEquals(expectedMessage, expected.getMessage());
    }
  }

  @Test
  public void missingInitializedFlagDoesNotPermitReplacement() {
    assertNotNull(MasterSecretUtil.generateMasterSecret(context, "unencrypted"));
    assertTrue(preferences.edit().remove("passphrase_initialized").commit());
    Map<String, ?> before = preferences.getAll();
    assertNull(MasterSecretUtil.generateMasterSecret(context, "unencrypted"));
    assertEquals(before, preferences.getAll());
  }

  @Test
  public void partialKeyMaterialIsNeverOverwritten() {
    String[] keys = {"master_secret", "encryption_salt", "mac_salt",
            "asymmetric_master_secret_curve25519_public",
            "asymmetric_master_secret_curve25519_private"};
    for (String key : keys) {
      assertTrue(preferences.edit().clear().putString(key, "invalid").commit());
      Map<String, ?> before = preferences.getAll();
      assertNull(MasterSecretUtil.generateMasterSecret(context, "unencrypted"));
      assertEquals(before, preferences.getAll());
    }
    assertTrue(preferences.edit().clear().putBoolean("passphrase_initialized", true).commit());
    assertNull(MasterSecretUtil.generateMasterSecret(context, "unencrypted"));
    assertTrue(preferences.edit().clear().putInt("passphrase_iterations", 100).commit());
    assertNull(MasterSecretUtil.generateMasterSecret(context, "unencrypted"));
  }

  @Test
  public void restoredPreferencesRemainReadableAndUnchanged() throws Exception {
    MasterSecret original = MasterSecretUtil.generateMasterSecret(context, "backup password");
    assertNotNull(original);
    String body = new MasterCipher(original).encryptBody("restored message");
    Map<String, ?> backup = preferences.getAll();
    assertTrue(preferences.edit().clear().commit());
    SharedPreferences.Editor restore = preferences.edit();
    for (Map.Entry<String, ?> entry : backup.entrySet()) {
      Object value = entry.getValue();
      if (value instanceof String) restore.putString(entry.getKey(), (String) value);
      else if (value instanceof Integer) restore.putInt(entry.getKey(), (Integer) value);
      else if (value instanceof Boolean) restore.putBoolean(entry.getKey(), (Boolean) value);
      else fail("Unexpected key preference type");
    }
    assertTrue(restore.commit());
    assertNull(MasterSecretUtil.generateMasterSecret(context, "unencrypted"));
    assertEquals(backup, preferences.getAll());
    assertEquals("restored message", new MasterCipher(
            MasterSecretUtil.getMasterSecret(context, "backup password")).decryptBody(body));
  }

  @Test
  public void concurrentInitializationCreatesOnlyOneKey() throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<MasterSecret> first = executor.submit(() -> {
        start.await();
        return MasterSecretUtil.generateMasterSecret(context, "unencrypted");
      });
      Future<MasterSecret> second = executor.submit(() -> {
        start.await();
        return MasterSecretUtil.generateMasterSecret(context, "unencrypted");
      });
      start.countDown();
      MasterSecret a = first.get(30, TimeUnit.SECONDS);
      MasterSecret b = second.get(30, TimeUnit.SECONDS);
      assertTrue((a == null) != (b == null));
      MasterSecret winner = a != null ? a : b;
      assertArrayEquals(winner.getEncryptionKey().getEncoded(),
              MasterSecretUtil.getMasterSecret(context, "unencrypted").getEncryptionKey().getEncoded());
    } finally {
      executor.shutdownNow();
    }
  }
}
