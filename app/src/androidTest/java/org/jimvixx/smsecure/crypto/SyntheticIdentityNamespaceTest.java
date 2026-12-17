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
import android.os.Build;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestRule;
import org.junit.runner.RunWith;
import org.junit.runners.model.Statement;
import org.whispersystems.libsignal.IdentityKeyPair;

import java.util.Map;
import java.util.UUID;

@RunWith(AndroidJUnit4.class)
public class SyntheticIdentityNamespaceTest {
  private Context targetContext;
  private Context isolatedContext;
  private SharedPreferences preferences;
  private String preferenceName;
  private boolean namespaceClaimed;

  @Rule public final TestRule cleanup = (base, description) -> new Statement() {
    @Override public void evaluate() throws Throwable {
      Throwable failure = null;
      try {
        base.evaluate();
      } catch (Throwable t) {
        failure = t;
        throw t;
      } finally {
        try {
          cleanSyntheticPreferences();
        } catch (Throwable cleanupFailure) {
          if (failure != null) failure.addSuppressed(cleanupFailure);
          else throw cleanupFailure;
        }
      }
    }
  };

  @Before public void setUp() {
    targetContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
    preferenceName = "synthetic-identity-" + UUID.randomUUID();
    preferences = targetContext.getSharedPreferences(preferenceName, Context.MODE_PRIVATE);
    assertTrue(preferences.getAll().isEmpty());
    namespaceClaimed = true;
    // Verify the namespace is writable before generating any key material.
    assertTrue(preferences.edit().putBoolean("synthetic-write-probe", true).commit());
    assertTrue(preferences.getBoolean("synthetic-write-probe", false));
    assertTrue(preferences.edit().remove("synthetic-write-probe").commit());
    isolatedContext = new ContextWrapper(targetContext) {
      @Override public Context getApplicationContext() { return this; }

      @Override public SharedPreferences getSharedPreferences(String name, int mode) {
        // Fail closed if a future change tries to reach another preference store.
        if (!MasterSecretUtil.PREFERENCES_NAME.equals(name) || mode != Context.MODE_PRIVATE) {
          throw new AssertionError("Unexpected preference access: " + name);
        }
        return preferences;
      }
    };
  }

  private void cleanSyntheticPreferences() throws Throwable {
    if (!namespaceClaimed || targetContext == null || preferenceName == null || preferences == null) return;
    // Never pass an ordinary application preference name to the deletion API.
    if (!preferenceName.matches("synthetic-identity-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
      throw new AssertionError("Refusing to clean unexpected preference namespace");
    }
    Throwable clearFailure = null;
    try {
      assertTrue("Failed to clear synthetic preferences", preferences.edit().clear().commit());
    } catch (Throwable t) {
      clearFailure = t;
    }
    try {
      if (Build.VERSION.SDK_INT >= 24) {
        assertTrue("Failed to delete synthetic preferences", targetContext.deleteSharedPreferences(preferenceName));
      }
    } catch (Throwable deleteFailure) {
      if (clearFailure == null) throw deleteFailure;
      clearFailure.addSuppressed(deleteFailure);
    }
    if (clearFailure != null) throw clearFailure;
  }

  @Test public void generatedIdentityIsAvailableOnlyInItsSubscriptionNamespace() throws Exception {
    MasterSecret secret = MasterSecretUtil.generateMasterSecret(isolatedContext, "synthetic-passphrase");
    assertNotNull(secret);
    IdentityKeyUtil.generateIdentityKeys(isolatedContext, secret, 1, false);

    IdentityKeyPair original = IdentityKeyUtil.getIdentityKeyPair(isolatedContext, secret, 1);
    assertNotNull(original);
    String fingerprint = original.getPublicKey().getFingerprint();
    byte[] serialized = original.serialize();
    Map<String, ?> before = preferences.getAll();

    assertFalse(IdentityKeyUtil.hasIdentityKey(isolatedContext, 2));
    assertNull(IdentityKeyUtil.getIdentityKey(isolatedContext, 2));
    assertNull(IdentityKeyUtil.getIdentityKeyPair(isolatedContext, secret, 2));

    MasterSecret reopened = MasterSecretUtil.getMasterSecret(isolatedContext, "synthetic-passphrase");
    IdentityKeyPair reloaded = IdentityKeyUtil.getIdentityKeyPair(isolatedContext, reopened, 1);
    assertNotNull(reloaded);
    assertEquals(fingerprint, reloaded.getPublicKey().getFingerprint());
    assertArrayEquals(serialized, reloaded.serialize());
    assertEquals(before, preferences.getAll());
  }
}
