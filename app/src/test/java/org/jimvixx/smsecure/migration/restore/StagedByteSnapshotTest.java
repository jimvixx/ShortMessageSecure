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

public class StagedByteSnapshotTest {
  @Test public void copiedBytesAndEvidenceAreIndependent() {
    byte[] value={1,2}; Map<String,byte[]> files=new HashMap<>(); files.put("files/sessions-v2/1.1",value);
    StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.SILENCE_NORMALIZED,files);
    value[0]=8; files.clear(); byte[] copy=s.file("files/sessions-v2/1.1");
    assertArrayEquals(new byte[]{1,2},copy); copy[0]=9; assertEquals(1,s.file("files/sessions-v2/1.1")[0]);
    assertEquals(StagedByteSnapshot.Evidence.UNKNOWN,s.provenance()); assertEquals(StagedByteSnapshot.Evidence.UNKNOWN,s.completeness());
  }
  @Test public void rejectsTraversalAndOversizeBeforeAccepting() {
    for (String name : Arrays.asList("../x","files/../x","/files/a","files//a","files\\\\a","other/a")) {
      try { StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap(name,new byte[]{1})); fail(name); }
      catch (IllegalArgumentException expected) { }
    }
    try { StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("files/a",new byte[1048577])); fail(); }
    catch (IllegalArgumentException expected) { }
  }
  @Test public void absentIsNotProvenMissing() {
    StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.SILENCE_RAW,Collections.emptyMap());
    assertEquals(StagedByteSnapshot.Evidence.UNKNOWN,s.fileEvidence("files/unknown"));
    assertEquals(StagedByteSnapshot.Evidence.UNKNOWN,s.cryptoValidity()); assertEquals(StagedByteSnapshot.Evidence.UNKNOWN,s.canonicalReferences());
  }
  @Test public void xmlStructureRejectsDtdAndReportsMissingUnknown() {
    Map<String,byte[]> files=new HashMap<>();
    files.put("shared_prefs/a.xml","<map><string name='x'>hello</string></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    files.put("shared_prefs/b.xml","<!DOCTYPE map [<!ENTITY x SYSTEM 'file:///no'>]><map>&x;</map>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,files);
    assertEquals(StagedByteSnapshot.Structure.VALID,s.preferenceStructure("shared_prefs/a.xml"));
    assertEquals(StagedByteSnapshot.Structure.INVALID,s.preferenceStructure("shared_prefs/b.xml"));
    assertEquals(StagedByteSnapshot.Structure.UNKNOWN,s.preferenceStructure("shared_prefs/missing.xml"));
  }
  @Test public void parsesSnapshotWithoutFilesystemAndKeepsValidationUnknown() {
    Map<String,byte[]> files=new HashMap<>();
    files.put("shared_prefs/org.jimvixx.smsecure_preferences.xml", "<map><int name='last_app_subscription_id' value='1'/><string name='icc_id_for_app_subscription_id_1'>x</string></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    files.put("shared_prefs/SecureSMS-Preferences.xml", "<map><string name='pref_identity_public_curve25519_1'>a</string><string name='pref_identity_private_curve25519_1'>b</string></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    files.put("databases/messages.db", new byte[]{1}); files.put("files/sessions-v2/1.1",new byte[]{2});
    StagedByteSnapshot snapshot=StagedByteSnapshot.create(StagedByteSnapshot.Layout.SILENCE_NORMALIZED,files);
    StagedByteSnapshot.Parsed parsed=snapshot.parse();
    assertEquals(StagedByteSnapshot.ParseStatus.OK,parsed.status);
    assertEquals(RestoreSubscriptionPlanner.Source.SILENCE,parsed.backup.source);
    assertEquals("x",parsed.backup.iccs.get(1));
    assertFalse(parsed.backup.filesComplete); assertFalse(parsed.backup.databaseComplete); assertFalse(parsed.backup.preferencesComplete);
    assertEquals(RestoreSubscriptionPlanner.Evidence.UNKNOWN,parsed.backup.inventoryEvidence);
    assertEquals(RestoreSubscriptionPlanner.Evidence.UNKNOWN,parsed.backup.namespaces.get(1).identityValidity);
    assertEquals(RestoreSubscriptionPlanner.Evidence.UNKNOWN,parsed.backup.namespaces.get(1).sessionValidity);
  }
  @Test public void missingSnapshotInputsAreUnknownAndConflictingPrefsInvalid() {
    StagedByteSnapshot empty=StagedByteSnapshot.create(StagedByteSnapshot.Layout.SILENCE_RAW,Collections.emptyMap());
    assertEquals(StagedByteSnapshot.ParseStatus.UNKNOWN,empty.parse().status);
    Map<String,byte[]> files=new HashMap<>(); files.put("shared_prefs/org.smssecure.smssecure_preferences.xml",new byte[]{1}); files.put("shared_prefs/org.jimvixx.smsecure_preferences.xml",new byte[]{1});
    assertEquals(StagedByteSnapshot.ParseStatus.INVALID,StagedByteSnapshot.create(StagedByteSnapshot.Layout.SILENCE_RAW,files).parse().status);
  }
  @Test public void parserRejectsAliasesAndDuplicateKeysWithoutModifyingBytes() {
    String[] variants={"<map><int name='last_app_subscription_id' value='1'/><int name='last_app_subscription_id' value='2'/></map>","<map><int name='app_subscription_id_for_device_subscription_id_01' value='1'/></map>","<!DOCTYPE map [<!ENTITY x SYSTEM 'file:///no'>]><map>&x;</map>"};
    for (String xml : variants) {
      Map<String,byte[]> files=new HashMap<>(); byte[] original=xml.getBytes(java.nio.charset.StandardCharsets.UTF_8); byte[] before=original.clone();
      files.put("shared_prefs/org.jimvixx.smsecure_preferences.xml",original);
      files.put("shared_prefs/SecureSMS-Preferences.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)); files.put("databases/messages.db",new byte[]{1});
      StagedByteSnapshot snapshot=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,files);
      assertEquals(StagedByteSnapshot.ParseStatus.INVALID,snapshot.parse().status); assertArrayEquals(before,original);
    }
  }
  @Test public void rawSilenceAndPlannerStayFailClosed() {
    Map<String,byte[]> files=new HashMap<>();
    files.put("shared_prefs/org.smssecure.smssecure_preferences.xml","<map><int name='app_subscription_id_for_device_subscription_id_1' value='7'/></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    files.put("shared_prefs/SecureSMS-Preferences.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)); files.put("databases/messages.db",new byte[]{1});
    StagedByteSnapshot.Parsed parsed=StagedByteSnapshot.create(StagedByteSnapshot.Layout.SILENCE_RAW,files).parse();
    assertEquals(StagedByteSnapshot.ParseStatus.OK,parsed.status); assertEquals(Integer.valueOf(7),parsed.backup.bindings.get(1));
    assertNotEquals(RestoreSubscriptionPlanner.Status.READY,RestoreSubscriptionPlanner.plan(parsed.backup,new RestoreSubscriptionPlanner.Snapshot(Collections.singletonMap(1,"x"),RestoreSubscriptionPlanner.Evidence.KNOWN,RestoreSubscriptionPlanner.Evidence.KNOWN),null).status);
  }
  @Test public void rejectsFileDirectoryCollisionsAndLongNames() {
    Map<String,byte[]> collision=new LinkedHashMap<>(); collision.put("files/a",new byte[]{1}); collision.put("files/a/b",new byte[]{2});
    try { StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,collision); fail(); } catch (IllegalArgumentException expected) { }
    char[] chars=new char[5000]; Arrays.fill(chars,'x');
    try { StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("files/"+new String(chars),new byte[]{1})); fail(); } catch (IllegalArgumentException expected) { }
  }

  @Test public void xmlParserUnavailableIsUnknown() {
    Map<String,byte[]> files=Collections.singletonMap("shared_prefs/a.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,files);
    assertEquals(StagedByteSnapshot.Structure.UNKNOWN,s.preferenceStructure("shared_prefs/a.xml", () -> { throw new javax.xml.parsers.ParserConfigurationException(); }));
  }
  @Test public void providerFailureBlocksFullParseWithoutMislabelingData() {
    Map<String,byte[]> files=new HashMap<>();
    files.put("shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    files.put("shared_prefs/SecureSMS-Preferences.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)); files.put("databases/messages.db",new byte[]{1});
    StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,files);
    assertEquals(StagedByteSnapshot.ParseStatus.UNKNOWN,s.parse(() -> { throw new javax.xml.parsers.ParserConfigurationException(); }).status);
  }
  @Test public void xmlGrammarRejectsAdversarialStructuresAndPreservesValidUnknownSet() {
    for (String xml : Arrays.asList("<map><string name='x'><string>bad</string></string></map>","<map><int name='x' value='3' extra='y'/></map>","<map><boolean name='x' value='yes'/></map>","<map><set name='x'><string><string/></string></set></map>","<map><unknown name='x'/></map>")) {
      StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("shared_prefs/a.xml",xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      assertEquals(StagedByteSnapshot.Structure.INVALID,s.preferenceStructure("shared_prefs/a.xml"));
    }
    String valid="<map><set name='unknown'><string>one</string><string>two</string></set><long name='n' value='4'/></map>";
    assertEquals(StagedByteSnapshot.Structure.VALID,StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("shared_prefs/a.xml",valid.getBytes(java.nio.charset.StandardCharsets.UTF_8))).preferenceStructure("shared_prefs/a.xml"));
  }
  @Test public void rejectsCollisionInBothInsertionOrders() {
    Map<String,byte[]> files=new LinkedHashMap<>(); files.put("files/a/b",new byte[]{1}); files.put("files/a",new byte[]{2});
    try { StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,files); fail(); } catch (IllegalArgumentException expected) { }
  }
  @Test public void preferenceParsingDoesNotRequireDatabaseBytesAndPlannerRefuses() {
    Map<String,byte[]> files=new HashMap<>();
    files.put("shared_prefs/org.jimvixx.smsecure_preferences.xml","<map><string name='icc_id_for_app_subscription_id_1'>x</string></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    files.put("shared_prefs/SecureSMS-Preferences.xml","<map><string name='pref_identity_public_curve25519_1'>p</string><string name='pref_identity_private_curve25519_1'>q</string></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    files.put("files/sessions-v2/1.1",new byte[]{1});
    StagedByteSnapshot.Parsed parsed=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,files).parse();
    assertEquals(StagedByteSnapshot.ParseStatus.OK,parsed.status);
    RestoreSubscriptionPlanner.Snapshot active=new RestoreSubscriptionPlanner.Snapshot(Collections.singletonMap(1,"x"),RestoreSubscriptionPlanner.Evidence.KNOWN,RestoreSubscriptionPlanner.Evidence.KNOWN);
    assertEquals(RestoreSubscriptionPlanner.Status.INVALID,RestoreSubscriptionPlanner.plan(parsed.backup,active,null).status);
    assertEquals(RestoreSubscriptionPlanner.Status.INVALID,RestoreSubscriptionPlanner.plan(parsed.backup,active,new RestoreSubscriptionPlanner.Selection(parsed.backup,active,1,1)).status);
  }
  @Test public void iteratorMutationFailsAsInvalidInput() {
    Map<String,byte[]> unstable=new AbstractMap<String,byte[]>() {
      @Override public Set<Entry<String,byte[]>> entrySet() {
        return new AbstractSet<Entry<String,byte[]>>() {
          @Override public int size() { return 1; }
          @Override public Iterator<Entry<String,byte[]>> iterator() { throw new ConcurrentModificationException(); }
        };
      }
    };
    try { StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,unstable); fail(); }
    catch (IllegalArgumentException expected) { }
  }
  @Test public void metadataDepthAndAggregateCapsApply() {
    StringBuilder deep=new StringBuilder("files"); for (int n=0;n<33;n++) deep.append("/a");
    try { StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap(deep.toString(),new byte[0])); fail(); } catch (IllegalArgumentException expected) { }
    Map<String,byte[]> files=new HashMap<>(); for (int n=0;n<9;n++) files.put("files/"+n,new byte[1048576]);
    try { StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,files); fail(); } catch (IllegalArgumentException expected) { }
  }
  @Test public void emptyCryptoStillHasExactInvalidPlannerDecision() {
    Map<String,byte[]> files=new HashMap<>(); files.put("shared_prefs/org.jimvixx.smsecure_preferences.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)); files.put("shared_prefs/SecureSMS-Preferences.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    StagedByteSnapshot.Parsed parsed=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,files).parse();
    assertEquals(StagedByteSnapshot.ParseStatus.OK,parsed.status);
    assertEquals(RestoreSubscriptionPlanner.Status.INVALID,RestoreSubscriptionPlanner.plan(parsed.backup,new RestoreSubscriptionPlanner.Snapshot(Collections.singletonMap(1,"x"),RestoreSubscriptionPlanner.Evidence.KNOWN,RestoreSubscriptionPlanner.Evidence.KNOWN),null).status);
  }
  @Test public void inactiveMappingsConflictAndReservedNumberIdsSurvive() {
    for (StagedByteSnapshot.Layout layout : StagedByteSnapshot.Layout.values()) {
      Map<String,byte[]> files=new HashMap<>(); String pref=layout==StagedByteSnapshot.Layout.SILENCE_RAW?"org.smssecure.smssecure_preferences.xml":"org.jimvixx.smsecure_preferences.xml";
      String xml="<map><int name='app_subscription_id_for_device_subscription_id_9' value='3'/><string name='number_for_app_subscription_id_19'>synthetic</string><boolean name='subscription_mapping_conflict_3' value='true'/></map>";
      files.put("shared_prefs/"+pref,xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)); files.put("shared_prefs/SecureSMS-Preferences.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
      byte[] before=files.get("shared_prefs/"+pref).clone(); StagedByteSnapshot.Parsed parsed=StagedByteSnapshot.create(layout,files).parse();
      assertEquals(StagedByteSnapshot.ParseStatus.OK,parsed.status); assertEquals(Integer.valueOf(3),parsed.backup.bindings.get(9)); assertTrue(parsed.backup.conflicts); assertEquals(19,parsed.backup.lastId); assertArrayEquals(before,files.get("shared_prefs/"+pref));
    }
  }
  @Test public void providerLinkageFailureIsUnknown() {
    StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("shared_prefs/a.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertEquals(StagedByteSnapshot.Structure.UNKNOWN,s.preferenceStructure("shared_prefs/a.xml",() -> { throw new LinkageError(); }));
  }
  @Test public void rawSilenceReservesUncertainBothMappingSides() {
    Map<String,byte[]> files=new HashMap<>(); files.put("shared_prefs/org.smssecure.smssecure_preferences.xml","<map><int name='app_subscription_id_for_device_subscription_id_88' value='23'/></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8)); files.put("shared_prefs/SecureSMS-Preferences.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    StagedByteSnapshot.Parsed parsed=StagedByteSnapshot.create(StagedByteSnapshot.Layout.SILENCE_RAW,files).parse();
    assertEquals(88,parsed.backup.lastId);
  }
  @Test public void parserTimeSaxRejectionAndRuntimeFailureHaveExplicitStatuses() {
    StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("shared_prefs/a.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertEquals(StagedByteSnapshot.Structure.INVALID,s.preferenceStructure("shared_prefs/a.xml",javax.xml.parsers.SAXParserFactory::newInstance,(parser,bytes,handler) -> { throw new org.xml.sax.SAXException(); }));
    assertEquals(StagedByteSnapshot.Structure.UNKNOWN,s.preferenceStructure("shared_prefs/a.xml",javax.xml.parsers.SAXParserFactory::newInstance,(parser,bytes,handler) -> { throw new IllegalStateException(); }));
  }
  @Test public void rejectsDtdExpansionExternalEntitiesAndXInclude() {
    String[] invalid = {
      "<!DOCTYPE map><map/>",
      "<!DOCTYPE map [<!ENTITY x SYSTEM 'file:///nonexistent'>]><map><string name='x'>&x;</string></map>",
      "<!DOCTYPE map SYSTEM 'file:///nonexistent'><map/>",
      "<!DOCTYPE map [<!ENTITY % ext SYSTEM 'file:///nonexistent'>%ext;]><map/>",
      "<!DOCTYPE map [<!ENTITY x 'expanded'>]><map><string name='x'>&x;</string></map>",
      "<!DOCTYPE map [<!ENTITY a 'x'><!ENTITY b '&a;&a;'><!ENTITY c '&b;&b;'>]><map><string name='x'>&c;</string></map>",
      "<map><xi:include xmlns:xi='http://www.w3.org/2001/XInclude' href='file:///nonexistent'/></map>"
    };
    for (String xml : invalid) {
      StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("shared_prefs/a.xml",xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      assertEquals(xml,StagedByteSnapshot.Structure.INVALID,s.preferenceStructure("shared_prefs/a.xml"));
    }
    StagedByteSnapshot valid=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("shared_prefs/a.xml","<map><string name='x'>hello &amp; goodbye</string></map>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertEquals(StagedByteSnapshot.Structure.VALID,valid.preferenceStructure("shared_prefs/a.xml"));
    byte[] utf16="<?xml version='1.0' encoding='UTF-16'?><!DOCTYPE map [<!ENTITY x 'value'>]><map><string name='x'>&x;</string></map>".getBytes(java.nio.charset.StandardCharsets.UTF_16);
    assertEquals(StagedByteSnapshot.Structure.INVALID,StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("shared_prefs/a.xml",utf16)).preferenceStructure("shared_prefs/a.xml"));
  }
  @Test public void unsupportedMandatoryProtectionsAreUnknown() throws Exception {
    StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("shared_prefs/a.xml","<map/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    javax.xml.parsers.SAXParserFactory factory=org.mockito.Mockito.mock(javax.xml.parsers.SAXParserFactory.class);
    javax.xml.parsers.SAXParser parser=org.mockito.Mockito.mock(javax.xml.parsers.SAXParser.class);
    org.mockito.Mockito.when(factory.newSAXParser()).thenReturn(parser);
    org.mockito.Mockito.doThrow(new org.xml.sax.SAXNotRecognizedException()).when(parser).setProperty(org.mockito.ArgumentMatchers.eq("http://xml.org/sax/properties/lexical-handler"),org.mockito.ArgumentMatchers.any());
    assertEquals(StagedByteSnapshot.Structure.UNKNOWN,s.preferenceStructure("shared_prefs/a.xml",() -> factory));
    for (String feature : Arrays.asList("http://xml.org/sax/features/external-general-entities", "http://xml.org/sax/features/external-parameter-entities")) {
      javax.xml.parsers.SAXParserFactory unsupported=org.mockito.Mockito.mock(javax.xml.parsers.SAXParserFactory.class);
      org.mockito.Mockito.doThrow(new org.xml.sax.SAXNotRecognizedException()).when(unsupported).setFeature(feature,false);
      assertEquals(feature,StagedByteSnapshot.Structure.UNKNOWN,s.preferenceStructure("shared_prefs/a.xml",() -> unsupported));
      org.mockito.Mockito.verify(unsupported,org.mockito.Mockito.never()).newSAXParser();
    }
    javax.xml.parsers.SAXParserFactory unsupportedXinclude=org.mockito.Mockito.mock(javax.xml.parsers.SAXParserFactory.class);
    org.mockito.Mockito.doThrow(new UnsupportedOperationException()).when(unsupportedXinclude).setXIncludeAware(false);
    assertEquals(StagedByteSnapshot.Structure.UNKNOWN,s.preferenceStructure("shared_prefs/a.xml",() -> unsupportedXinclude));
    org.mockito.Mockito.verify(unsupportedXinclude,org.mockito.Mockito.never()).newSAXParser();
    javax.xml.parsers.SAXParserFactory stillEnabled=org.mockito.Mockito.mock(javax.xml.parsers.SAXParserFactory.class);
    org.mockito.Mockito.when(stillEnabled.isXIncludeAware()).thenReturn(true);
    assertEquals(StagedByteSnapshot.Structure.UNKNOWN,s.preferenceStructure("shared_prefs/a.xml",() -> stillEnabled));
    org.mockito.Mockito.verify(stillEnabled,org.mockito.Mockito.never()).newSAXParser();
  }
  @Test public void preconfiguredXIncludeCannotAccessCanaryOrSubstitute() throws Exception {
    assertNoExternalAccess("<map><xi:include xmlns:xi='http://www.w3.org/2001/XInclude' href='%s'/></map>",true);
  }
  @Test public void externalDtdAndEntitiesCannotAccessCanary() throws Exception {
    assertNoExternalAccess("<!DOCTYPE map SYSTEM '%s'><map/>",false);
    assertNoExternalAccess("<!DOCTYPE map [<!ENTITY x SYSTEM '%s'>]><map><string name='x'>&x;</string></map>",false);
    assertNoExternalAccess("<!DOCTYPE map [<!ENTITY %% x SYSTEM '%s'>%%x;]><map/>",false);
  }
  @Test public void loopbackCanaryObservesConnection() throws Exception {
    try (java.net.ServerSocket canary=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"));
         java.net.Socket client=new java.net.Socket(java.net.InetAddress.getByName("127.0.0.1"),canary.getLocalPort())) {
      canary.setSoTimeout(2000);
      try (java.net.Socket accepted=canary.accept()) {
        client.getOutputStream().write(42);
        accepted.setSoTimeout(2000);
        assertEquals(42,accepted.getInputStream().read());
      }
    }
  }
  private static void assertNoExternalAccess(String template, boolean enableXInclude) throws Exception {
    try (java.net.ServerSocket canary=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))) {
      java.util.concurrent.atomic.AtomicBoolean accessed=new java.util.concurrent.atomic.AtomicBoolean();
      java.util.concurrent.atomic.AtomicReference<java.io.IOException> serverError=new java.util.concurrent.atomic.AtomicReference<>();
      java.util.concurrent.CountDownLatch ready=new java.util.concurrent.CountDownLatch(1);
      Thread server=new Thread(() -> {
        ready.countDown();
        try (java.net.Socket client=canary.accept()) {
          accessed.set(true);
          client.getOutputStream().write("HTTP/1.0 200 OK\r\nContent-Type: application/xml\r\nContent-Length: 29\r\n\r\n<string name='x'>yes</string>".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        } catch (java.io.IOException e) { if (!canary.isClosed()) serverError.set(e); }
      });
      server.setDaemon(true);
      server.start();
      assertTrue(ready.await(2,java.util.concurrent.TimeUnit.SECONDS));
      String xml=String.format(java.util.Locale.ROOT,template,"http://127.0.0.1:"+canary.getLocalPort()+"/synthetic");
      StagedByteSnapshot s=StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,Collections.singletonMap("shared_prefs/a.xml",xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      javax.xml.parsers.SAXParserFactory enabled=javax.xml.parsers.SAXParserFactory.newInstance();
      enabled.setNamespaceAware(true);
      if (enableXInclude) {
        enabled.setXIncludeAware(true);
        assertTrue(enabled.isXIncludeAware());
      }
      assertEquals(StagedByteSnapshot.Structure.INVALID,s.preferenceStructure("shared_prefs/a.xml",() -> enabled));
      assertFalse(enabled.isXIncludeAware());
      server.join(200);
      canary.close();
      server.join(2000);
      assertFalse("canary server did not finish",server.isAlive());
      assertNull("canary server error",serverError.get());
      assertFalse("XML accessed the synthetic canary",accessed.get());
    }
  }
}
