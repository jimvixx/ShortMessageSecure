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
package org.jimvixx.smsecure.migration.restore;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Pure planning model. Its inputs are assertions made by an external inventory, not live data. */
public final class RestoreSubscriptionPlanner {
  private RestoreSubscriptionPlanner() {}

  public enum Source { NATIVE, SILENCE }
  public enum Presence { PRESENT, ABSENT, UNKNOWN, INVALID }
  public enum Evidence { KNOWN, ABSENT, UNKNOWN, INVALID }
  public enum Status { READY, NEEDS_CONFIRMATION, AMBIGUOUS, INVALID, NO_RECOVERY_REQUIRED }

  public static final class Namespace {
    public final Presence publicKey, privateKey, sessions;
    public final Evidence identityValidity, sessionValidity;
    public Namespace(Presence publicKey, Presence privateKey, Presence sessions) {
      this(publicKey, privateKey, sessions, Evidence.UNKNOWN, Evidence.UNKNOWN);
    }
    public Namespace(Presence publicKey, Presence privateKey, Presence sessions, Evidence identityValidity, Evidence sessionValidity) {
      this.identityValidity = Objects.requireNonNull(identityValidity);
      this.sessionValidity = Objects.requireNonNull(sessionValidity);
      this.publicKey = Objects.requireNonNull(publicKey);
      this.privateKey = Objects.requireNonNull(privateKey);
      this.sessions = Objects.requireNonNull(sessions);
    }
  }

  /** A complete inventory must include inactive bindings and all known namespace IDs. */
  public static final class Backup {
    public final Source source;
    public final boolean filesComplete, databaseComplete, preferencesComplete;
    public final Map<Integer, Integer> bindings;
    public final Map<Integer, String> iccs;
    public final Map<Integer, Namespace> namespaces;
    public final int lastId;
    public final Evidence mappingsEvidence, conflictEvidence, inventoryEvidence, iccEvidence;
    public final boolean conflicts;
    public Backup(Source source, boolean filesComplete, boolean databaseComplete, boolean preferencesComplete,
                  Map<Integer, Integer> bindings, Map<Integer, String> iccs,
                  Map<Integer, Namespace> namespaces, int lastId) {
      this(source, filesComplete, databaseComplete, preferencesComplete, bindings, iccs, namespaces, lastId, Evidence.UNKNOWN, Evidence.UNKNOWN, Evidence.UNKNOWN, Evidence.UNKNOWN, false);
    }
    public Backup(Source source, boolean filesComplete, boolean databaseComplete, boolean preferencesComplete,
                  Map<Integer, Integer> bindings, Map<Integer, String> iccs, Map<Integer, Namespace> namespaces, int lastId,
                  Evidence mappingsEvidence, Evidence conflictEvidence, Evidence inventoryEvidence, Evidence iccEvidence, boolean conflicts) {
      this.mappingsEvidence = Objects.requireNonNull(mappingsEvidence);
      this.conflictEvidence = Objects.requireNonNull(conflictEvidence);
      this.inventoryEvidence = Objects.requireNonNull(inventoryEvidence);
      this.iccEvidence = Objects.requireNonNull(iccEvidence);
      this.conflicts = conflicts;
      this.source = Objects.requireNonNull(source);
      this.filesComplete = filesComplete;
      this.databaseComplete = databaseComplete;
      this.preferencesComplete = preferencesComplete;
      this.bindings = Collections.unmodifiableMap(new HashMap<>(bindings));
      this.iccs = Collections.unmodifiableMap(new HashMap<>(iccs));
      this.namespaces = Collections.unmodifiableMap(new HashMap<>(namespaces));
      this.lastId = lastId;
    }
  }

  public static final class Snapshot {
    public final Map<Integer, String> active;
    public final Evidence telephonyEvidence, iccEvidence;
    public Snapshot(Map<Integer, String> active) {
      this(active, Evidence.UNKNOWN, Evidence.UNKNOWN);
    }
    public Snapshot(Map<Integer, String> active, Evidence telephonyEvidence, Evidence iccEvidence) {
      this.telephonyEvidence = Objects.requireNonNull(telephonyEvidence);
      this.iccEvidence = Objects.requireNonNull(iccEvidence);
      this.active = Collections.unmodifiableMap(new HashMap<>(active));
    }
  }

  /** In-memory choice only: equality cannot establish durable consent or SIM continuity. */
  public static final class Selection {
    final Backup backup;
    final Map<Integer, String> active;
    final Evidence telephonyEvidence, iccEvidence;
    final int deviceId, historicalId;
    public Selection(Backup backup, Snapshot snapshot, int deviceId, int historicalId) {
      this.backup = backup;
      this.active = snapshot.active;
      this.telephonyEvidence = snapshot.telephonyEvidence;
      this.iccEvidence = snapshot.iccEvidence;
      this.deviceId = deviceId;
      this.historicalId = historicalId;
    }
  }

  public static final class Result {
    public final Status status;
    public final Map<Integer, Integer> bindings;
    /** Observed lower bound only for non-ready results; never an allocation authorization. */
    public final int lastId;
    private Result(Status status, Map<Integer, Integer> bindings, int lastId) {
      this.status = status;
      this.bindings = Collections.unmodifiableMap(new HashMap<>(bindings));
      this.lastId = lastId;
    }
  }

  public static Optional<Integer> nextId(int highWater) {
    return highWater < 0 || highWater == Integer.MAX_VALUE ? Optional.empty() : Optional.of(highWater + 1);
  }

  public static Result plan(Backup backup, Snapshot snapshot, Selection selection) {
    return assess(backup, snapshot, selection, false);
  }

  /** Shared mapping policy; association mode does not certify key or database validity. */
  static Result assessAssociation(Backup backup, Snapshot snapshot, Selection selection) {
    return assess(backup, snapshot, selection, true);
  }

  private static Result assess(Backup backup, Snapshot snapshot, Selection selection, boolean association) {
    Objects.requireNonNull(backup);
    Objects.requireNonNull(snapshot);
    int high = backup.lastId;
    Map<Integer, Integer> unchanged = backup.bindings;
    if (!backup.filesComplete || !backup.databaseComplete || !backup.preferencesComplete || high < 0)
      return new Result(Status.INVALID, unchanged, high);
    for (Map.Entry<Integer, Integer> entry : backup.bindings.entrySet()) {
      if (entry.getKey() == null || entry.getValue() == null || entry.getKey() < 0 || entry.getValue() < 0)
        return new Result(Status.INVALID, unchanged, high);
      high = Math.max(high, entry.getValue());
      if (backup.source == Source.SILENCE) high = Math.max(high, entry.getKey());
    }
    for (Integer id : backup.namespaces.keySet()) if (id != null && id >= 0) high = Math.max(high, id);
    for (Integer id : backup.iccs.keySet()) if (id != null && id >= 0) high = Math.max(high, id);
    if (backup.mappingsEvidence == Evidence.INVALID || backup.conflictEvidence == Evidence.INVALID ||
        backup.inventoryEvidence == Evidence.INVALID || backup.iccEvidence == Evidence.INVALID ||
        snapshot.telephonyEvidence == Evidence.INVALID || snapshot.iccEvidence == Evidence.INVALID)
      return new Result(Status.INVALID, unchanged, high);
    if (backup.mappingsEvidence == Evidence.UNKNOWN || backup.conflictEvidence != Evidence.KNOWN ||
        backup.inventoryEvidence != Evidence.KNOWN || backup.iccEvidence == Evidence.UNKNOWN ||
        snapshot.telephonyEvidence != Evidence.KNOWN || snapshot.iccEvidence == Evidence.UNKNOWN)
      return new Result(Status.AMBIGUOUS, unchanged, high);
    if ((backup.iccEvidence == Evidence.KNOWN && (backup.iccs.isEmpty() || backup.iccs.values().stream().anyMatch(value -> value == null || value.isEmpty()))) ||
        (snapshot.iccEvidence == Evidence.KNOWN && (snapshot.active.isEmpty() || snapshot.active.values().stream().anyMatch(value -> value == null || value.isEmpty()))) ||
        (backup.mappingsEvidence == Evidence.ABSENT && !backup.bindings.isEmpty()) ||
        (backup.iccEvidence == Evidence.ABSENT && !backup.iccs.isEmpty()) ||
        (snapshot.iccEvidence == Evidence.ABSENT && snapshot.active.values().stream().anyMatch(value -> value != null && !value.isEmpty())))
      return new Result(Status.INVALID, unchanged, high);
    if (backup.conflicts) return new Result(Status.AMBIGUOUS, unchanged, high);
    Set<Integer> owners = new HashSet<>();
    for (Map.Entry<Integer, Integer> entry : backup.bindings.entrySet()) {
      if (entry.getKey() == null || entry.getValue() == null || entry.getKey() < 0 || entry.getValue() < 0)
        return new Result(Status.INVALID, unchanged, high);
      high = Math.max(high, entry.getValue());
      if (!owners.add(entry.getValue())) return new Result(Status.AMBIGUOUS, unchanged, high);
    }
    Set<String> historicalIccs = new HashSet<>();
    for (Map.Entry<Integer, String> entry : backup.iccs.entrySet()) {
      if (entry.getKey() == null || entry.getKey() < 0) return new Result(Status.INVALID, unchanged, high);
      high = Math.max(high, entry.getKey());
      if (entry.getValue() != null && !entry.getValue().isEmpty() && !historicalIccs.add(entry.getValue()))
        return new Result(Status.AMBIGUOUS, unchanged, high);
    }
    Set<String> activeIccs = new HashSet<>();
    for (Map.Entry<Integer, String> entry : snapshot.active.entrySet()) {
      if (entry.getKey() == null || entry.getKey() < 0) return new Result(Status.INVALID, unchanged, high);
      if (entry.getValue() != null && !entry.getValue().isEmpty() && !activeIccs.add(entry.getValue()))
        return new Result(Status.AMBIGUOUS, unchanged, high);
    }
    for (Map.Entry<Integer, Namespace> entry : backup.namespaces.entrySet()) {
      Integer id = entry.getKey(); Namespace n = entry.getValue();
      if (id == null || id < 0 || n == null) return new Result(Status.INVALID, unchanged, high);
      high = Math.max(high, id);
      if (association) {
        if (n.identityValidity == Evidence.INVALID || n.sessionValidity == Evidence.INVALID ||
            (n.identityValidity == Evidence.ABSENT && (n.publicKey == Presence.PRESENT || n.privateKey == Presence.PRESENT)) ||
            (n.sessionValidity == Evidence.ABSENT && n.sessions == Presence.PRESENT) ||
            (n.identityValidity == Evidence.KNOWN && (n.publicKey != Presence.PRESENT || n.privateKey != Presence.PRESENT)) ||
            (n.sessionValidity == Evidence.KNOWN && n.sessions != Presence.PRESENT))
          return new Result(Status.INVALID, unchanged, high);
        if (n.publicKey != Presence.PRESENT || n.privateKey != Presence.PRESENT || n.sessions != Presence.PRESENT)
          return new Result(Status.AMBIGUOUS, unchanged, high);
      } else if (n.publicKey == Presence.UNKNOWN || n.privateKey == Presence.UNKNOWN || n.sessions == Presence.UNKNOWN || n.publicKey == Presence.INVALID || n.privateKey == Presence.INVALID || n.sessions == Presence.INVALID || n.publicKey != n.privateKey ||
          (n.publicKey == Presence.PRESENT ? n.identityValidity != Evidence.KNOWN : n.identityValidity != Evidence.ABSENT) ||
          (n.sessions == Presence.PRESENT ? n.sessionValidity != Evidence.KNOWN : n.sessionValidity != Evidence.ABSENT))
        return new Result(Status.INVALID, unchanged, high);
    }
    // Raw Silence claims have unverified orientation; never publish them as native bindings.
    if (hasAmbiguousSilenceMappings(backup)) return new Result(Status.AMBIGUOUS, unchanged, high);
    if (selection != null && (selection.backup != backup || !selection.active.equals(snapshot.active) || selection.telephonyEvidence != snapshot.telephonyEvidence || selection.iccEvidence != snapshot.iccEvidence))
      return new Result(Status.AMBIGUOUS, unchanged, high);
    if (selection != null && (snapshot.iccEvidence == Evidence.UNKNOWN || snapshot.iccEvidence == Evidence.INVALID || backup.iccEvidence == Evidence.UNKNOWN))
      return new Result(Status.AMBIGUOUS, unchanged, high);
    if (snapshot.active.isEmpty()) return new Result(Status.AMBIGUOUS, unchanged, high);
    if (backup.namespaces.isEmpty()) return new Result(association ? Status.AMBIGUOUS : Status.NO_RECOVERY_REQUIRED, unchanged, high);
    if (snapshot.active.size() != 1 || backup.namespaces.size() != 1)
      return new Result(Status.AMBIGUOUS, unchanged, high);
    int device = snapshot.active.keySet().iterator().next();
    int historical = backup.namespaces.keySet().iterator().next();
    Namespace n = backup.namespaces.get(historical);
    if (n.publicKey != Presence.PRESENT || n.sessions != Presence.PRESENT)
      return new Result(Status.INVALID, unchanged, high);
    Integer current = backup.bindings.get(device);
    if (current != null && current != historical) return new Result(Status.AMBIGUOUS, unchanged, high);
    for (Map.Entry<Integer, Integer> entry : backup.bindings.entrySet())
      if (entry.getKey() != device && entry.getValue() == historical) return new Result(Status.AMBIGUOUS, unchanged, high);
    String currentIcc = snapshot.active.get(device), savedIcc = backup.iccs.get(historical);
    // A known ICC assigned to another historical ID is contradictory evidence,
    // even if that ID has no enumerated crypto namespace or is inactive.
    if (currentIcc != null && !currentIcc.isEmpty()) {
      if (iccClaimedByAnotherNamespace(backup, currentIcc, historical))
        return new Result(Status.AMBIGUOUS, unchanged, high);
    }
    if (currentIcc != null && !currentIcc.isEmpty() && savedIcc != null && !savedIcc.isEmpty() && !currentIcc.equals(savedIcc))
      return new Result(Status.AMBIGUOUS, unchanged, high);
    boolean iccMatch = currentIcc != null && !currentIcc.isEmpty() && currentIcc.equals(savedIcc);
    boolean confirmed = selection != null && selection.deviceId == device && selection.historicalId == historical;
    if (selection != null && !confirmed) return new Result(Status.AMBIGUOUS, unchanged, high);
    if (backup.source == Source.NATIVE && current != null && iccMatch)
      return new Result(Status.NO_RECOVERY_REQUIRED, unchanged, high);
    if (!iccMatch && !confirmed) return new Result(Status.NEEDS_CONFIRMATION, unchanged, high);
    Map<Integer, Integer> result = new HashMap<>(unchanged);
    result.put(device, historical);
    return new Result(Status.READY, result, high);
  }
  static boolean hasAmbiguousSilenceMappings(Backup backup) {
    if (backup.source != Source.SILENCE) return false;
    for (Map.Entry<Integer, Integer> entry : backup.bindings.entrySet())
      if (!entry.getKey().equals(entry.getValue())) return true;
    return false;
  }
  static boolean iccClaimedByAnotherNamespace(Backup backup, String icc, int historical) {
    for (Map.Entry<Integer, String> entry : backup.iccs.entrySet())
      if (icc.equals(entry.getValue()) && entry.getKey() != historical) return true;
    return false;
  }
}
