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

package org.jimvixx.smsecure.util.dualsim;

import android.content.Context;
import android.content.SharedPreferences;
import android.telephony.SubscriptionInfo;
import android.text.TextUtils;
import androidx.preference.PreferenceManager;
import org.jimvixx.smsecure.crypto.IdentityKeyUtil;
import org.jimvixx.smsecure.crypto.MasterSecret;
import org.jimvixx.smsecure.crypto.storage.SMSecureSessionStore;
import org.jimvixx.smsecure.logging.Log;
import org.jimvixx.smsecure.recipients.Recipient;
import org.jimvixx.smsecure.recipients.RecipientFactory;
import org.jimvixx.smsecure.recipients.Recipients;
import org.jimvixx.smsecure.util.SMSecurePreferences;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Synthetic library-level handshake with production identity and encrypted session storage. */
@SuppressWarnings("deprecation")
public class Silence211NegotiatedSessionTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();
  private static final SignalProtocolAddress BOB = new SignalProtocolAddress("synthetic-bob", 1);
  private static final SignalProtocolAddress ALICE = new SignalProtocolAddress("synthetic-alice", 1);

  @Test public void numberOnlyMappingKeepsNegotiatedIdentityAndSessionAtOriginalId() throws Exception {
    Context context = mock(Context.class);
    when(context.getApplicationContext()).thenReturn(context);
    File root = temporaryFolder.newFolder("synthetic-session");
    when(context.getFilesDir()).thenReturn(root);
    Map<String, Object> defaults = historicalPreferences();
    Map<String, Object> secureValues = new HashMap<>();
    SharedPreferences secure = preferences(secureValues);
    SharedPreferences defaultPrefs = preferences(defaults);
    when(context.getSharedPreferences(eq("SecureSMS-Preferences"), anyInt())).thenReturn(secure);
    Recipient recipient = mock(Recipient.class);
    Recipients recipients = mock(Recipients.class);
    when(recipient.getRecipientId()).thenReturn(123L);
    when(recipients.getPrimaryRecipient()).thenReturn(recipient);
    KeyGenerator aes = KeyGenerator.getInstance("AES");
    aes.init(128);
    KeyGenerator mac = KeyGenerator.getInstance("HmacSHA1");
    MasterSecret secret = new MasterSecret(new SecretKeySpec(aes.generateKey().getEncoded(), "AES"),
            new SecretKeySpec(mac.generateKey().getEncoded(), "HmacSHA1"));

    try (MockedStatic<PreferenceManager> prefMock = mockStatic(PreferenceManager.class);
         MockedStatic<TextUtils> textMock = mockStatic(TextUtils.class);
         MockedStatic<RecipientFactory> recipientsMock = mockStatic(RecipientFactory.class);
         MockedStatic<Log> logMock = mockStatic(Log.class)) {
      prefMock.when(() -> PreferenceManager.getDefaultSharedPreferences(context)).thenReturn(defaultPrefs);
      textMock.when(() -> TextUtils.isEmpty(nullable(CharSequence.class))).thenAnswer(i -> {
        CharSequence value = i.getArgument(0);
        return value == null || value.length() == 0;
      });
      recipientsMock.when(() -> RecipientFactory.getRecipientsFromString(context, BOB.getName(), true)).thenReturn(recipients);
      IdentityKeyUtil.generateIdentityKeys(context, secret, 1, false);
      IdentityKeyPair aliceIdentity = IdentityKeyUtil.getIdentityKeyPair(context, secret, 1);
      assertNotNull(aliceIdentity);
      SMSecureSessionStore diskStore = new SMSecureSessionStore(context, secret, 1);
      DiskBackedPeer alice = new DiskBackedPeer(aliceIdentity, diskStore);
      ECKeyPair bobIdentityKeys = Curve.generateKeyPair();
      IdentityKeyPair bobIdentity = new IdentityKeyPair(new IdentityKey(bobIdentityKeys.getPublicKey()), bobIdentityKeys.getPrivateKey());
      InMemorySignalProtocolStore bob = new InMemorySignalProtocolStore(bobIdentity, 202);
      ECKeyPair preKey = Curve.generateKeyPair();
      ECKeyPair signedPreKey = Curve.generateKeyPair();
      byte[] signature = Curve.calculateSignature(bobIdentity.getPrivateKey(), signedPreKey.getPublicKey().serialize());
      bob.storePreKey(7, new PreKeyRecord(7, preKey));
      bob.storeSignedPreKey(8, new SignedPreKeyRecord(8, 0, signedPreKey, signature));
      PreKeyBundle bundle = new PreKeyBundle(202, 1, 7, preKey.getPublicKey(), 8,
              signedPreKey.getPublicKey(), signature, bobIdentity.getPublicKey());
      new SessionBuilder(alice, BOB).process(bundle);
      SessionCipher aliceCipher = new SessionCipher(alice, BOB);
      SessionCipher bobCipher = new SessionCipher(bob, ALICE);
      CiphertextMessage initial = aliceCipher.encrypt(bytes("alice before"));
      assertEquals(CiphertextMessage.PREKEY_TYPE, initial.getType());
      assertArrayEquals(bytes("alice before"), bobCipher.decrypt(new PreKeySignalMessage(initial.serialize())));
      assertArrayEquals(bytes("bob before"), aliceCipher.decrypt(new SignalMessage(bobCipher.encrypt(bytes("bob before")).serialize())));

      // Snapshot before resolution or further messages: message exchange advances ratchets.
      String fingerprint = aliceIdentity.getPublicKey().getFingerprint();
      byte[] session = diskStore.loadSession(BOB).serialize();
      File sessionFile = new File(root, "sessions-v2/123.1");
      byte[] encrypted = Files.readAllBytes(sessionFile.toPath());
      Map<String, Object> savedKeys = new HashMap<>(secureValues);
      SubscriptionInfo phone = phone(1, null);
      int resolved = SubscriptionIdResolver.resolve(context, Collections.singletonList(phone)).get(0).appId;
      assertEquals(2, resolved);
      assertEquals(resolved, SMSecurePreferences.getAppSubscriptionId(context, 1));
      assertNull(IdentityKeyUtil.getIdentityKeyPair(context, secret, resolved));
      assertFalse(new SMSecureSessionStore(context, secret, resolved).containsSession(BOB));
      assertEquals(fingerprint, IdentityKeyUtil.getIdentityKeyPair(context, secret, 1).getPublicKey().getFingerprint());
      assertTrue(diskStore.containsSession(BOB));
      assertArrayEquals(session, diskStore.loadSession(BOB).serialize());
      assertArrayEquals(encrypted, Files.readAllBytes(sessionFile.toPath()));
      assertEquals(savedKeys, secureValues);

      defaults.clear();
      defaults.putAll(historicalPreferences());
      SMSecurePreferences.setAppSubscriptionId(context, 7, 1);
      int bound = SubscriptionIdResolver.resolve(context, Collections.singletonList(phone(7, null))).get(0).appId;
      assertEquals(1, bound);
      assertEquals(bound, SMSecurePreferences.getAppSubscriptionId(context, 7));
      assertEquals(fingerprint, IdentityKeyUtil.getIdentityKeyPair(context, secret, bound).getPublicKey().getFingerprint());
      assertTrue(new SMSecureSessionStore(context, secret, bound).containsSession(BOB));

      defaults.clear();
      defaults.putAll(historicalPreferences());
      SMSecurePreferences.setIccIdForSubscriptionId(context, 1, "synthetic-icc");
      int matched = SubscriptionIdResolver.resolve(context, Collections.singletonList(phone(9, "synthetic-icc"))).get(0).appId;
      assertEquals(1, matched);
      assertEquals(matched, SMSecurePreferences.getAppSubscriptionId(context, 9));
      assertEquals(fingerprint, IdentityKeyUtil.getIdentityKeyPair(context, secret, matched).getPublicKey().getFingerprint());
      assertTrue(new SMSecureSessionStore(context, secret, matched).containsSession(BOB));
      assertArrayEquals(session, diskStore.loadSession(BOB).serialize());
      assertArrayEquals(encrypted, Files.readAllBytes(sessionFile.toPath()));
      assertEquals(savedKeys, secureValues);

      // Keep Alice's trust/prekey state and Bob's complete state; only replace her disk store.
      alice.setSessionStore(new SMSecureSessionStore(context, secret, 1));
      aliceCipher = new SessionCipher(alice, BOB);
      assertArrayEquals(bytes("alice after"), bobCipher.decrypt(new SignalMessage(aliceCipher.encrypt(bytes("alice after")).serialize())));
      assertArrayEquals(bytes("bob after"), aliceCipher.decrypt(new SignalMessage(bobCipher.encrypt(bytes("bob after")).serialize())));
    }
  }

  @Test public void bindingAndUniqueIccControlsPreserveHistoricalId() {
    Context context = mock(Context.class);
    Map<String, Object> values = historicalPreferences();
    SharedPreferences prefs = preferences(values);
    try (MockedStatic<PreferenceManager> prefMock = mockStatic(PreferenceManager.class);
         MockedStatic<TextUtils> textMock = mockStatic(TextUtils.class)) {
      prefMock.when(() -> PreferenceManager.getDefaultSharedPreferences(context)).thenReturn(prefs);
      textMock.when(() -> TextUtils.isEmpty(nullable(CharSequence.class))).thenAnswer(i -> {
        CharSequence value = i.getArgument(0);
        return value == null || value.length() == 0;
      });
      SMSecurePreferences.setAppSubscriptionId(context, 7, 1);
      int bound = SubscriptionIdResolver.resolve(context, Collections.singletonList(phone(7, null))).get(0).appId;
      assertEquals(1, bound);
      assertEquals(bound, SMSecurePreferences.getAppSubscriptionId(context, 7));
      values.clear();
      values.putAll(historicalPreferences());
      SMSecurePreferences.setIccIdForSubscriptionId(context, 1, "synthetic-icc");
      int matched = SubscriptionIdResolver.resolve(context, Collections.singletonList(phone(9, "synthetic-icc"))).get(0).appId;
      assertEquals(1, matched);
      assertEquals(matched, SMSecurePreferences.getAppSubscriptionId(context, 9));
    }
  }

  private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }

  private static SubscriptionInfo phone(int deviceId, String icc) {
    SubscriptionInfo result = mock(SubscriptionInfo.class);
    when(result.getSubscriptionId()).thenReturn(deviceId);
    when(result.getNumber()).thenReturn("synthetic-number");
    when(result.getIccId()).thenReturn(icc);
    return result;
  }

  private static Map<String, Object> historicalPreferences() {
    Map<String, Object> values = new HashMap<>();
    values.put("last_version_code", 211);
    values.put("last_app_subscription_id", 1);
    values.put("number_for_app_subscription_id_1", "synthetic-number");
    return values;
  }

  private static SharedPreferences preferences(Map<String, Object> values) {
    SharedPreferences prefs = mock(SharedPreferences.class);
    SharedPreferences.Editor editor = mock(SharedPreferences.Editor.class);
    Map<String, Object> pending = new HashMap<>();
    when(prefs.edit()).thenReturn(editor);
    when(prefs.getAll()).thenAnswer(i -> new HashMap<>(values));
    when(prefs.contains(anyString())).thenAnswer(i -> values.containsKey(i.getArgument(0)));
    when(prefs.getString(anyString(), nullable(String.class))).thenAnswer(i -> values.getOrDefault(i.getArgument(0), i.getArgument(1)));
    when(prefs.getInt(anyString(), anyInt())).thenAnswer(i -> values.getOrDefault(i.getArgument(0), i.getArgument(1)));
    when(prefs.getBoolean(anyString(), anyBoolean())).thenAnswer(i -> values.getOrDefault(i.getArgument(0), i.getArgument(1)));
    when(editor.putString(anyString(), nullable(String.class))).thenAnswer(i -> { pending.put(i.getArgument(0), i.getArgument(1)); return editor; });
    when(editor.putInt(anyString(), anyInt())).thenAnswer(i -> { pending.put(i.getArgument(0), i.getArgument(1)); return editor; });
    when(editor.putBoolean(anyString(), anyBoolean())).thenAnswer(i -> { pending.put(i.getArgument(0), i.getArgument(1)); return editor; });
    doAnswer(i -> { values.putAll(pending); pending.clear(); return null; }).when(editor).apply();
    when(editor.commit()).thenAnswer(i -> { values.putAll(pending); pending.clear(); return true; });
    return prefs;
  }

  /** Keep identity/trust state in memory while delegating only sessions to the production store. */
  private static final class DiskBackedPeer extends InMemorySignalProtocolStore {
    private SMSecureSessionStore sessions;
    DiskBackedPeer(IdentityKeyPair identity, SMSecureSessionStore sessions) {
      super(identity, 101);
      this.sessions = sessions;
    }
    void setSessionStore(SMSecureSessionStore sessions) { this.sessions = sessions; }
    @Override public SessionRecord loadSession(SignalProtocolAddress address) { return sessions.loadSession(address); }
    @Override public void storeSession(SignalProtocolAddress address, SessionRecord record) { sessions.storeSession(address, record); }
    @Override public boolean containsSession(SignalProtocolAddress address) { return sessions.containsSession(address); }
  }
}
