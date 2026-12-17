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
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import static org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner.*;

/** Pure association recommendation; never certifies crypto or database validity. */
public final class RestoreAssociationPlanner {
  private RestoreAssociationPlanner() {}
  public enum Decision { PRESERVE, NEEDS_CONFIRMATION, AMBIGUOUS, INVALID }
  /** Roots and inventory are caller-supplied completeness assertions, not proof. */
  public static final class Input {
    final Backup backup; final Evidence roots, inventory;
    public Input(Backup backup, Evidence roots, Evidence inventory) { this.backup=Objects.requireNonNull(backup); this.roots=Objects.requireNonNull(roots); this.inventory=Objects.requireNonNull(inventory); }
  }
  public static final class Choice {
    final Input input; final Snapshot snapshot; final int device, historical;
    public Choice(Input input, Snapshot snapshot, int device, int historical) { this.input=Objects.requireNonNull(input); this.snapshot=Objects.requireNonNull(snapshot); this.device=device; this.historical=historical; }
  }
  public static final class Result {
    public final Decision decision; public final Map<Integer,Integer> bindings;
    /** For non-preserve decisions this is only an observed lower bound. */
    public final int highWater;
    public final Evidence cryptoValidity=Evidence.UNKNOWN, databaseValidity=Evidence.UNKNOWN;
    Result(Decision decision, Map<Integer,Integer> bindings, int highWater) { this.decision=decision; this.bindings=Collections.unmodifiableMap(new java.util.HashMap<>(bindings)); this.highWater=highWater; }
  }
  public static Optional<Integer> nextId(int highWater) { return RestoreSubscriptionPlanner.nextId(highWater); }
  /** Inputs and choice are caller assertions; neither proves SIM identity or durable consent. */
  public static Result plan(Input input, Snapshot snapshot, Choice choice) {
    Objects.requireNonNull(input); Objects.requireNonNull(snapshot);
    Backup backup = input.backup;
    if (input.roots == Evidence.INVALID || input.inventory == Evidence.INVALID || backup.inventoryEvidence == Evidence.INVALID)
      return new Result(Decision.INVALID, backup.bindings, backup.lastId);
    if (input.roots != Evidence.KNOWN || input.inventory != Evidence.KNOWN || backup.inventoryEvidence != Evidence.KNOWN ||
        !backup.filesComplete || !backup.databaseComplete || !backup.preferencesComplete)
      return new Result(Decision.AMBIGUOUS, backup.bindings, backup.lastId);
    if (choice != null && choice.input != input) return new Result(Decision.AMBIGUOUS, backup.bindings, backup.lastId);
    Selection selection = choice == null ? null : new Selection(backup, choice.snapshot, choice.device, choice.historical);
    RestoreSubscriptionPlanner.Result assessed = RestoreSubscriptionPlanner.assessAssociation(backup, snapshot, selection);
    Decision decision;
    switch (assessed.status) {
      case READY: case NO_RECOVERY_REQUIRED: decision = Decision.PRESERVE; break;
      case NEEDS_CONFIRMATION: decision = Decision.NEEDS_CONFIRMATION; break;
      case INVALID: decision = Decision.INVALID; break;
      default: decision = Decision.AMBIGUOUS;
    }
    return new Result(decision, assessed.bindings, assessed.lastId);
  }
}
