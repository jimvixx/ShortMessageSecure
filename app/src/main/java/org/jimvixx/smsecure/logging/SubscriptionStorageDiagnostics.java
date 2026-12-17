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

import android.content.Context;
import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import androidx.core.content.ContextCompat;
import androidx.annotation.RequiresApi;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;
import org.xmlpull.v1.XmlPullParserException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Formats bounded synthetic or already acquired observations without disclosing their values. */
final class SubscriptionStorageDiagnostics {
  private static final String MAP = "app_subscription_id_for_device_subscription_id_";
  private static final String CONFLICT = "subscription_mapping_conflict_";
  private static final String PUB = "pref_identity_public_curve25519";
  private static final String PRIV = "pref_identity_private_curve25519";
  private static final int LIMIT = 256;

  private SubscriptionStorageDiagnostics() {}

  static String collect(Context context) {
    Map<String, ?> defaults = null, secure = null;
    // Read disk snapshots only: no SharedPreferences open, recovery or editor.
    if (Build.VERSION.SDK_INT >= 26) {
      try {
        defaults = Api26.readSnapshot(context, context.getPackageName() + "_preferences", false);
        secure = Api26.readSnapshot(context, "SecureSMS-Preferences", true);
      } catch (Exception ignored) { defaults = null; secure = null; }
    }
    List<Integer> active = null;
    String metadata = "unavailable";
    try {
      if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
        metadata = "permission_denied";
      } else {
        SubscriptionManager manager = (SubscriptionManager) context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
        if (manager == null) metadata = "manager_unavailable";
        else {
          List<SubscriptionInfo> info = manager.getActiveSubscriptionInfoList();
          if (info == null) metadata = "framework_null";
          else if (info.size() > LIMIT) metadata = "truncated";
          else {
            active = new ArrayList<>();
            for (SubscriptionInfo item : info) { if (item == null) throw new IllegalStateException(); active.add(item.getSubscriptionId()); }
            metadata = info.isEmpty() ? "empty" : "available";
          }
        }
      }
    } catch (SecurityException ignored) { metadata = "security_error"; active = null; }
    catch (RuntimeException ignored) { metadata = "runtime_error"; active = null; }
    SessionScan scan = Build.VERSION.SDK_INT < 26 ? new SessionScan("unsupported", new ArrayList<>(), false) : Api26.scanSession(context);

    return "== Subscription storage ==\npreference_source=disk_snapshot_best_effort\nsubscription_metadata=" + metadata + " session_directory=" + scan.status + "\n"
            + render(defaults, secure, scan.files, active, scan.complete) + "\n";
  }

  static final class SessionScan {
    final String status;
    final List<String> files;
    final boolean complete;
    SessionScan(String status, List<String> files, boolean complete) {
      this.status = status;
      this.files = java.util.Collections.unmodifiableList(new ArrayList<>(files));
      this.complete = complete;
    }
  }

  @RequiresApi(26)
  static final class Api26 {
    private Api26() {}

    static Map<String, ?> readSnapshot(Context context, String name, boolean identities) {
      try { return readSnapshot(context.getDataDir().toPath(), name, identities); }
      catch (Exception ignored) { return null; }
    }

    private static SessionScan scanSession(Context context) {
      try { return scanSessionPath(context.getDataDir().toPath()); }
      catch (Exception ignored) { return new SessionScan("unavailable", new ArrayList<>(), false); }
    }

    static SessionScan scanSessionPath(Path root) {
      List<String> names = new ArrayList<>();
      try {
        if (Files.isSymbolicLink(root)) return new SessionScan("unavailable", names, false);
        Path base = root.toRealPath();
        Path files = base.resolve("files"), directory = files.resolve("sessions-v2");
        if (!Files.isDirectory(files, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(files)) return new SessionScan("unavailable", names, false);
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return new SessionScan("absent", names, true);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(directory)) return new SessionScan("unavailable", names, false);
        BasicFileAttributes before = Files.readAttributes(directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (before.fileKey() == null) return new SessionScan("unavailable", names, false);
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
          int visited = 0;
          for (Path child : stream) {
            if (++visited > LIMIT || !Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) return new SessionScan("partial", new ArrayList<>(), false);
            String name = child.getFileName().toString();
            if (name.matches("[0-9]+\\.[0-9]+\\.tmp")) continue;
            String[] parts = name.split("\\.", -1);
            if (!(parts.length == 1 && longNumber(parts[0])) && !(parts.length == 2 && longNumber(parts[0]) && number(parts[1]) >= 0)) return new SessionScan("partial", new ArrayList<>(), false);
            names.add(name);
          }
        }
        BasicFileAttributes after = Files.readAttributes(directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!after.isDirectory() || !Objects.equals(before.fileKey(), after.fileKey()) || !before.lastModifiedTime().equals(after.lastModifiedTime())) return new SessionScan("partial", new ArrayList<>(), false);
        java.util.Collections.sort(names);
        return new SessionScan("available", names, true);
      } catch (Exception ignored) { return new SessionScan("unavailable", new ArrayList<>(), false); }
    }

    static boolean safePreferencePath(Path root, String name) {
      if (root == null || name == null || !name.matches("[A-Za-z0-9._-]+")) return false;
      try {
        Path dir = root.resolve("shared_prefs");
        Path file = dir.resolve(name + ".xml");
        Path backup = dir.resolve(name + ".xml.bak");
        return Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(root)
                && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(dir)
                && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(file)
                && Files.notExists(backup, LinkOption.NOFOLLOW_LINKS);
      } catch (Exception ignored) { return false; }
    }

    /** Reads only a bounded, stable on-disk snapshot. A concurrent writer still remains a race. */
    static Map<String, ?> readSnapshot(Path root, String name, boolean identities) {
      if (root == null || name == null || !name.matches("[A-Za-z0-9._-]+")) return null;
      try {
        if (Files.isSymbolicLink(root)) return null;
        Path base = root.toRealPath(), dir = base.resolve("shared_prefs");
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(dir)) return null;
        Path file = dir.resolve(name + ".xml"), backup = dir.resolve(name + ".xml.bak");
        if (!Files.notExists(backup, LinkOption.NOFOLLOW_LINKS)) return null;
        BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.isSymbolicLink() || before.size() > 1024 * 1024 || before.fileKey() == null) return null;
        Map<String, Object> values = new HashMap<>();
        try (SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
          java.io.InputStream bounded = new java.io.FilterInputStream(Channels.newInputStream(channel)) {
            long remaining = 1024 * 1024 + 1L;
            @Override public int read() throws java.io.IOException {
              if (remaining-- <= 0) throw new java.io.IOException();
              return super.read();
            }
            @Override public int read(byte[] b, int off, int len) throws java.io.IOException {
              if (remaining <= 0) throw new java.io.IOException();
              int count = super.read(b, off, (int) Math.min(len, remaining));
              if (count > 0) remaining -= count;
              return count;
            }
          };
          XmlPullParser parser = XmlPullParserFactory.newInstance().newPullParser();
          parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
          if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) throw new XmlPullParserException("Unsafe XML configuration");
          parser.setInput(bounded, "UTF-8");
          Set<String> seen = new HashSet<>();
          int depth = 0, entries = 0;
          boolean stringSet = false, rootSeen = false, rootClosed = false;
          int event;
          while ((event = parser.nextToken()) != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.DOCDECL) throw new XmlPullParserException("Document declaration prohibited");
            if (event == XmlPullParser.ENTITY_REF) {
              String entity = parser.getName();
              if (entity == null || !(entity.matches("amp|lt|gt|quot|apos|#[0-9]+|#x[0-9a-fA-F]+")) || parser.getText() == null)
                throw new XmlPullParserException("Unsupported entity");
            }
            if (event == XmlPullParser.START_TAG) {
              depth++;
              String tag = parser.getName();
              if (depth == 1) {
                if (rootSeen || !"map".equals(tag)) throw new XmlPullParserException("Invalid root");
                rootSeen = true;
              } else if (depth == 3 && stringSet && "string".equals(tag)) {
                if (++entries > 4096) throw new XmlPullParserException("Too many entries");
              } else {
                if (depth != 2 || ++entries > 4096 || !("string".equals(tag) || "int".equals(tag)
                        || "long".equals(tag) || "float".equals(tag) || "boolean".equals(tag) || "set".equals(tag)))
                  throw new XmlPullParserException("Invalid entry");
                stringSet = "set".equals(tag);
                String key = parser.getAttributeValue(null, "name");
                if (key == null || !seen.add(key)) throw new XmlPullParserException("Invalid name");
                boolean identity = key.equals(PUB) || key.equals(PRIV) || key.startsWith(PUB + "_") || key.startsWith(PRIV + "_");
                boolean mapping = key.startsWith(MAP) || key.startsWith(CONFLICT) || key.equals("last_app_subscription_id");
                if (identities && identity) {
                  if (!"string".equals(tag)) throw new XmlPullParserException("Invalid identity type");
                  values.put(key, Boolean.TRUE);
                } else if (!identities && mapping) {
                  String raw = parser.getAttributeValue(null, "value");
                  if (key.startsWith(CONFLICT)) {
                    if (!"boolean".equals(tag) || !("true".equals(raw) || "false".equals(raw))) throw new XmlPullParserException("Invalid boolean");
                    values.put(key, Boolean.valueOf(raw));
                  } else {
                    if (!"int".equals(tag) || raw == null) throw new XmlPullParserException("Invalid integer");
                    try { values.put(key, Integer.valueOf(raw)); } catch (NumberFormatException e) { throw new XmlPullParserException("Invalid integer"); }
                  }
                }
              }
            } else if (event == XmlPullParser.END_TAG) {
              if (depth == 2) stringSet = false;
              if (depth == 1) rootClosed = true;
              depth--;
            }
          }
          if (!rootSeen || !rootClosed || depth != 0) throw new XmlPullParserException("Incomplete document");
        }
        BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!after.isRegularFile() || !Objects.equals(before.fileKey(), after.fileKey()) || before.size() != after.size()
                || !before.lastModifiedTime().equals(after.lastModifiedTime()) || !Files.notExists(backup, LinkOption.NOFOLLOW_LINKS)) return null;
        return values;
      } catch (Exception ignored) { return null; }
    }

  }

  static String render(Map<String, ?> defaults, Map<String, ?> secure, List<String> files,
                       List<Integer> active, boolean complete) {
    try {
      boolean mappingAvailable = defaults != null, identityAvailable = secure != null, activeAvailable = active != null;
      if (defaults == null) defaults = java.util.Collections.emptyMap();
      if (secure == null) secure = java.util.Collections.emptyMap();
      if (active == null) active = java.util.Collections.emptyList();
      if (files == null) { files = java.util.Collections.emptyList(); complete = false; }
      boolean mappingTruncated = defaults.size() > LIMIT, identityTruncated = secure.size() > LIMIT;
      if (mappingTruncated) { defaults = java.util.Collections.emptyMap(); mappingAvailable = false; }
      if (identityTruncated) { secure = java.util.Collections.emptyMap(); identityAvailable = false; }
      if (active.size() > LIMIT) { active = java.util.Collections.emptyList(); activeAvailable = false; }
      if (files.size() > LIMIT) { files = java.util.Collections.emptyList(); complete = false; }
      Map<Integer, Integer> mappings = new HashMap<>(), counts = new HashMap<>();
      Map<Integer, Integer> identity = new HashMap<>();
      Map<Integer, String> conflictFlags = new HashMap<>();
      Set<Integer> owners = new HashSet<>(), activeIds = new HashSet<>(), conflicts = new HashSet<>();
      boolean ambiguous = false, malformed = false, identityMalformed = false, legacy = false;
      for (Integer id : active) if (id == null || id < 0 || !activeIds.add(id)) ambiguous = true;
      for (Map.Entry<String, ?> entry : defaults.entrySet()) {
        String key = entry.getKey();
        if (key == null) { malformed = true; continue; }
        if (key.startsWith(CONFLICT)) {
          int id = number(key.substring(CONFLICT.length()));
          if (id < 0 || !(entry.getValue() instanceof Boolean)) { if (id >= 0) { conflictFlags.put(id, "unknown"); conflicts.add(id); } malformed = true; continue; }
          conflictFlags.put(id, Boolean.TRUE.equals(entry.getValue()) ? "true" : "false");
          conflicts.add(id);
          if (Boolean.TRUE.equals(entry.getValue())) { conflicts.add(id); ambiguous = true; }
          continue;
        }
        if (!key.startsWith(MAP)) continue;
        int device = number(key.substring(MAP.length()));
        Object value = entry.getValue();
        if (device < 0 || !(value instanceof Integer) || (Integer) value < 0) { malformed = true; continue; }
        int app = (Integer) value;
        if (mappings.put(device, app) != null || !owners.add(app)) ambiguous = true;
      }
      for (String key : secure.keySet()) {
        if (key == null) { identityMalformed = true; continue; }
        int bit = key.startsWith(PUB + "_") ? 1 : key.startsWith(PRIV + "_") ? 2 : 0;
        if (bit == 0) continue;
        int id = number(key.substring((bit == 1 ? PUB : PRIV).length() + 1));
        if (id < 0) { identityMalformed = true; continue; }
        identity.put(id, identity.getOrDefault(id, 0) | bit);
      }
      for (String file : files) {
        if (file == null) { complete = false; continue; }
        String[] parts = file.split("\\.", -1);
        if (parts.length == 1 && longNumber(parts[0])) { legacy = true; continue; }
        if (parts.length != 2 || !longNumber(parts[0]) || number(parts[1]) < 0) { complete = false; continue; }
        int id = number(parts[1]); counts.put(id, counts.getOrDefault(id, 0) + 1);
      }
      boolean missingActive = false, stale = false;
      for (Integer device : activeIds) if (!mappings.containsKey(device)) missingActive = true;
      for (Integer device : mappings.keySet()) if (!activeIds.contains(device)) stale = true;
      String mappingStatus = !mappingAvailable || !activeAvailable || malformed ? "unknown" : ambiguous || stale ? "ambiguous" : missingActive ? "missing" : activeIds.isEmpty() ? "unknown" : "observed";
      StringBuilder out = new StringBuilder("mapping_source=").append(mappingTruncated ? "truncated" : mappingAvailable ? "available" : "unavailable").append(" identity_source=").append(identityTruncated ? "truncated" : identityAvailable ? "available" : "unavailable").append("\n").append("mapping=").append(mappingStatus).append('\n');
      Object last = defaults.get("last_app_subscription_id");
      out.append("last_app_id_status=").append(!mappingAvailable ? "unknown" : last == null ? "missing" : last instanceof Integer && (Integer) last >= 0 ? "present" : "malformed").append('\n');
      out.append("session_files=").append(complete ? "complete" : "unknown").append('\n');
      List<Integer> devices = new ArrayList<>(mappings.keySet()); java.util.Collections.sort(devices);
      for (Integer device : devices) out.append("device_id=").append(device).append(" app_id=").append(mappings.get(device)).append('\n');
      TreeSet<Integer> ids = new TreeSet<>(); ids.addAll(identity.keySet()); if (complete) ids.addAll(counts.keySet()); ids.addAll(mappings.values()); ids.addAll(conflicts);
      for (Integer id : ids) {
        int state = identity.getOrDefault(id, 0);
        out.append("app_id=").append(id).append(" identity=").append(!identityAvailable || identityMalformed ? "unknown" : state == 3 ? "both_present" : state == 1 ? "public_only" : state == 2 ? "private_only" : "neither")
                .append(" session_files=").append(complete ? Integer.toString(counts.getOrDefault(id, 0)) : "unknown");
        out.append(" conflict=").append(!mappingAvailable ? "unknown" : conflictFlags.getOrDefault(id, malformed ? "unknown" : "false"));
        boolean joined = false, missing = false;
        for (Integer device : activeIds) {
          Integer mapped = mappings.get(device);
          if (mapped == null) missing = true; else if (mapped.equals(id)) joined = true;
        }
        out.append(" namespace_relation=").append(!"observed".equals(mappingStatus) || !identityAvailable || identityMalformed || !complete || missing ? "unknown" : joined ? "active_mapping_observed" : "unmatched").append('\n');
      }
      int bits = (secure.containsKey(PUB) ? 1 : 0) | (secure.containsKey(PRIV) ? 2 : 0);
      out.append("legacy_identity=").append(!identityAvailable || identityMalformed ? "unknown" : bits == 3 ? "both_present" : bits == 0 ? "none" : "partial").append('\n');
      out.append("legacy_session=").append(!complete ? "unknown" : legacy ? "present" : "none").append('\n');
      out.append("crypto_validation=not_checked\n");
      return out.toString();
    } catch (RuntimeException e) {
      return "metadata=unavailable mapping=unknown identity=unknown session_files=unknown crypto_validation=not_checked\n";
    }
  }

  private static int number(String value) {
    if (!value.matches("0|[1-9][0-9]{0,9}")) return -1;
    try { return Integer.parseInt(value); } catch (NumberFormatException e) { return -1; }
  }
  private static boolean longNumber(String value) {
    if (!value.matches("0|[1-9][0-9]{0,18}")) return false;
    try { Long.parseLong(value); return true; } catch (NumberFormatException e) { return false; }
  }
}
