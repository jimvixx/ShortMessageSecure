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
import org.jimvixx.smsecure.crypto.IdentityKeyUtil;
import org.jimvixx.smsecure.crypto.MasterSecret;
import org.jimvixx.smsecure.crypto.MasterSecretUtil;
import org.jimvixx.smsecure.logging.Log;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.SecretKeySpec;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Exercises real identity generation using only synthetic in-memory preferences. */
public class PartialIdentityGenerationTest {
  private final Context context = mock(Context.class);
  private final Map<String, String> values = new HashMap<>();
  private MasterSecret secret;
  private String pub(int id) { return IdentityKeyUtil.getIdentityPublicKeyDjbPref(id); }
  private String priv(int id) { return IdentityKeyUtil.getIdentityPrivateKeyDjbPref(id); }
  private SubscriptionInfoCompat subscription(int id) {
    SubscriptionInfoCompat result = mock(SubscriptionInfoCompat.class);
    when(result.getSubscriptionId()).thenReturn(id); return result;
  }
  @Before public void setup() throws Exception {
    SharedPreferences preferences = mock(SharedPreferences.class);
    SharedPreferences.Editor editor = mock(SharedPreferences.Editor.class);
    when(context.getApplicationContext()).thenReturn(context);
    when(context.getSharedPreferences(MasterSecretUtil.PREFERENCES_NAME, 0)).thenReturn(preferences);
    when(preferences.contains(anyString())).thenAnswer(i -> values.containsKey(i.getArgument(0)));
    when(preferences.getString(anyString(), isNull())).thenAnswer(i -> values.get(i.getArgument(0)));
    when(preferences.edit()).thenReturn(editor);
    when(editor.putString(anyString(), anyString())).thenAnswer(i -> { values.put(i.getArgument(0), i.getArgument(1)); return editor; });
    when(editor.commit()).thenReturn(true);
    KeyGenerator aes = KeyGenerator.getInstance("AES"); aes.init(128);
    KeyGenerator mac = KeyGenerator.getInstance("HmacSHA1");
    secret = new MasterSecret(new SecretKeySpec(aes.generateKey().getEncoded(), "AES"),
            new SecretKeySpec(mac.generateKey().getEncoded(), "HmacSHA1"));
  }
  private void generate(SubscriptionInfoCompat... subscriptions) {
    try (MockedStatic<Log> log = mockStatic(Log.class)) {
      DualSimUtil.generateKeysIfDoNotExist(context, secret, Arrays.asList(subscriptions), false);
    }
  }
  @Test public void publicOnlyIsPreservedAcrossRepeatedCalls() {
    values.put(pub(1), "synthetic-public");
    generate(subscription(1)); generate(subscription(1));
    assertEquals("synthetic-public", values.get(pub(1))); assertFalse(values.containsKey(priv(1)));
  }
  @Test public void privateOnlyIsPreservedAcrossRepeatedCalls() {
    values.put(priv(2), "synthetic-private");
    generate(subscription(2)); generate(subscription(2));
    assertEquals("synthetic-private", values.get(priv(2))); assertFalse(values.containsKey(pub(2)));
  }
  @Test public void completePairIsUntouched() {
    values.put(pub(3), "existing-public"); values.put(priv(3), "existing-private");
    Map<String, String> before = new HashMap<>(values); generate(subscription(3));
    assertEquals(before, values);
  }
  @Test public void absentPairGeneratesValidIdentityAndLeavesOtherNamespace() {
    values.put(pub(9), "other-public"); values.put(priv(9), "other-private");
    generate(subscription(4));
    assertNotNull(IdentityKeyUtil.getIdentityKeyPair(context, secret, 4));
    Map<String, String> before = new HashMap<>(values); generate(subscription(4));
    assertEquals(before, values); assertEquals("other-public", values.get(pub(9))); assertEquals("other-private", values.get(priv(9)));
  }
  @Test public void partialNamespaceDoesNotBlockOtherAbsentNamespace() {
    values.put(pub(1), "synthetic-public");
    generate(subscription(1), subscription(4));
    assertEquals("synthetic-public", values.get(pub(1))); assertFalse(values.containsKey(priv(1)));
    assertNotNull(IdentityKeyUtil.getIdentityKeyPair(context, secret, 4));
  }

}
