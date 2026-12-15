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

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.jimvixx.smsecure.migration.restore.StagedByteSnapshot;
import org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner;

/** Internal observation is completed only after the archive closes successfully. */
final class SilenceMetadataCollector {
  static final class Observation {
    final StagedByteSnapshot snapshot;
    final RestoreSubscriptionPlanner.Backup backup;
    Observation(StagedByteSnapshot snapshot, RestoreSubscriptionPlanner.Backup backup) { this.snapshot=snapshot; this.backup=backup; }
  }
  private static final int MAX_FILE=1024*1024, MAX_TOTAL=8*1024*1024, MAX_FILES=4096;
  private final Map<String,byte[]> files = new HashMap<>();
  private final Set<String> names = new HashSet<>();
  private final Set<String> documents = new HashSet<>();
  private String currentName;
  private ByteArrayOutputStream current;
  private int total;
  private Integer currentSession;
  private boolean sessionNonempty;
  private final Set<Integer> sessionIds = new HashSet<>();
  private boolean poisoned, completed;
  private Observation observation;

  void document(String id) throws IOException {
    if (poisoned || completed || id == null || id.isEmpty() || id.length() > 4096 ||
            documents.size() >= MAX_FILES || !documents.add(id)) {
      poisoned=true; throw new IOException("Invalid document graph");
    }
  }
  void directory(String name) throws IOException {
    if (poisoned || completed || currentName != null || name == null || name.length() > 1024 ||
            name.startsWith("files/sessions-v2/") || isRelevantBackup(name) || names.size() >= MAX_FILES || !names.add(name)) {
      poisoned=true; throw new IOException("Invalid metadata directory");
    }
  }
  void beginFile(String name) throws IOException {
    if (poisoned || completed || currentName != null || name == null || name.length() > 1024 || isRelevantBackup(name) || names.size() >= MAX_FILES || !names.add(name)) {
      poisoned=true; throw new IOException("Invalid metadata observation");
    }
    currentName=name;
    if (name.startsWith("files/sessions-v2/")) {
      String filename=name.substring("files/sessions-v2/".length());
      String[] parts=filename.split("\\.",-1);
      try {
        if (parts.length != 2 || !parts[0].matches("[1-9][0-9]*") || !parts[1].matches("0|[1-9][0-9]*")) throw new NumberFormatException();
        Long.parseLong(parts[0]); currentSession=Integer.parseInt(parts[1]);
      } catch (NumberFormatException e) { poisoned=true; throw new IOException("Unsupported session filename"); }
      sessionNonempty=false;
    } else if (name.equals("shared_prefs/org.jimvixx.smsecure_preferences.xml") || name.equals("shared_prefs/SecureSMS-Preferences.xml")) current=new ByteArrayOutputStream();
  }
  void written(byte[] data,int offset,int length) throws IOException {
    if (poisoned || currentName == null || data == null || offset < 0 || length < 0 || offset > data.length-length) {
      poisoned=true; throw new IOException("Invalid metadata write");
    }
    if (currentSession != null && length > 0) sessionNonempty=true;
    if (current != null) {
      if (length > MAX_FILE-current.size() || length > MAX_TOTAL-total) { poisoned=true; throw new IOException("Metadata limit exceeded"); }
      current.write(data,offset,length); total+=length;
    }
  }
  void endFile() throws IOException {
    if (poisoned || currentName == null) { poisoned=true; throw new IOException("Invalid metadata completion"); }
    if (current != null) files.put(currentName,current.toByteArray());
    if (currentSession != null) {
      if (!sessionNonempty) { poisoned=true; throw new IOException("Empty session"); }
      sessionIds.add(currentSession);
    }
    current=null; currentName=null; currentSession=null;
  }
  void complete() throws IOException {
    if (poisoned || completed || currentName != null) { poisoned=true; throw new IOException("Incomplete metadata"); }
    try {
      StagedByteSnapshot snapshot=StagedByteSnapshot.create(StagedByteSnapshot.Layout.SILENCE_NORMALIZED,files);
      StagedByteSnapshot.Parsed parsed=snapshot.parse();
      if (parsed.status != StagedByteSnapshot.ParseStatus.OK) throw new IOException("Metadata unavailable");
      RestoreSubscriptionPlanner.Backup b=parsed.backup;
      Map<Integer,RestoreSubscriptionPlanner.Namespace> namespaces=new HashMap<>(b.namespaces);
      int high=b.lastId;
      for (Integer id : sessionIds) {
        RestoreSubscriptionPlanner.Namespace n=namespaces.get(id);
        RestoreSubscriptionPlanner.Presence pub=n == null ? RestoreSubscriptionPlanner.Presence.ABSENT : n.publicKey;
        RestoreSubscriptionPlanner.Presence priv=n == null ? RestoreSubscriptionPlanner.Presence.ABSENT : n.privateKey;
        RestoreSubscriptionPlanner.Evidence identity=n == null ? RestoreSubscriptionPlanner.Evidence.ABSENT : n.identityValidity;
        namespaces.put(id,new RestoreSubscriptionPlanner.Namespace(pub,priv,RestoreSubscriptionPlanner.Presence.PRESENT,identity,RestoreSubscriptionPlanner.Evidence.UNKNOWN));
        high=Math.max(high,id);
      }
      RestoreSubscriptionPlanner.Backup merged=new RestoreSubscriptionPlanner.Backup(b.source,b.filesComplete,b.databaseComplete,b.preferencesComplete,
              b.bindings,b.iccs,namespaces,high,b.mappingsEvidence,b.conflictEvidence,b.inventoryEvidence,b.iccEvidence,b.conflicts);
      observation=new Observation(snapshot,merged); completed=true;
    } catch (IllegalArgumentException e) { poisoned=true; throw new IOException("Invalid metadata",e); }
  }
  private static boolean isRelevantBackup(String name) {
    return name.equals("shared_prefs/org.smssecure.smssecure_preferences.xml.bak") ||
            name.equals("shared_prefs/org.jimvixx.smsecure_preferences.xml.bak") ||
            name.equals("shared_prefs/SecureSMS-Preferences.xml.bak") ||
            name.equals("shared_prefs/org.smssecure.smssecure_preferences.xml");
  }
  Observation result() { return observation; }
}
