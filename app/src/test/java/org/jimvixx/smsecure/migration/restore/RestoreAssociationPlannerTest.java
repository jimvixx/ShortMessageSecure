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
import static org.jimvixx.smsecure.migration.restore.RestoreAssociationPlanner.*;

public class RestoreAssociationPlannerTest {
  private static Backup backup(Source source, Map<Integer,Integer> bindings, Map<Integer,String> iccs, int last) {
    Namespace n=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.UNKNOWN,Evidence.UNKNOWN);
    return new Backup(source,true,true,true,bindings,iccs,Collections.singletonMap(1,n),last,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,iccs.isEmpty()?Evidence.ABSENT:Evidence.KNOWN,false);
  }
  private static Snapshot active(int device,String icc) { return new Snapshot(Collections.singletonMap(device,icc),Evidence.KNOWN,icc==null?Evidence.ABSENT:Evidence.KNOWN); }
  private static Input input(Backup b) { return new Input(b,Evidence.KNOWN,Evidence.KNOWN); }
  @Test public void uniqueIccPreservesBothSourcesWithoutClaimingCrypto() {
    for (Source source : Source.values()) {
      Input in=input(backup(source,Collections.emptyMap(),Collections.singletonMap(1,"x"),1));
      RestoreAssociationPlanner.Result r=RestoreAssociationPlanner.plan(in,active(7,"x"),null);
      assertEquals(Decision.PRESERVE,r.decision); assertEquals(Integer.valueOf(1),r.bindings.get(7));
      assertEquals(Evidence.UNKNOWN,r.cryptoValidity); assertEquals(Evidence.UNKNOWN,r.databaseValidity);
    }
  }
  @Test public void numberOnlyNeedsAssertionNoAllocationAndCancelIsPure() {
    Backup b=backup(Source.SILENCE,Collections.emptyMap(),Collections.emptyMap(),1); Input in=input(b); Snapshot s=active(1,null);
    RestoreAssociationPlanner.Result no=RestoreAssociationPlanner.plan(in,s,null); assertEquals(Decision.NEEDS_CONFIRMATION,no.decision); assertEquals(1,no.highWater); assertTrue(no.bindings.isEmpty());
    RestoreAssociationPlanner.Result yes=RestoreAssociationPlanner.plan(in,s,new Choice(in,s,1,1)); assertEquals(Decision.PRESERVE,yes.decision); assertEquals(Integer.valueOf(1),yes.bindings.get(1)); assertTrue(b.bindings.isEmpty());
  }
  @Test public void rejectsChangedInputsAndAbsentOrPartialInventory() {
    Backup b=backup(Source.SILENCE,Collections.emptyMap(),Collections.emptyMap(),1); Input in=input(b); Snapshot s=active(1,null);
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(in,active(2,null),new Choice(in,s,1,1)).decision);
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(new Input(b,Evidence.UNKNOWN,Evidence.KNOWN),s,null).decision);
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(new Input(b,Evidence.KNOWN,Evidence.UNKNOWN),s,null).decision);
  }
  @Test public void reversedReciprocalAndInactiveClaimsAreNeverOverridden() {
    Map<Integer,Integer> reciprocal=new HashMap<>(); reciprocal.put(1,7); reciprocal.put(7,1);
    for (Map<Integer,Integer> claims : Arrays.asList(Collections.singletonMap(1,7),Collections.singletonMap(7,1),reciprocal,Collections.singletonMap(9,1))) {
      Input in=input(backup(Source.SILENCE,claims,Collections.singletonMap(1,"x"),1)); Snapshot s=active(7,"x");
      assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(in,s,null).decision);
      assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(in,s,new Choice(in,s,7,1)).decision);
    }
  }
  @Test public void conflictingIccAndAllocatorOverflowFailClosed() {
    Input in=input(backup(Source.NATIVE,Collections.emptyMap(),Collections.singletonMap(9,"x"),Integer.MAX_VALUE));
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(in,active(1,"x"),null).decision);
    assertFalse(RestoreAssociationPlanner.nextId(Integer.MAX_VALUE).isPresent());
    assertEquals(Integer.valueOf(2),RestoreAssociationPlanner.nextId(1).get());
  }
  @Test public void metadataSnapshotFeedsAssociationWithoutTrustingCrypto() {
    for (StagedByteSnapshot.Layout layout : Arrays.asList(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,StagedByteSnapshot.Layout.SILENCE_NORMALIZED)) {
      Map<String,byte[]> files=new HashMap<>();
      files.put("shared_prefs/org.jimvixx.smsecure_preferences.xml","<map><string name='icc_id_for_app_subscription_id_1'>x</string></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
      files.put("shared_prefs/SecureSMS-Preferences.xml","<map><string name='pref_identity_public_curve25519_1'>a</string><string name='pref_identity_private_curve25519_1'>b</string></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
      files.put("files/sessions-v2/1.1",new byte[]{7});
      StagedByteSnapshot.Parsed parsed=StagedByteSnapshot.create(layout,files).parse();
      assertEquals(StagedByteSnapshot.ParseStatus.OK,parsed.status);
      // Synthetic caller assertions are not evidence of a real staged archive's completeness.
      RestoreAssociationPlanner.Result r=RestoreAssociationPlanner.plan(input(parsed.backup),active(7,"x"),null);
      assertNotEquals(Decision.PRESERVE,r.decision); assertEquals(Evidence.UNKNOWN,r.cryptoValidity); assertEquals(Evidence.UNKNOWN,r.databaseValidity);
      assertArrayEquals(new byte[]{7},files.get("files/sessions-v2/1.1"));
    }
  }
  @Test public void duplicateIccAndPartialNamespaceEvidenceBlock() {
    Map<Integer,String> iccs=new HashMap<>(); iccs.put(1,"x"); iccs.put(9,"x");
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(input(backup(Source.NATIVE,Collections.emptyMap(),iccs,9)),active(1,"x"),null).decision);
    Namespace n=new Namespace(Presence.UNKNOWN,Presence.PRESENT,Presence.PRESENT,Evidence.UNKNOWN,Evidence.UNKNOWN);
    Backup b=new Backup(Source.NATIVE,false,false,false,Collections.emptyMap(),Collections.emptyMap(),Collections.singletonMap(1,n),1,Evidence.KNOWN,Evidence.KNOWN,Evidence.UNKNOWN,Evidence.ABSENT,false);
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(input(b),active(1,null),null).decision);
  }
  @Test public void inputAndOutputRemainImmutableAndChangedInputInvalidatesChoice() {
    Map<Integer,Integer> bindings=new HashMap<>(); Backup b=backup(Source.NATIVE,bindings,Collections.emptyMap(),1); Input in=input(b); Snapshot s=active(1,null);
    Choice selection=new Choice(in,s,1,1); bindings.put(3,4);
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(input(b),s,selection).decision);
    RestoreAssociationPlanner.Result r=RestoreAssociationPlanner.plan(in,s,selection);
    assertTrue(b.bindings.isEmpty()); try { r.bindings.put(2,2); fail(); } catch (UnsupportedOperationException expected) { }
  }
  @Test public void nativeForwardEvidenceNeedsIccOrConfirmation() {
    Input in=input(backup(Source.NATIVE,Collections.singletonMap(7,1),Collections.singletonMap(1,"x"),1));
    assertEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,active(7,"x"),null).decision);
    assertEquals(Decision.NEEDS_CONFIRMATION,RestoreAssociationPlanner.plan(in,active(7,null),null).decision);
  }
  @Test public void partialOrSessionOnlyNeverPreservedEvenWithChoiceOrIcc() {
    for (Namespace n : Arrays.asList(new Namespace(Presence.PRESENT,Presence.ABSENT,Presence.PRESENT,Evidence.UNKNOWN,Evidence.UNKNOWN), new Namespace(Presence.ABSENT,Presence.ABSENT,Presence.PRESENT,Evidence.ABSENT,Evidence.UNKNOWN), new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.ABSENT,Evidence.UNKNOWN,Evidence.ABSENT))) {
      Backup b=new Backup(Source.NATIVE,true,true,true,Collections.emptyMap(),Collections.singletonMap(1,"x"),Collections.singletonMap(1,n),1,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,false);
      Input in=input(b); Snapshot s=active(1,"x");
      assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,s,null).decision);
      assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,s,new Choice(in,s,1,1)).decision);
    }
  }
  @Test public void unknownOrInvalidInventoryCannotBeUpgradedByInput() {
    for (Evidence evidence : Arrays.asList(Evidence.UNKNOWN,Evidence.INVALID)) {
      Namespace n=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.UNKNOWN,Evidence.UNKNOWN);
      Backup b=new Backup(Source.NATIVE,false,false,false,Collections.emptyMap(),Collections.singletonMap(1,"x"),Collections.singletonMap(1,n),1,Evidence.KNOWN,Evidence.KNOWN,evidence,Evidence.KNOWN,false);
      Input in=input(b); Snapshot s=active(1,"x");
      assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,s,null).decision);
      assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,s,new Choice(in,s,1,1)).decision);
    }
  }
  @Test public void invalidCryptoEvidenceBlocksAssociation() {
    Namespace n=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.INVALID,Evidence.UNKNOWN);
    Backup b=new Backup(Source.NATIVE,true,true,true,Collections.emptyMap(),Collections.singletonMap(1,"x"),Collections.singletonMap(1,n),1,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,false);
    assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(input(b),active(1,"x"),null).decision);
  }
  @Test public void inactiveNativeOwnerAndForeignIccCannotBeOverridden() {
    for (Backup b : Arrays.asList(backup(Source.NATIVE,Collections.singletonMap(9,1),Collections.singletonMap(1,"x"),1),backup(Source.NATIVE,Collections.emptyMap(),Collections.singletonMap(9,"x"),9))) {
      Input in=input(b); Snapshot s=active(1,"x");
      assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,s,new Choice(in,s,1,1)).decision);
    }
  }
  @Test public void duplicateActiveIccAndChangedEvidenceBlock() {
    Map<Integer,String> sims=new HashMap<>(); sims.put(1,"x"); sims.put(2,"x");
    Input in=input(backup(Source.NATIVE,Collections.emptyMap(),Collections.singletonMap(1,"x"),1));
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(in,new Snapshot(sims,Evidence.KNOWN,Evidence.KNOWN),null).decision);
    Snapshot before=active(1,"x"), changed=new Snapshot(Collections.singletonMap(1,"x"),Evidence.KNOWN,Evidence.UNKNOWN);
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(in,changed,new Choice(in,before,1,1)).decision);
  }
  @Test public void bothPlannerModesBlockRawSilenceAndForeignOwnership() {
    Namespace validated=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.KNOWN,Evidence.KNOWN);
    for (Map<Integer,Integer> claims : Arrays.asList(Collections.singletonMap(1,7),Collections.singletonMap(9,1))) {
      Backup b=new Backup(Source.SILENCE,true,true,true,claims,Collections.singletonMap(1,"x"),Collections.singletonMap(1,validated),1,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,false);
      Snapshot s=active(7,"x");
      assertEquals(Status.AMBIGUOUS,RestoreSubscriptionPlanner.plan(b,s,null).status);
      assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(input(b),s,null).decision);
    }
  }
  @Test public void incompleteRootsAndContradictoryValidityCannotPreserve() {
    Namespace n=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.ABSENT,Evidence.KNOWN);
    Backup contradictory=new Backup(Source.NATIVE,true,true,true,Collections.emptyMap(),Collections.singletonMap(1,"x"),Collections.singletonMap(1,n),1,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,false);
    assertEquals(Decision.INVALID,RestoreAssociationPlanner.plan(input(contradictory),active(1,"x"),null).decision);
    Backup b=backup(Source.NATIVE,Collections.emptyMap(),Collections.singletonMap(1,"x"),1);
    assertEquals(Decision.AMBIGUOUS,RestoreAssociationPlanner.plan(new Input(b,Evidence.ABSENT,Evidence.KNOWN),active(1,"x"),null).decision);
  }
  @Test public void eachUnknownCompletenessDomainBlocksBeforeAndAfterChoice() {
    Namespace n=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.UNKNOWN,Evidence.UNKNOWN);
    for (Evidence inventory : Arrays.asList(Evidence.UNKNOWN,Evidence.INVALID)) {
      Backup b=new Backup(Source.NATIVE,true,true,true,Collections.emptyMap(),Collections.singletonMap(1,"x"),Collections.singletonMap(1,n),1,Evidence.KNOWN,Evidence.KNOWN,inventory,Evidence.KNOWN,false);
      Input in=input(b); Snapshot s=active(1,"x");
      assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,s,null).decision);
      assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,s,new Choice(in,s,1,1)).decision);
    }
    for (int missing=0;missing<3;missing++) {
      Backup b=new Backup(Source.NATIVE,missing!=0,missing!=1,missing!=2,Collections.emptyMap(),Collections.singletonMap(1,"x"),Collections.singletonMap(1,n),1,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,false);
      Input in=input(b); Snapshot s=active(1,"x");
      assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,s,null).decision);
      assertNotEquals(Decision.PRESERVE,RestoreAssociationPlanner.plan(in,s,new Choice(in,s,1,1)).decision);
    }
  }
  @Test public void fullAndAssociationModesAgreeOnMappingEvidence() {
    Namespace valid=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.KNOWN,Evidence.KNOWN);
    for (Source source : Source.values()) for (String saved : Arrays.asList("x","y")) for (String current : Arrays.asList("x","y")) {
      Backup b=new Backup(source,true,true,true,Collections.emptyMap(),Collections.singletonMap(1,saved),Collections.singletonMap(1,valid),1,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,false);
      Snapshot snapshot=active(7,current);
      Status full=RestoreSubscriptionPlanner.plan(b,snapshot,null).status;
      Decision scoped=RestoreAssociationPlanner.plan(input(b),snapshot,null).decision;
      assertEquals(full==Status.READY ? Decision.PRESERVE : full==Status.NEEDS_CONFIRMATION ? Decision.NEEDS_CONFIRMATION : full==Status.INVALID ? Decision.INVALID : Decision.AMBIGUOUS,scoped);
    }
  }
  @Test public void differentialMappingsAndSelectionsUseSharedPolicy() {
    Namespace valid=new Namespace(Presence.PRESENT,Presence.PRESENT,Presence.PRESENT,Evidence.KNOWN,Evidence.KNOWN);
    Map<Integer,Integer> reciprocal=new HashMap<>(); reciprocal.put(1,7); reciprocal.put(7,1);
    for (Source source : Source.values()) for (Map<Integer,Integer> mapping : Arrays.asList(Collections.<Integer,Integer>emptyMap(),Collections.singletonMap(7,1),Collections.singletonMap(1,7),Collections.singletonMap(9,1),reciprocal)) for (boolean selected : new boolean[]{false,true}) {
      Backup b=new Backup(source,true,true,true,mapping,Collections.singletonMap(1,"x"),Collections.singletonMap(1,valid),7,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,Evidence.KNOWN,false);
      Snapshot snapshot=active(7,"x"); Input in=input(b);
      Status full=RestoreSubscriptionPlanner.plan(b,snapshot,selected?new Selection(b,snapshot,7,1):null).status;
      Decision scoped=RestoreAssociationPlanner.plan(in,snapshot,selected?new Choice(in,snapshot,7,1):null).decision;
      Decision expected=(full==Status.READY || full==Status.NO_RECOVERY_REQUIRED)?Decision.PRESERVE:full==Status.NEEDS_CONFIRMATION?Decision.NEEDS_CONFIRMATION:full==Status.INVALID?Decision.INVALID:Decision.AMBIGUOUS;
      assertEquals(expected,scoped);
    }
  }
}
