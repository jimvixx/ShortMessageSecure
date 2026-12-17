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
package org.jimvixx.smsecure.logging;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.util.Map;
import java.util.UUID;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 24, maxSdkVersion = 25)
public class SubscriptionStorageDiagnosticsLegacyAndroidTest {
  @Test public void reportLoadsWithoutApi26StorageAccess() throws Throwable {
    Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
    String name = "legacy-diagnostic-" + UUID.randomUUID();
    SharedPreferences preferences = target.getSharedPreferences(name, Context.MODE_PRIVATE);
    assertTrue(preferences.getAll().isEmpty());
    boolean claimed = true;
    Throwable failure = null;
    try {
      assertTrue(preferences.edit().putInt("app_subscription_id_for_device_subscription_id_7", 2)
              .putString("synthetic-secret", "SECRET_SENTINEL").commit());
      Map<String, ?> before = preferences.getAll();
      Context isolated = new ContextWrapper(target) {
        @Override public Context getApplicationContext() { return this; }
        @Override public SharedPreferences getSharedPreferences(String requested, int mode) {
          return preferences;
        }
        @Override public File getDataDir() { throw new AssertionError("Unexpected data-directory access"); }
        @Override public File getFilesDir() { throw new AssertionError("Unexpected files-directory access"); }
      };
      String report = DiagnosticInfoCollector.collect(isolated);
      int start = report.indexOf("== Subscription storage ==");
      assertTrue(start >= 0);
      int end = report.indexOf("\n== ", start + 1);
      String section = report.substring(start, end < 0 ? report.length() : end);
      assertTrue(section.contains("session_directory=unsupported"));
      assertTrue(section.contains("mapping_source=unavailable"));
      assertTrue(section.contains("identity_source=unavailable"));
      assertTrue(section.contains("crypto_validation=not_checked"));
      assertFalse(section.contains("SECRET_SENTINEL"));
      assertEquals(before, preferences.getAll());
    } catch (Throwable t) { failure = t; throw t; }
    finally {
      try {
        if (!claimed || !name.matches("legacy-diagnostic-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw new AssertionError("Unexpected namespace");
        Throwable clearFailure = null;
        try { assertTrue(preferences.edit().clear().commit()); } catch (Throwable t) { clearFailure = t; }
        try { assertTrue(target.deleteSharedPreferences(name)); }
        catch (Throwable t) { if (clearFailure == null) throw t; clearFailure.addSuppressed(t); }
        if (clearFailure != null) throw clearFailure;
      } catch (Throwable cleanup) { if (failure != null) failure.addSuppressed(cleanup); else throw cleanup; }
    }
  }
}
