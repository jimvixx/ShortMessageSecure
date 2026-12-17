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
import org.jimvixx.smsecure.crypto.MasterSecretUtil;
import org.jimvixx.smsecure.crypto.IdentityKeyUtil;
import org.jimvixx.smsecure.crypto.storage.SMSecureSessionStore;
import org.jimvixx.smsecure.logging.Log;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Synthetic migration tests: no app preferences, database, or real session files. */
public class DualSimMigrationSafetyTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();
  private final Context context = mock(Context.class);
  private final Map<String, String> keys = new HashMap<>();

  private String pub(int id) { return IdentityKeyUtil.getIdentityPublicKeyDjbPref(id); }
  private String priv(int id) { return IdentityKeyUtil.getIdentityPrivateKeyDjbPref(id); }
  private void pair(int id, String label) { keys.put(pub(id), label + "-public"); keys.put(priv(id), label + "-private"); }

  private boolean migrate(File directory, int source, int destination) {
    when(context.getApplicationContext()).thenReturn(context);
    SharedPreferences preferences = mock(SharedPreferences.class);
    SharedPreferences.Editor editor = mock(SharedPreferences.Editor.class);
    Map<String, String> pending = new HashMap<>(keys);
    when(context.getSharedPreferences(MasterSecretUtil.PREFERENCES_NAME, 0)).thenReturn(preferences);
    when(preferences.getString(anyString(), isNull())).thenAnswer(i -> keys.get(i.getArgument(0)));
    when(preferences.edit()).thenReturn(editor);
    when(editor.putString(anyString(), anyString())).thenAnswer(i -> { pending.put(i.getArgument(0), i.getArgument(1)); return editor; });
    when(editor.remove(anyString())).thenAnswer(i -> { pending.remove(i.getArgument(0)); return editor; });
    when(editor.commit()).thenAnswer(i -> { keys.clear(); keys.putAll(pending); return true; });
    try (MockedStatic<SMSecureSessionStore> store = mockStatic(SMSecureSessionStore.class);
         MockedStatic<Log> log = mockStatic(Log.class)) {
      store.when(() -> SMSecureSessionStore.getSessionDirectory(context)).thenReturn(directory);
      return DualSimUtil.moveIdentityKeysAndSessionsToSubscriptionId(context, source, destination);
    }
  }

  private void file(File directory, String name, String content) throws Exception {
    Files.write(new File(directory, name).toPath(), content.getBytes(StandardCharsets.UTF_8));
  }
  private String read(File directory, String name) throws Exception {
    return new String(Files.readAllBytes(new File(directory, name).toPath()), StandardCharsets.UTF_8);
  }

  @Test public void completePairMovesToEmptyDestination() throws Exception {
    File dir = temporaryFolder.newFolder(); pair(-1, "old");
    migrate(dir, -1, 7);
    assertFalse(keys.containsKey(pub(-1))); assertFalse(keys.containsKey(priv(-1)));
    assertEquals("old-public", keys.get(pub(7))); assertEquals("old-private", keys.get(priv(7)));
  }

  @Test public void existingDestinationPairAndSourceArePreserved() throws Exception {
    File dir = temporaryFolder.newFolder(); pair(-1, "old"); pair(7, "existing");
    migrate(dir, -1, 7);
    assertEquals("existing-public", keys.get(pub(7))); assertEquals("existing-private", keys.get(priv(7)));
    assertEquals("old-public", keys.get(pub(-1))); assertEquals("old-private", keys.get(priv(-1)));
  }

  @Test public void partialSourceDoesNotMixWithDestination() throws Exception {
    File dir = temporaryFolder.newFolder(); keys.put(pub(-1), "old-public"); pair(7, "existing");
    migrate(dir, -1, 7);
    assertEquals("old-public", keys.get(pub(-1))); assertEquals("existing-public", keys.get(pub(7)));
    assertEquals("existing-private", keys.get(priv(7)));
  }

  @Test public void partialDestinationDoesNotConsumeCompleteSource() throws Exception {
    File dir = temporaryFolder.newFolder(); pair(-1, "old"); keys.put(priv(7), "existing-private");
    migrate(dir, -1, 7);
    assertEquals("old-public", keys.get(pub(-1))); assertEquals("old-private", keys.get(priv(-1)));
    assertFalse(keys.containsKey(pub(7))); assertEquals("existing-private", keys.get(priv(7)));
  }

  @Test public void partialSourceRemainsWhenDestinationEmpty() throws Exception {
    File dir = temporaryFolder.newFolder(); keys.put(priv(-1), "old-private");
    migrate(dir, -1, 7);
    assertEquals("old-private", keys.get(priv(-1))); assertFalse(keys.containsKey(priv(7)));
  }

  @Test public void legacyMovesButOtherSuffixedSessionsStayAndRepeatIsStable() throws Exception {
    File dir = temporaryFolder.newFolder(); file(dir, "101", "legacy"); file(dir, "102.3", "other");
    migrate(dir, -1, 7); migrate(dir, -1, 7);
    assertEquals("legacy", read(dir, "101.7")); assertFalse(new File(dir, "101").exists());
    assertTrue("other namespace must remain", new File(dir, "102.3").exists());
    assertEquals("other", read(dir, "102.3")); assertFalse(new File(dir, "102.3.7").exists());
  }

  @Test public void sessionCollisionPreservesBothAcrossRepeat() throws Exception {
    File dir = temporaryFolder.newFolder(); file(dir, "101", "source"); file(dir, "101.7", "destination");
    migrate(dir, -1, 7); migrate(dir, -1, 7);
    assertEquals("source", read(dir, "101")); assertEquals("destination", read(dir, "101.7"));
  }

  @Test public void failedRenameLeavesSourceAndRetries() throws Exception {
    File dir = mock(File.class); File source = mock(File.class);
    when(dir.exists()).thenReturn(true); when(dir.isDirectory()).thenReturn(true);
    when(dir.listFiles()).thenReturn(new File[]{source}); when(source.isFile()).thenReturn(true);
    File path = new File(temporaryFolder.newFolder(), "101");
    when(source.getName()).thenReturn("101"); when(dir.getPath()).thenReturn(path.getParent());
    when(source.getAbsolutePath()).thenReturn(path.getAbsolutePath()); when(source.renameTo(any(File.class))).thenReturn(false);
    migrate(dir, -1, 7); migrate(dir, -1, 7);
    verify(source, times(2)).renameTo(any(File.class)); assertFalse(new File(path.getAbsolutePath() + ".7").exists());
  }
  @Test public void conflictingIdentityBlocksSessionMove() throws Exception {
    File dir = temporaryFolder.newFolder(); pair(-1, "old"); pair(7, "existing"); file(dir, "101", "session");
    assertFalse(migrate(dir, -1, 7));
    assertEquals("session", read(dir, "101")); assertFalse(new File(dir, "101.7").exists());
  }

  @Test public void identicalPairAndRealCollisionRetryAreStable() throws Exception {
    File dir = temporaryFolder.newFolder(); pair(-1, "same"); pair(7, "same");
    file(dir, "101", "source"); file(dir, "101.7", "destination");
    assertFalse(migrate(dir, -1, 7)); assertFalse(keys.containsKey(pub(-1)));
    assertEquals("source", read(dir, "101")); assertEquals("destination", read(dir, "101.7"));
    assertTrue(new File(dir, "101.7").delete());
    assertTrue(migrate(dir, -1, 7)); assertEquals("source", read(dir, "101.7"));
  }

  @Test public void unexpectedAndTemporaryNamesRemain() throws Exception {
    File dir = temporaryFolder.newFolder();
    for (String name : new String[]{"001", "0", "-1", "42.tmp", "notes", "9999999999999999999999"}) file(dir, name, "unchanged");
    assertTrue(migrate(dir, -1, 7));
    for (String name : new String[]{"001", "0", "-1", "42.tmp", "notes", "9999999999999999999999"}) assertEquals("unchanged", read(dir, name));
  }

  /** Models commit(false) changing memory while leaving the durable map unchanged. */
  private SharedPreferences diskBackedPreferences(Map<String, String> disk, java.util.Queue<Boolean> outcomes) {
    SharedPreferences preferences = mock(SharedPreferences.class);
    Map<String, String> memory = new HashMap<>(disk);
    when(preferences.getString(anyString(), isNull())).thenAnswer(i -> memory.get(i.getArgument(0)));
    when(preferences.edit()).thenAnswer(i -> {
      SharedPreferences.Editor editor = mock(SharedPreferences.Editor.class);
      Map<String, String> updates = new HashMap<>();
      java.util.Set<String> removals = new java.util.HashSet<>();
      when(editor.putString(anyString(), anyString())).thenAnswer(call -> { updates.put(call.getArgument(0), call.getArgument(1)); return editor; });
      when(editor.remove(anyString())).thenAnswer(call -> { removals.add(call.getArgument(0)); return editor; });
      when(editor.commit()).thenAnswer(call -> {
        memory.putAll(updates); for (String key : removals) memory.remove(key);
        boolean result = outcomes.isEmpty() || outcomes.remove();
        if (result) { disk.clear(); disk.putAll(memory); }
        return result;
      });
      return editor;
    });
    return preferences;
  }

  private boolean migrateWithPreferences(File directory, SharedPreferences preferences) {
    when(context.getApplicationContext()).thenReturn(context);
    when(context.getSharedPreferences(MasterSecretUtil.PREFERENCES_NAME, 0)).thenReturn(preferences);
    try (MockedStatic<SMSecureSessionStore> store = mockStatic(SMSecureSessionStore.class);
         MockedStatic<Log> log = mockStatic(Log.class)) {
      store.when(() -> SMSecureSessionStore.getSessionDirectory(context)).thenReturn(directory);
      return DualSimUtil.moveIdentityKeysAndSessionsToSubscriptionId(context, -1, 7);
    }
  }

  @Test public void failedCopyKeepsSourceUntilCheckedCopyOnImmediateRetryAndRestart() throws Exception {
    File dir = temporaryFolder.newFolder(); file(dir, "101", "session"); pair(-1, "old");
    Map<String, String> disk = new HashMap<>(keys);
    java.util.Queue<Boolean> results = new java.util.ArrayDeque<>(java.util.Arrays.asList(false, false, true, true));
    SharedPreferences preferences = diskBackedPreferences(disk, results);
    assertFalse(migrateWithPreferences(dir, preferences));
    assertFalse(migrateWithPreferences(dir, preferences));
    assertEquals("old-public", disk.get(pub(-1))); assertFalse(disk.containsKey(pub(7)));
    assertEquals("session", read(dir, "101")); assertFalse(new File(dir, "101.7").exists());
    assertTrue(migrateWithPreferences(dir, preferences));
    assertEquals("old-public", disk.get(pub(7))); assertEquals("old-private", disk.get(priv(7)));
    assertFalse(disk.containsKey(pub(-1))); assertEquals("session", read(dir, "101.7"));

    File restartedDir = temporaryFolder.newFolder(); file(restartedDir, "102", "session");
    Map<String, String> restartedDisk = new HashMap<>(keys);
    assertFalse(migrateWithPreferences(restartedDir, diskBackedPreferences(restartedDisk, new java.util.ArrayDeque<>(java.util.Collections.singletonList(false)))));
    assertTrue(migrateWithPreferences(restartedDir, diskBackedPreferences(restartedDisk, new java.util.ArrayDeque<>())));
    assertEquals("old-public", restartedDisk.get(pub(7))); assertEquals("session", read(restartedDir, "102.7"));
  }

  @Test public void failedCleanupHasDurableDestinationAndPreservesSessionUntilRetry() throws Exception {
    File dir = temporaryFolder.newFolder(); file(dir, "101", "session"); pair(-1, "old");
    Map<String, String> disk = new HashMap<>(keys);
    SharedPreferences preferences = diskBackedPreferences(disk, new java.util.ArrayDeque<>(java.util.Arrays.asList(true, false)));
    assertFalse(migrateWithPreferences(dir, preferences));
    assertEquals("old-public", disk.get(pub(-1))); assertEquals("old-public", disk.get(pub(7)));
    assertEquals("old-private", disk.get(priv(7))); assertEquals("session", read(dir, "101"));
    assertTrue(migrateWithPreferences(dir, preferences)); assertEquals("session", read(dir, "101.7"));
    // A restart from the disk state left by a failed cleanup retries matching pairs.
    Map<String, String> restartDisk = new HashMap<>(keys); restartDisk.put(pub(7), "old-public"); restartDisk.put(priv(7), "old-private");
    File restartDir = temporaryFolder.newFolder(); file(restartDir, "102", "session");
    assertTrue(migrateWithPreferences(restartDir, diskBackedPreferences(restartDisk, new java.util.ArrayDeque<>())));
    assertFalse(restartDisk.containsKey(pub(-1))); assertEquals("session", read(restartDir, "102.7"));
  }

}
