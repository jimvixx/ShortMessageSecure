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

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.format.DateFormat;
import androidx.preference.PreferenceManager;
import androidx.core.content.ContextCompat;
import org.jimvixx.smsecure.util.Util;
import org.mockito.MockedStatic;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class SubscriptionStorageDiagnosticsTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();
  @Test public void reportsMappingIdentityAndSessionWithoutSensitiveValues() {
    Map<String, Object> defaults = new HashMap<>();
    defaults.put("app_subscription_id_for_device_subscription_id_7", 2);
    defaults.put("number_for_app_subscription_id_1", "SECRET_PHONE");
    Map<String, Object> secure = new HashMap<>();
    secure.put("pref_identity_public_curve25519_1", "SECRET_PUBLIC");
    secure.put("pref_identity_private_curve25519_1", "SECRET_PRIVATE");
    secure.put("pref_identity_public_curve25519_2", "SECRET_PARTIAL");
    String result = SubscriptionStorageDiagnostics.render(defaults, secure,
            Arrays.asList("987654321.1", "876543210.1", "777777777"), Collections.singletonList(7), true);
    assertTrue(result.contains("device_id=7 app_id=2"));
    assertTrue(result.contains("app_id=1 identity=both_present session_files=2"));
    assertTrue(result.contains("app_id=2 identity=public_only session_files=0"));
    assertTrue(result.contains("legacy_session=present"));
    assertFalse(result.contains("SECRET"));
    assertFalse(result.contains("987654321"));
  }

  @Test public void ambiguousAndIncompleteInputsNeverClaimAbsence() {
    Map<String, Object> defaults = new HashMap<>();
    defaults.put("app_subscription_id_for_device_subscription_id_7", 2);
    defaults.put("app_subscription_id_for_device_subscription_id_9", 2);
    String result = SubscriptionStorageDiagnostics.render(defaults, Collections.emptyMap(),
            Arrays.asList("bad", "999999999999999999999999.1"), Collections.singletonList(7), false);
    assertTrue(result.contains("mapping=ambiguous"));
    assertTrue(result.contains("session_files=unknown"));
    assertFalse(result.contains("session_files=0"));
  }

  @Test public void outputIsDeterministicAndLegacyIdentityIsSeparate() {
    Map<String, Object> secure = new HashMap<>();
    secure.put("pref_identity_public_curve25519", "PRIVATE_SENTINEL");
    secure.put("pref_identity_public_curve25519_9", "X");
    secure.put("pref_identity_private_curve25519_3", "Y");
    String a = SubscriptionStorageDiagnostics.render(Collections.emptyMap(), secure,
            Arrays.asList("22.9", "33.3"), Collections.emptyList(), true);
    String b = SubscriptionStorageDiagnostics.render(Collections.emptyMap(), secure,
            Arrays.asList("33.3", "22.9"), Collections.emptyList(), true);
    assertEquals(a, b);
    assertTrue(a.contains("legacy_identity=partial"));
    assertTrue(a.indexOf("app_id=3") < a.indexOf("app_id=9"));
    assertFalse(a.contains("PRIVATE_SENTINEL"));
  }

  @Test public void collectorReadsPreferencesWithoutEditingAndHidesExceptions() {
    Context context = mock(Context.class);
    SharedPreferences defaults = mock(SharedPreferences.class);
    SharedPreferences secure = mock(SharedPreferences.class);
    when(defaults.getAll()).thenReturn(Collections.emptyMap());
    when(secure.getAll()).thenThrow(new IllegalStateException("SECRET_EXCEPTION"));
    when(context.getSharedPreferences("SecureSMS-Preferences", Context.MODE_PRIVATE)).thenReturn(secure);
    try (MockedStatic<PreferenceManager> pm = mockStatic(PreferenceManager.class)) {
      pm.when(() -> PreferenceManager.getDefaultSharedPreferences(context)).thenReturn(defaults);
      String result = SubscriptionStorageDiagnostics.collect(context);
      assertTrue(result.contains("Subscription storage"));
      assertFalse(result.contains("SECRET_EXCEPTION"));
      verify(defaults, never()).edit();
      verify(secure, never()).edit();
    }
  }

  @Test public void tooManyEntriesAndMalformedInputsDoNotInventZeros() {
    Map<String, Object> defaults = new HashMap<>();
    defaults.put("app_subscription_id_for_device_subscription_id_-1", "SECRET_VALUE");
    String result = SubscriptionStorageDiagnostics.render(defaults, Collections.emptyMap(),
            Collections.singletonList("9223372036854775808.1"), Collections.singletonList(7), true);
    assertTrue(result.contains("mapping=unknown"));
    assertFalse(result.contains("SECRET_VALUE"));
    assertFalse(result.contains("session_files=0"));
    result = SubscriptionStorageDiagnostics.render(defaults, Collections.emptyMap(),
            Collections.nCopies(257, "1.1"), Collections.emptyList(), true);
    assertTrue(result.contains("session_files=unknown"));
  }

  @Test public void fullReportIncludesRealCollectorAtErrorsOnly() {
    Context context = mock(Context.class);
    SharedPreferences defaults = mock(SharedPreferences.class);
    SharedPreferences secure = mock(SharedPreferences.class);
    Map<String, Object> mappings = new HashMap<>();
    mappings.put("app_subscription_id_for_device_subscription_id_7", 2);
    Map<String, Object> identities = new HashMap<>();
    identities.put("pref_identity_private_curve25519_1", "SECRET_PRIVATE_SENTINEL");
    doReturn(mappings).when(defaults).getAll();
    doReturn(identities).when(secure).getAll();
    when(context.getSharedPreferences("SecureSMS-Preferences", Context.MODE_PRIVATE)).thenReturn(secure);
    try (MockedStatic<PreferenceManager> pm = mockStatic(PreferenceManager.class);
         MockedStatic<DateFormat> dates = mockStatic(DateFormat.class);
         MockedStatic<ContextCompat> permissions = mockStatic(ContextCompat.class);
         MockedStatic<Util> util = mockStatic(Util.class);
         MockedStatic<Log> log = mockStatic(Log.class)) {
      pm.when(() -> PreferenceManager.getDefaultSharedPreferences(context)).thenReturn(defaults);
      log.when(Log::getLevel).thenReturn(Log.Level.ERRORS_ONLY);
      String report = DiagnosticInfoCollector.collect(context);
      assertTrue(report.contains("Log level: ERRORS_ONLY"));
      assertTrue(report.contains("== Subscription storage =="));
      assertTrue(report.contains("mapping_source=unavailable"));
      assertTrue(report.contains("identity_source=unavailable"));
      assertFalse(report.contains("SECRET_PRIVATE_SENTINEL"));
      verify(defaults, never()).edit();
      verify(secure, never()).edit();
    }
  }

  @Test public void persistedConflictAndMalformedIdentityFailClosed() {
    Map<String, Object> defaults = new HashMap<>();
    defaults.put("subscription_mapping_conflict_4", true);
    Map<String, Object> secure = new HashMap<>();
    secure.put("pref_identity_public_curve25519_bad", "SECRET_VALUE");
    String result = SubscriptionStorageDiagnostics.render(defaults, secure,
            Collections.emptyList(), Collections.singletonList(7), true);
    assertTrue(result.contains("mapping=ambiguous"));
    assertTrue(result.contains("app_id=4 identity=unknown"));
    assertTrue(result.contains("legacy_identity=unknown"));
    assertFalse(result.contains("SECRET_VALUE"));
    defaults.put("subscription_mapping_conflict_4", "BAD_VALUE");
    result = SubscriptionStorageDiagnostics.render(defaults, Collections.emptyMap(),
            Collections.emptyList(), Collections.singletonList(7), true);
    assertTrue(result.contains("mapping=unknown"));
    assertFalse(result.contains("BAD_VALUE"));
  }

  @Test public void preferenceLimitsAreIndependent() {
    Map<String, Object> defaults = new HashMap<>();
    for (int i = 0; i < 257; i++) defaults.put("unrelated_" + i, "SECRET");
    Map<String, Object> secure = new HashMap<>();
    secure.put("pref_identity_public_curve25519_1", "SECRET");
    String result = SubscriptionStorageDiagnostics.render(defaults, secure,
            Collections.emptyList(), Collections.singletonList(7), true);
    assertTrue(result.contains("mapping_source=truncated"));
    assertTrue(result.contains("app_id=1 identity=public_only"));
    assertFalse(result.contains("SECRET"));
  }

  @Test public void preferencePathRejectsMissingBackupAndSymlink() throws Exception {
    java.nio.file.Path root = temporaryFolder.getRoot().toPath();
    assertFalse(SubscriptionStorageDiagnostics.Api26.safePreferencePath(root, "synthetic"));
    java.nio.file.Path dir = java.nio.file.Files.createDirectory(root.resolve("shared_prefs"));
    java.nio.file.Path file = java.nio.file.Files.createFile(dir.resolve("synthetic.xml"));
    assertTrue(SubscriptionStorageDiagnostics.Api26.safePreferencePath(root, "synthetic"));
    java.nio.file.Path backup = java.nio.file.Files.createFile(dir.resolve("synthetic.xml.bak"));
    assertFalse(SubscriptionStorageDiagnostics.Api26.safePreferencePath(root, "synthetic"));
    java.nio.file.Files.delete(backup);
    java.nio.file.Files.delete(file);
    java.nio.file.Files.createSymbolicLink(file, root.resolve("outside"));
    assertFalse(SubscriptionStorageDiagnostics.Api26.safePreferencePath(root, "synthetic"));
  }

  @Test public void liveSessionScanCountsAndExcludesTemporaryWithoutDisclosingNames() throws Exception {
    java.nio.file.Path root = temporaryFolder.getRoot().toPath();
    java.nio.file.Path files = java.nio.file.Files.createDirectory(root.resolve("files"));
    java.nio.file.Path dir = java.nio.file.Files.createDirectory(files.resolve("sessions-v2"));
    java.nio.file.Files.createFile(dir.resolve("987654321.1"));
    java.nio.file.Files.createFile(dir.resolve("876543210"));
    java.nio.file.Files.createFile(dir.resolve("123.1.tmp"));
    SubscriptionStorageDiagnostics.SessionScan scan = SubscriptionStorageDiagnostics.Api26.scanSessionPath(root);
    assertEquals("available", scan.status);
    assertTrue(scan.complete);
    String result = SubscriptionStorageDiagnostics.render(Collections.emptyMap(), Collections.emptyMap(), scan.files, Collections.emptyList(), scan.complete);
    assertTrue(result.contains("app_id=1 identity=neither session_files=1"));
    assertTrue(result.contains("legacy_session=present"));
    assertFalse(result.contains("987654321"));
    try (java.util.stream.Stream<java.nio.file.Path> children = java.nio.file.Files.list(dir)) {
      assertEquals(3, children.count());
    }
    java.nio.file.Files.createFile(dir.resolve("bad-name"));
    scan = SubscriptionStorageDiagnostics.Api26.scanSessionPath(root);
    assertEquals("partial", scan.status);
    assertFalse(scan.complete);
  }

  @Test public void liveSessionScanRejectsSymlinkAndTruncation() throws Exception {
    java.nio.file.Path root = temporaryFolder.getRoot().toPath();
    java.nio.file.Path files = java.nio.file.Files.createDirectory(root.resolve("files"));
    java.nio.file.Path dir = java.nio.file.Files.createDirectory(files.resolve("sessions-v2"));
    for (int i = 0; i < 257; i++) java.nio.file.Files.createFile(dir.resolve(i + ".1"));
    SubscriptionStorageDiagnostics.SessionScan scan = SubscriptionStorageDiagnostics.Api26.scanSessionPath(root);
    assertEquals("partial", scan.status);
    assertTrue(scan.files.isEmpty());
    java.nio.file.Path other = java.nio.file.Files.createDirectory(root.resolve("other"));
    java.nio.file.Path link = java.nio.file.Files.createSymbolicLink(other.resolve("files"), files);
    assertEquals("unavailable", SubscriptionStorageDiagnostics.Api26.scanSessionPath(other).status);
    assertTrue(java.nio.file.Files.isSymbolicLink(link));
  }

  @Test public void lastCounterAndPerAppConflictHaveExplicitStates() {
    Map<String, Object> defaults = new HashMap<>();
    defaults.put("subscription_mapping_conflict_4", true);
    defaults.put("subscription_mapping_conflict_5", false);
    defaults.put("subscription_mapping_conflict_6", "bad");
    defaults.put("last_app_subscription_id", -1);
    String result = SubscriptionStorageDiagnostics.render(defaults, Collections.emptyMap(), Collections.emptyList(), Collections.singletonList(7), true);
    assertTrue(result.contains("last_app_id_status=malformed"));
    assertTrue(result.contains("app_id=4 identity=neither session_files=0 conflict=true"));
    assertTrue(result.contains("app_id=5 identity=neither session_files=0 conflict=false"));
    assertTrue(result.contains("app_id=6 identity=neither session_files=0 conflict=unknown"));
  }


}
