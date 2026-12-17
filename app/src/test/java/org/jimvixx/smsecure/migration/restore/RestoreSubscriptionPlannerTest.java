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

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static org.jimvixx.smsecure.migration.restore.RestoreSubscriptionPlanner.*;

public class RestoreSubscriptionPlannerTest {
  private static Backup backup(Source source, Map<Integer,Integer> bindings, Map<Integer,String> iccs,
                               Map<Integer,Namespace> namespaces, int last) {
    return new Backup(source, true, true, true, bindings, iccs, namespaces, last, Evidence.KNOWN, Evidence.KNOWN, Evidence.KNOWN, iccs.isEmpty() ? Evidence.ABSENT : Evidence.KNOWN, false);
  }
  private static Namespace complete() { return new Namespace(Presence.PRESENT, Presence.PRESENT, Presence.PRESENT, Evidence.KNOWN, Evidence.KNOWN); }
  private static Snapshot sim(int id, String icc) { return new Snapshot(Collections.singletonMap(id, icc), Evidence.KNOWN, icc == null ? Evidence.ABSENT : Evidence.KNOWN); }
  private static Backup silence(String icc) { return backup(Source.SILENCE, Collections.emptyMap(), icc == null ? Collections.emptyMap() : Collections.singletonMap(1,icc), Collections.singletonMap(1,complete()), 1); }
  private static Result plan(Backup b, Snapshot s) { return RestoreSubscriptionPlanner.plan(b,s,null); }

  @Test public void uniqueIccRetainsHistoricalId() {
    Result r=plan(silence("ic1"),sim(7,"ic1"));
    assertEquals(Status.READY,r.status); assertEquals(Integer.valueOf(1),r.bindings.get(7));
  }
  @Test public void numberOnlyRequiresConfirmationWithoutAllocation() {
    Result r=plan(silence(null),sim(1,null));
    assertEquals(Status.NEEDS_CONFIRMATION,r.status); assertTrue(r.bindings.isEmpty()); assertEquals(1,r.lastId);
  }
  @Test public void confirmationIsSnapshotBoundAndPreservesId() {
    Backup b=silence(null); Snapshot s=sim(1,null);
    Result r=RestoreSubscriptionPlanner.plan(b,s,new Selection(b,s,1,1));
    assertEquals(Status.READY,r.status); assertEquals(Integer.valueOf(1),r.bindings.get(1)); assertEquals(1,r.lastId);
  }
  @Test public void cancelHasNoEffects() {
    Backup b=silence(null); Snapshot s=sim(1,null);
    Result first=plan(b,s), again=plan(b,s);
    assertEquals(first.status,again.status); assertEquals(first.bindings,again.bindings); assertTrue(b.bindings.isEmpty());
  }
  @Test public void changedSnapshotInvalidatesConsent() {
    Backup b=silence(null); Snapshot s=sim(1,"x");
    assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(b,sim(2,"y"),new Selection(b,s,1,1)).status);
  }
  @Test public void duplicateIccAndConflictsAreAmbiguous() {
    Map<Integer,String> iccs=new HashMap<>(); iccs.put(1,"x"); iccs.put(2,"x");
    assertEquals(Status.AMBIGUOUS,plan(backup(Source.SILENCE,Collections.emptyMap(),iccs,Collections.singletonMap(1,complete()),2),sim(1,"x")).status);
    Map<Integer,Integer> bindings=new HashMap<>(); bindings.put(1,1); bindings.put(2,1);
    assertEquals(Status.AMBIGUOUS,plan(backup(Source.NATIVE,bindings,Collections.emptyMap(),Collections.singletonMap(1,complete()),1),sim(1,null)).status);
  }
  @Test public void silenceMappingsAreNeverBlindlyInvertedOrTrusted() {
    for (Map<Integer,Integer> m : Arrays.asList(Collections.singletonMap(7,1),Collections.singletonMap(1,7),new HashMap<Integer,Integer>() {{put(1,7); put(7,1);}})) {
      Result r=plan(backup(Source.SILENCE,m,Collections.emptyMap(),Collections.singletonMap(1,complete()),7),sim(7,null));
      assertNotEquals(Status.READY,r.status);
    }
  }
  @Test public void multipleNamespacesNeedExplicitDisambiguation() {
    Map<Integer,Namespace> n=new HashMap<>(); n.put(1,complete()); n.put(2,complete());
    assertEquals(Status.AMBIGUOUS,plan(backup(Source.SILENCE,Collections.emptyMap(),Collections.emptyMap(),n,2),sim(1,null)).status);
  }
  @Test public void partialOrUnknownCryptoInvalid() {
    for (Namespace n : Arrays.asList(new Namespace(Presence.PRESENT,Presence.ABSENT,Presence.PRESENT),new Namespace(Presence.UNKNOWN,Presence.PRESENT,Presence.PRESENT),new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.UNKNOWN)))
      assertEquals(Status.INVALID,plan(backup(Source.SILENCE,Collections.emptyMap(),Collections.emptyMap(),Collections.singletonMap(1,n),1),sim(1,null)).status);
  }
  @Test public void nativeForwardMappingMaintainsCompatibility() {
    Result r=plan(backup(Source.NATIVE,Collections.singletonMap(7,1),Collections.singletonMap(1,"x"),Collections.singletonMap(1,complete()),1),sim(7,"x"));
    assertEquals(Status.NO_RECOVERY_REQUIRED,r.status); assertEquals(Integer.valueOf(1),r.bindings.get(7));
  }
  @Test public void incompleteRootsInvalid() {
    Backup b=new Backup(Source.NATIVE,true,false,true,Collections.emptyMap(),Collections.emptyMap(),Collections.emptyMap(),0);
    assertEquals(Status.INVALID,plan(b,sim(1,null)).status);
  }
  @Test public void highWaterNeverDecreasesAndOverflowDoesNotAllocate() {
    Backup b=backup(Source.SILENCE,Collections.emptyMap(),Collections.emptyMap(),Collections.singletonMap(9,complete()),Integer.MAX_VALUE);
    Result r=plan(b,sim(1,null)); assertEquals(Status.NEEDS_CONFIRMATION,r.status); assertEquals(Integer.MAX_VALUE,r.lastId);
    assertEquals(Status.READY,RestoreSubscriptionPlanner.plan(b,sim(1,null),new Selection(b,sim(1,null),1,9)).status);
    assertFalse(RestoreSubscriptionPlanner.nextId(Integer.MAX_VALUE).isPresent());
    assertEquals(Integer.valueOf(10),RestoreSubscriptionPlanner.nextId(9).get());
  }
  @Test public void inputAndOutputMapsAreDefensiveAndImmutable() {
    Map<Integer,Integer> bindings = new HashMap<>();
    Map<Integer,Namespace> namespaces = new HashMap<>(); namespaces.put(1, complete());
    Backup b = backup(Source.SILENCE, bindings, Collections.emptyMap(), namespaces, 1);
    bindings.put(3, 5); namespaces.clear();
    assertTrue(b.bindings.isEmpty()); assertEquals(1, b.namespaces.size());
    Result r = RestoreSubscriptionPlanner.plan(b,sim(1,null),new Selection(b,sim(1,null),1,1));
    assertEquals(Collections.singletonMap(1,1),r.bindings);
    assertTrue(b.bindings.isEmpty());
    try { r.bindings.put(2, 3); fail("mutable result"); } catch (UnsupportedOperationException expected) { }
  }
  @Test public void evidenceUnknownAndInvalidNeverCertifies() {
    for (Evidence e : Arrays.asList(Evidence.UNKNOWN, Evidence.INVALID, Evidence.ABSENT)) {
      Backup b = new Backup(Source.NATIVE,true,true,true,Collections.singletonMap(7,1),Collections.singletonMap(1,"x"),Collections.singletonMap(1,complete()),1,Evidence.KNOWN,e,e,Evidence.KNOWN,false);
      assertNotEquals(Status.READY,plan(b,sim(7,"x")).status);
      assertNotEquals(Status.NO_RECOVERY_REQUIRED,plan(b,sim(7,"x")).status);
    }
    Backup b = silence("x");
    for (Evidence e : Arrays.asList(Evidence.UNKNOWN,Evidence.INVALID,Evidence.ABSENT)) {
      Snapshot snapshot = new Snapshot(Collections.singletonMap(7,"x"),e,Evidence.KNOWN);
      assertNotEquals(Status.READY,plan(b,snapshot).status);
    }
    Namespace unvalidated = new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.UNKNOWN,Evidence.UNKNOWN);
    assertEquals(Status.INVALID,plan(backup(Source.SILENCE,Collections.emptyMap(),Collections.emptyMap(),Collections.singletonMap(1,unvalidated),1),sim(1,null)).status);
  }
  @Test public void conflictingFlagsAndUnknownEmptyInventoryCannotCertify() {
    Backup b = new Backup(Source.NATIVE,true,true,true,Collections.emptyMap(),Collections.emptyMap(),Collections.emptyMap(),0,Evidence.KNOWN,Evidence.KNOWN,Evidence.UNKNOWN,Evidence.ABSENT,false);
    assertEquals(Status.AMBIGUOUS,plan(b,sim(1,null)).status);
    Backup conflict = new Backup(Source.NATIVE,true,true,true,Collections.singletonMap(1,1),Collections.singletonMap(1,"x"),Collections.singletonMap(1,complete()),1,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,true);
    assertEquals(Status.AMBIGUOUS,plan(conflict,sim(1,"x")).status);
  }
  @Test public void unknownIccCannotCarrySelection() {
    Backup b=silence(null); Snapshot known=sim(1,null);
    Snapshot unknown=new Snapshot(known.active,Evidence.KNOWN,Evidence.UNKNOWN);
    assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(b,unknown,new Selection(b,known,1,1)).status);
  }
  @Test public void silenceReversedClaimCannotBeOverriddenByIccOrConsent() {
    Backup b=backup(Source.SILENCE,Collections.singletonMap(1,7),Collections.singletonMap(1,"x"),Collections.singletonMap(1,complete()),1);
    Snapshot s=sim(7,"x");
    assertEquals(Status.AMBIGUOUS,plan(b,s).status);
    assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(b,s,new Selection(b,s,7,1)).status);
  }
  @Test public void silenceMappingKeysReserveHighWaterEvenWhenAmbiguous() {
    Backup b=backup(Source.SILENCE,Collections.singletonMap(99,1),Collections.emptyMap(),Collections.singletonMap(1,complete()),1);
    assertEquals(99,plan(b,sim(1,null)).lastId);
  }
  @Test public void nativeForwardWithoutIccIsNotOwnershipEvidence() {
    Backup b=backup(Source.NATIVE,Collections.singletonMap(7,1),Collections.emptyMap(),Collections.singletonMap(1,complete()),1);
    assertNotEquals(Status.NO_RECOVERY_REQUIRED,plan(b,sim(7,null)).status);
  }
  @Test public void rawSilenceClaimsWithIccRemainAmbiguous() {
    for (Map<Integer,Integer> claims : Arrays.asList(Collections.singletonMap(7,1), Collections.singletonMap(1,7), new HashMap<Integer,Integer>() {{ put(1,7); put(7,1); }}, Collections.singletonMap(9,1))) {
      Backup b=backup(Source.SILENCE,claims,Collections.singletonMap(1,"x"),Collections.singletonMap(1,complete()),1);
      Snapshot snapshot=sim(7,"x");
      assertEquals(Status.AMBIGUOUS,plan(b,snapshot).status);
      assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(b,snapshot,new Selection(b,snapshot,7,1)).status);
    }
    Backup self=backup(Source.SILENCE,Collections.singletonMap(1,1),Collections.singletonMap(1,"x"),Collections.singletonMap(1,complete()),1);
    assertEquals(Status.READY,plan(self,sim(1,"x")).status);
  }
  @Test public void unknownOrCorruptValidityNeverAccepted() {
    for (Evidence validity : Arrays.asList(Evidence.UNKNOWN,Evidence.INVALID,Evidence.ABSENT)) {
      Namespace badIdentity=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,validity,Evidence.KNOWN);
      Namespace badSession=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.KNOWN,validity);
      for (Namespace bad : Arrays.asList(badIdentity,badSession))
        assertEquals(Status.INVALID,plan(backup(Source.SILENCE,Collections.emptyMap(),Collections.singletonMap(1,"x"),Collections.singletonMap(1,bad),1),sim(1,"x")).status);
    }
  }
  @Test public void missingAndUnknownIccAreDifferentEvidence() {
    Backup b=silence(null);
    Snapshot absent = new Snapshot(Collections.singletonMap(1,null),Evidence.KNOWN,Evidence.ABSENT);
    Snapshot unknown = new Snapshot(Collections.singletonMap(1,null),Evidence.KNOWN,Evidence.UNKNOWN);
    assertEquals(Status.NEEDS_CONFIRMATION,plan(b,absent).status);
    assertEquals(Status.AMBIGUOUS,plan(b,unknown).status);
  }
  @Test public void absentIccAllowsInProcessAssertion() {
    Backup b=silence(null); Snapshot s=new Snapshot(Collections.singletonMap(1,null),Evidence.KNOWN,Evidence.ABSENT);
    assertEquals(Status.READY,RestoreSubscriptionPlanner.plan(b,s,new Selection(b,s,1,1)).status);
  }
  @Test public void unrelatedSilenceRawClaimIsStillAmbiguous() {
    Backup b=backup(Source.SILENCE,Collections.singletonMap(8,9),Collections.singletonMap(1,"x"),Collections.singletonMap(1,complete()),1);
    Snapshot s=sim(1,"x");
    assertEquals(Status.AMBIGUOUS,plan(b,s).status);
    assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(b,s,new Selection(b,s,1,1)).status);
  }
  @Test public void knownIccRequiresNonemptyValues() {
    Backup b=silence("x");
    assertEquals(Status.INVALID,plan(b,new Snapshot(Collections.singletonMap(1,null),Evidence.KNOWN,Evidence.KNOWN)).status);
    Backup bad=backup(Source.SILENCE,Collections.emptyMap(),Collections.singletonMap(1,""),Collections.singletonMap(1,complete()),1);
    assertEquals(Status.INVALID,plan(bad,sim(1,"x")).status);
  }
  @Test public void absentIdentityCannotBeClaimedValid() {
    Namespace bad=new Namespace(Presence.ABSENT,Presence.ABSENT,Presence.PRESENT,Evidence.KNOWN,Evidence.KNOWN);
    assertEquals(Status.INVALID,plan(backup(Source.SILENCE,Collections.emptyMap(),Collections.emptyMap(),Collections.singletonMap(1,bad),1),sim(1,null)).status);
  }
  @Test public void selfMappingAbsentIccNeedsAssertionAndConflictsBlock() {
    Backup b=backup(Source.SILENCE,Collections.singletonMap(1,1),Collections.emptyMap(),Collections.singletonMap(1,complete()),1);
    Snapshot s=sim(1,null);
    assertEquals(Status.NEEDS_CONFIRMATION,plan(b,s).status);
    assertEquals(Status.READY,RestoreSubscriptionPlanner.plan(b,s,new Selection(b,s,1,1)).status);
    Backup c=new Backup(Source.SILENCE,true,true,true,Collections.singletonMap(1,1),Collections.emptyMap(),Collections.singletonMap(1,complete()),1,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,Evidence.ABSENT,true);
    assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(c,s,new Selection(c,s,1,1)).status);
  }
  @Test public void selectionCannotBeReusedWithChangedEvidenceOrBackupObject() {
    Backup b=silence("x"); Snapshot s=sim(1,"x"); Selection choice=new Selection(b,s,1,1);
    assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(silence("x"),s,choice).status);
    assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(b,sim(1,"y"),choice).status);
    assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(b,new Snapshot(Collections.singletonMap(1,null),Evidence.KNOWN,Evidence.ABSENT),choice).status);
  }
  @Test public void inactiveNativeOwnerAndDuplicateActiveIccAreAmbiguous() {
    Backup b=backup(Source.NATIVE,Collections.singletonMap(9,1),Collections.singletonMap(1,"x"),Collections.singletonMap(1,complete()),1);
    assertEquals(Status.AMBIGUOUS,plan(b,sim(1,"x")).status);
    Map<Integer,String> active=new HashMap<>(); active.put(1,"x"); active.put(2,"x");
    assertEquals(Status.AMBIGUOUS,plan(silence("x"),new Snapshot(active,Evidence.KNOWN,Evidence.KNOWN)).status);
  }
  @Test public void rawSilenceHighWaterAndUnknownInventoryAreNotAllocationAuthorization() {
    Backup b=backup(Source.SILENCE,Collections.singletonMap(99,101),Collections.emptyMap(),Collections.singletonMap(1,complete()),1);
    Result r=plan(b,sim(1,null)); assertEquals(Status.AMBIGUOUS,r.status); assertEquals(101,r.lastId);
    Backup unknown=new Backup(Source.SILENCE,true,true,true,Collections.emptyMap(),Collections.emptyMap(),Collections.emptyMap(),3,Evidence.KNOWN,Evidence.KNOWN,Evidence.UNKNOWN,Evidence.ABSENT,false);
    assertEquals(Status.AMBIGUOUS,plan(unknown,sim(1,null)).status);
  }
  @Test public void identityAndSessionPresenceValidityMatrix() {
    for (Presence presence : Arrays.asList(Presence.PRESENT,Presence.ABSENT,Presence.UNKNOWN,Presence.INVALID)) {
      for (Evidence validity : Evidence.values()) {
        Namespace identity=new Namespace(presence,presence,Presence.PRESENT,validity,Evidence.KNOWN);
        Namespace session=new Namespace(Presence.PRESENT,Presence.PRESENT,presence,Evidence.KNOWN,validity);
        for (Namespace n : Arrays.asList(identity,session)) {
          Result result=plan(backup(Source.SILENCE,Collections.emptyMap(),Collections.singletonMap(1,"x"),Collections.singletonMap(1,n),1),sim(1,"x"));
          if (presence == Presence.PRESENT && validity == Evidence.KNOWN) assertEquals(Status.READY,result.status);
          else assertNotEquals(Status.READY,result.status);
        }
      }
    }
  }
  @Test public void activeIccClaimingAnotherHistoricalIdBlocksSelectionForBothSources() {
    for (Source source : Source.values()) {
      for (Map<Integer,Integer> bindings : Arrays.asList(Collections.<Integer,Integer>emptyMap(),Collections.singletonMap(8,9))) {
        Backup b=backup(source,bindings,Collections.singletonMap(9,"x"),Collections.singletonMap(1,complete()),1);
        Snapshot s=sim(1,"x");
        assertEquals(Status.AMBIGUOUS,plan(b,s).status);
        assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(b,s,new Selection(b,s,1,1)).status);
        assertEquals(Collections.singletonMap(9,"x"),b.iccs);
        assertEquals(bindings,b.bindings);
      }
    }
  }
}
