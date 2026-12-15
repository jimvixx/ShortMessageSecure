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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.UUID;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 26)
public class SubscriptionStorageDiagnosticsAndroidTest {
  @Test public void androidPreferencesAndSessionSnapshotAppearAtErrorsOnly() throws Throwable {
    Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
    String token = UUID.randomUUID().toString();
    String defaultName = "diagnostic-default-" + token, secureName = "diagnostic-secure-" + token;
    Context previousLogContext = Log.getApplicationContextOrNull();
    // Log.initialize cannot restore a null or non-idempotent application context.
    assertNotNull(previousLogContext);
    assertSame(previousLogContext, previousLogContext.getApplicationContext());
    SharedPreferences[] preferences = new SharedPreferences[2];
    boolean[] claimed = new boolean[2];
    boolean rootOwned = false, logChanged = false;
    File cacheParent = target.getCacheDir().getCanonicalFile();
    File root = new File(cacheParent, "diagnostic-fixture-" + token);
    Object rootKey = null;
    Throwable failure = null;
    try {
      preferences[0] = target.getSharedPreferences(defaultName, Context.MODE_PRIVATE);
      assertTrue(preferences[0].getAll().isEmpty()); claimed[0] = true;
      preferences[1] = target.getSharedPreferences(secureName, Context.MODE_PRIVATE);
      assertTrue(preferences[1].getAll().isEmpty()); claimed[1] = true;
      if (!root.mkdir()) throw new IllegalStateException("Cannot create fixture root");
      rootOwned = true;
      rootKey = Files.readAttributes(root.toPath(), java.nio.file.attribute.BasicFileAttributes.class,
              java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey();
      assertNotNull("fixture_root_identity_unavailable", rootKey);
      final SharedPreferences defaults = preferences[0], secure = preferences[1];
      assertTrue(defaults.edit().putString("pref_log_level", "errors")
              .putInt("app_subscription_id_for_device_subscription_id_7", 2)
              .putInt("last_app_subscription_id", 2)
              .putString("number_for_app_subscription_id_1", "SECRET_PHONE<&")
              .putStringSet("unrelated-set", new HashSet<>(Arrays.asList("alpha<&", "beta")))
              .putLong("unrelated-long", 42L).putFloat("unrelated-float", 1.5f)
              .putBoolean("unrelated-boolean", true).commit());
      assertTrue(secure.edit().putString("pref_identity_public_curve25519_1", "SECRET_PUBLIC")
              .putString("pref_identity_private_curve25519_1", "SECRET_PRIVATE")
              .putStringSet("another-set", new HashSet<>(Arrays.asList("one", "two"))).commit());
      Path prefsDir = Files.createDirectory(root.toPath().resolve("shared_prefs"));
      Path targetPrefs = target.getDataDir().toPath().resolve("shared_prefs");
      Path defaultFile = prefsDir.resolve("synthetic.test_preferences.xml");
      Path secureFile = prefsDir.resolve("SecureSMS-Preferences.xml");
      Files.copy(targetPrefs.resolve(defaultName + ".xml"), defaultFile);
      Files.copy(targetPrefs.resolve(secureName + ".xml"), secureFile);
      assertAndroidParserCases(root.toPath(), prefsDir.resolve("parser-cases.xml"));
      assertNotNull("default_file_identity_unavailable", Files.readAttributes(defaultFile,
              java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey());
      try (java.nio.channels.SeekableByteChannel ignored = Files.newByteChannel(defaultFile,
              java.nio.file.StandardOpenOption.READ, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        // Verify support without printing any preference bytes.
      } catch (Exception unsupported) { throw new AssertionError("nofollow_open_unavailable"); }
      Path files = Files.createDirectory(root.toPath().resolve("files"));
      Path sessions = Files.createDirectory(files.resolve("sessions-v2"));
      Path session = sessions.resolve("987654321.1");
      Files.write(session, new byte[]{1, 2, 3});
      byte[] beforeDefault = Files.readAllBytes(defaultFile), beforeSecure = Files.readAllBytes(secureFile), beforeSession = Files.readAllBytes(session);
      Context isolated = new ContextWrapper(target) {
        @Override public Context getApplicationContext() { return this; }
        @Override public File getDataDir() { return root; }
        @Override public String getPackageName() { return "synthetic.test"; }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
          if ("synthetic.test_preferences".equals(name)) return defaults;
          if ("SecureSMS-Preferences".equals(name)) return secure;
          throw new AssertionError("Unexpected preference access");
        }
      };
      // Log's context is restored immediately; no real preference is changed.
      logChanged = true;
      Log.initialize(isolated);
      assertEquals(Log.Level.ERRORS_ONLY, Log.getLevel());
      String report = DiagnosticInfoCollector.collect(isolated);
      int sectionStart = report.indexOf("== Subscription storage ==");
      assertTrue("subscription_section_missing", sectionStart >= 0);
      int sectionEnd = report.indexOf("\n== ", sectionStart + 1);
      String section = report.substring(sectionStart, sectionEnd < 0 ? report.length() : sectionEnd);
      java.util.Map<String, ?> stored = SubscriptionStorageDiagnostics.Api26.readSnapshot(root.toPath(), "synthetic.test_preferences", false);
      java.util.Map<String, ?> identities = SubscriptionStorageDiagnostics.Api26.readSnapshot(root.toPath(), "SecureSMS-Preferences", true);
      assertNotNull("default_snapshot_unavailable", stored);
      assertNotNull("secure_snapshot_unavailable", identities);
      SubscriptionStorageDiagnostics.SessionScan scan = SubscriptionStorageDiagnostics.Api26.scanSessionPath(root.toPath());
      assertEquals("session_scan_unavailable", "available", scan.status);
      String deterministic = SubscriptionStorageDiagnostics.render(stored, identities, scan.files, java.util.Collections.singletonList(7), scan.complete);
      assertTrue("stored_mapping_missing", deterministic.contains("device_id=7 app_id=2"));
      assertTrue("stored_identity_or_session_missing", deterministic.contains("app_id=1 identity=both_present session_files=1"));
      assertTrue("report_mapping_missing", section.contains("device_id=7 app_id=2"));
      assertTrue("report_identity_or_session_missing", section.contains("app_id=1 identity=both_present session_files=1"));
      assertFalse(section.contains("SECRET_PHONE")); assertFalse(section.contains("SECRET_PRIVATE"));
      assertFalse(section.contains("SECRET_PUBLIC")); assertFalse(section.contains("987654321"));
      assertArrayEquals(beforeDefault, Files.readAllBytes(defaultFile));
      assertArrayEquals(beforeSecure, Files.readAllBytes(secureFile));
      assertArrayEquals(beforeSession, Files.readAllBytes(session));
    } catch (Throwable t) { failure = t; throw t; }
    finally {
      Throwable cleanupFailure = null;
      if (logChanged) try {
        Log.initialize(previousLogContext);
        assertSame(previousLogContext, Log.getApplicationContextOrNull());
      } catch (Throwable t) { cleanupFailure = t; }
      if (claimed[0]) try { cleanPreference(target, preferences[0], defaultName, "diagnostic-default-"); }
      catch (Throwable t) { if (cleanupFailure == null) cleanupFailure = t; else cleanupFailure.addSuppressed(t); }
      if (claimed[1]) try { cleanPreference(target, preferences[1], secureName, "diagnostic-secure-"); }
      catch (Throwable t) { if (cleanupFailure == null) cleanupFailure = t; else cleanupFailure.addSuppressed(t); }
      if (rootOwned) try {
        if (!root.getName().equals("diagnostic-fixture-" + token) || !root.getCanonicalFile().equals(root.getAbsoluteFile()) || !root.getParentFile().equals(cacheParent) || Files.isSymbolicLink(root.toPath())) throw new IllegalStateException("Unsafe fixture root");
        Object currentKey = Files.readAttributes(root.toPath(), java.nio.file.attribute.BasicFileAttributes.class,
                java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey();
        if (rootKey == null || !rootKey.equals(currentKey)) throw new IllegalStateException("Fixture root changed");
        try (java.util.stream.Stream<Path> paths = Files.walk(root.toPath())) {
          java.util.List<Path> owned = new java.util.ArrayList<>();
          paths.forEach(owned::add);
          for (Path path : owned) if (Files.isSymbolicLink(path) || !path.toRealPath().startsWith(root.toPath())) throw new IllegalStateException("Unsafe fixture child");
          owned.sort(java.util.Comparator.reverseOrder());
          for (Path path : owned) Files.delete(path);
        }
      } catch (Throwable t) { if (cleanupFailure == null) cleanupFailure = t; else cleanupFailure.addSuppressed(t); }
      if (cleanupFailure != null) { if (failure != null) failure.addSuppressed(cleanupFailure); else throw cleanupFailure; }

    }
  }

  private static void cleanPreference(Context target, SharedPreferences prefs, String name, String prefix) throws Throwable {
    if (!name.matches(prefix + "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw new AssertionError("Unexpected namespace");
    Throwable failure = null;
    try { assertTrue(prefs.edit().clear().commit()); } catch (Throwable t) { failure = t; }
    try { assertTrue(target.deleteSharedPreferences(name)); }
    catch (Throwable t) { if (failure == null) throw t; failure.addSuppressed(t); }
    if (failure != null) throw failure;
  }

  private static void assertAndroidParserCases(Path root, Path file) throws Exception {
    String valid = "<map><set name=\"set\"><string>&amp;&lt;&#65;&#x42;</string></set>"
            + "<long name=\"l\" value=\"2\"/><float name=\"f\" value=\"1.5\"/>"
            + "<boolean name=\"b\" value=\"true\"/><string name=\"s\">&quot;&apos;</string>"
            + "<int name=\"last_app_subscription_id\" value=\"2\"/></map>";
    Files.write(file, valid.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    java.util.Map<String, ?> parsed = SubscriptionStorageDiagnostics.Api26.readSnapshot(root, "parser-cases", false);
    assertNotNull("android_parser_valid_types_unavailable", parsed);
    assertEquals(2, parsed.get("last_app_subscription_id"));
    String[] invalid = {
            "<!DOCTYPE map [<!ENTITY x SYSTEM 'file:///does-not-exist'>]><map><string name='x'>&x;</string></map>",
            "<!DOCTYPE map [<!ENTITY x 'unsafe'>]><map/>",
            "<map><int name='last_app_subscription_id' value='1'/><int name='last_app_subscription_id' value='2'/></map>",
            "<map><string name='last_app_subscription_id'>wrong</string></map>",
            "<map><string name='broken'></map>"
    };
    for (String value : invalid) {
      Files.write(file, value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      assertNull("android_parser_invalid_accepted", SubscriptionStorageDiagnostics.Api26.readSnapshot(root, "parser-cases", false));
    }
    Files.write(file, new byte[1024 * 1024 + 1]);
    assertNull("android_parser_limit_accepted", SubscriptionStorageDiagnostics.Api26.readSnapshot(root, "parser-cases", false));
    Files.delete(file);
  }
}
