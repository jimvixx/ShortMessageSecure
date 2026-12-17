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
import java.util.Map;

/**
 * A bounded snapshot of caller-selected bytes, not proof of acquisition, completeness or durability.
 * Parsed.OK describes structural extraction only. Its Backup has false completeness flags,
 * so the current planner returns INVALID before considering UNKNOWN inventory; this does not
 * establish that a backup is corrupt. Database and crypto validity remain UNKNOWN.
 */
public final class StagedByteSnapshot {
  public enum Layout { NATIVE_EXTRACTED, SILENCE_RAW, SILENCE_NORMALIZED }
  public enum Evidence { KNOWN, UNKNOWN }
  /** INVALID means parser rejection, not proof that the supplied data is corrupt. */
  public enum Structure { VALID, INVALID, UNKNOWN }
  public enum ParseStatus { OK, UNKNOWN, INVALID }
  public static final class Parsed {
    public final ParseStatus status;
    public final RestoreSubscriptionPlanner.Backup backup;
    private Parsed(ParseStatus status, RestoreSubscriptionPlanner.Backup backup) { this.status = status; this.backup = backup; }
  }
  private static final class Value {
    final String type, text;
    Value(String type, String text) { this.type = type; this.text = text; }
  }
  private static final int MAX_FILE = 1024 * 1024, MAX_TOTAL = 8 * 1024 * 1024, MAX_FILES = 4096;
  private final Layout layout;
  private final Map<String, byte[]> files;

  private StagedByteSnapshot(Layout layout, Map<String, byte[]> files) {
    this.layout = layout;
    this.files = Collections.unmodifiableMap(files);
  }

  /** The caller must not mutate the supplied map or arrays while this method is running. */
  public static StagedByteSnapshot create(Layout layout, Map<String, byte[]> input) {
    try {
    if (layout == null || input == null || input.size() > MAX_FILES) throw new IllegalArgumentException("Invalid snapshot");
    // The caller retains exclusive ownership during this one-pass bounded copy.
    long total = 0, nameBytes = 0; int count = 0;
    Map<String, byte[]> copy = new HashMap<>();
    java.util.Set<String> directories = new java.util.HashSet<>();
    for (Map.Entry<String, byte[]> entry : input.entrySet()) {
      String name = entry.getKey(); byte[] bytes = entry.getValue();
      if (++count > MAX_FILES || !validName(name) || name.length() > 1024 || bytes == null || bytes.length > MAX_FILE) throw new IllegalArgumentException("Invalid snapshot entry");
      total += bytes.length; nameBytes += name.length();
      if (total > MAX_TOTAL || nameBytes > 262144 || directories.contains(name) || copy.containsKey(name)) throw new IllegalArgumentException("Invalid snapshot bounds");
      int slash = name.indexOf('/');
      while (slash >= 0) {
        String parent = name.substring(0, slash);
        if (copy.containsKey(parent)) throw new IllegalArgumentException("File directory collision");
        directories.add(parent); slash = name.indexOf('/', slash + 1);
      }
      copy.put(name, bytes.clone());
    }
    return new StagedByteSnapshot(layout, copy);
    } catch (java.util.ConcurrentModificationException e) {
      throw new IllegalArgumentException("Snapshot input changed during copying", e);
    }
  }

  public Layout layout() { return layout; }
  public byte[] file(String name) { byte[] value = files.get(name); return value == null ? null : value.clone(); }
  public Evidence fileEvidence(String name) { return files.containsKey(name) ? Evidence.KNOWN : Evidence.UNKNOWN; }
  public Evidence provenance() { return Evidence.UNKNOWN; }
  public Evidence completeness() { return Evidence.UNKNOWN; }
  public Evidence cryptoValidity() { return Evidence.UNKNOWN; }
  public Evidence canonicalReferences() { return Evidence.UNKNOWN; }

  interface ParserFactory { javax.xml.parsers.SAXParserFactory create() throws javax.xml.parsers.ParserConfigurationException; }
  interface ParserRun {
    void run(javax.xml.parsers.SAXParser parser, byte[] bytes, org.xml.sax.helpers.DefaultHandler handler) throws org.xml.sax.SAXException, java.io.IOException;
  }
  private static final class XmlResult {
    final Structure status; final Map<String, Value> values;
    XmlResult(Structure status, Map<String, Value> values) { this.status=status; this.values=values; }
  }
  /** Checks only bounded XML grammar; VALID does not certify backup contents. */
  public Structure preferenceStructure(String name) {
    return preferenceStructure(name, javax.xml.parsers.SAXParserFactory::newInstance);
  }
  Structure preferenceStructure(String name, ParserFactory provider) {
    byte[] bytes = files.get(name);
    return bytes == null ? Structure.UNKNOWN : parsePreferences(bytes, provider).status;
  }
  Structure preferenceStructure(String name, ParserFactory provider, ParserRun run) {
    byte[] bytes = files.get(name);
    return bytes == null ? Structure.UNKNOWN : parsePreferences(bytes, provider, run).status;
  }
  private static XmlResult parsePreferences(byte[] bytes, ParserFactory provider) {
    return parsePreferences(bytes, provider, (parser, input, handler) -> parser.parse(new java.io.ByteArrayInputStream(input), handler));
  }
  private static XmlResult parsePreferences(byte[] bytes, ParserFactory provider, ParserRun run) {
    javax.xml.parsers.SAXParser parser;
    Grammar handler = new Grammar();
    try {
      javax.xml.parsers.SAXParserFactory factory = provider.create();
      // Android's boot-loaded Harmony factory constructs only its Expat reader,
      // which has no XInclude processor and inherits unsupported XInclude methods.
      boolean platformExpat = factory.getClass().getName().equals("org.apache.harmony.xml.parsers.SAXParserFactoryImpl")
          && factory.getClass().getClassLoader() == Object.class.getClassLoader();
      if (!platformExpat) {
        // XInclude can resolve resources before the grammar sees an include element.
        factory.setXIncludeAware(false);
        if (factory.isXIncludeAware()) return new XmlResult(Structure.UNKNOWN,null);
      }
      factory.setNamespaceAware(false);
      if (factory.isNamespaceAware()) return new XmlResult(Structure.UNKNOWN,null);
      factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
      factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      parser = factory.newSAXParser();
      if (platformExpat && (!parser.getClass().getName().equals("org.apache.harmony.xml.parsers.SAXParserImpl")
          || parser.getClass().getClassLoader() != Object.class.getClassLoader()
          || !parser.getXMLReader().getClass().getName().equals("org.apache.harmony.xml.ExpatReader")
          || parser.getXMLReader().getClass().getClassLoader() != Object.class.getClassLoader())) return new XmlResult(Structure.UNKNOWN,null);
      // Reject the DTD before declarations can be expanded; inability to install this
      // handler makes the parser unusable rather than weakening the protection.
      parser.setProperty("http://xml.org/sax/properties/lexical-handler", handler);
    } catch (javax.xml.parsers.ParserConfigurationException | org.xml.sax.SAXException | RuntimeException e) {
      return new XmlResult(Structure.UNKNOWN,null);
    } catch (javax.xml.parsers.FactoryConfigurationError | LinkageError e) {
      return new XmlResult(Structure.UNKNOWN,null);
    }
    try {
      run.run(parser, bytes, handler);
      return handler.complete ? new XmlResult(Structure.VALID,handler.values) : new XmlResult(Structure.INVALID,null);
    } catch (org.xml.sax.SAXException | java.io.IOException e) {
      return new XmlResult(Structure.INVALID,null);
    } catch (RuntimeException | LinkageError e) {
      return new XmlResult(Structure.UNKNOWN,null);
    }
  }

  /** Preference-only structural parse; unproven completeness uses false flags, so planner returns INVALID. */
  public Parsed parse() { return parse(javax.xml.parsers.SAXParserFactory::newInstance); }

  Parsed parse(ParserFactory provider) {
    String legacy = "shared_prefs/org.smssecure.smssecure_preferences.xml";
    String normalized = "shared_prefs/org.jimvixx.smsecure_preferences.xml";
    if (files.containsKey(legacy) && files.containsKey(normalized)) return new Parsed(ParseStatus.INVALID, null);
    String defaults = layout == Layout.SILENCE_RAW ? legacy : normalized;
    String other = layout == Layout.SILENCE_RAW ? normalized : legacy;
    if (files.containsKey(other)) return new Parsed(ParseStatus.INVALID, null);
    byte[] pref = files.get(defaults), secure = files.get("shared_prefs/SecureSMS-Preferences.xml");
    if (pref == null || secure == null) return new Parsed(ParseStatus.UNKNOWN, null);
    if (pref.length == 0 || secure.length == 0) return new Parsed(ParseStatus.INVALID, null);
    XmlResult parsedPref = parsePreferences(pref, provider);
    XmlResult parsedSecure = parsePreferences(secure, provider);
    if (parsedPref.status == Structure.UNKNOWN || parsedSecure.status == Structure.UNKNOWN) return new Parsed(ParseStatus.UNKNOWN,null);
    if (parsedPref.status == Structure.INVALID || parsedSecure.status == Structure.INVALID) return new Parsed(ParseStatus.INVALID,null);
    Map<String, Value> p = parsedPref.values, k = parsedSecure.values;
    try {
      Map<Integer,Integer> bindings = new HashMap<>(); Map<Integer,String> iccs = new HashMap<>();
      Map<Integer,Boolean> pub = new HashMap<>(), priv = new HashMap<>(), sessions = new HashMap<>();
      java.util.Set<Integer> reserved = new java.util.HashSet<>(); int last = 0; boolean conflict = false;
      for (Map.Entry<String,Value> entry : p.entrySet()) {
        String key = entry.getKey(); Value v = entry.getValue();
        if (key.equals("last_app_subscription_id")) last = parseInt(v, "int");
        else if (key.startsWith("app_subscription_id_for_device_subscription_id_")) bindings.put(suffix(key,"app_subscription_id_for_device_subscription_id_"),parseInt(v,"int"));
        else if (key.startsWith("icc_id_for_app_subscription_id_")) { int id=suffix(key,"icc_id_for_app_subscription_id_"); if (!v.type.equals("string") || v.text.isEmpty()) throw new IllegalArgumentException(); iccs.put(id,v.text); reserved.add(id); }
        else if (key.startsWith("number_for_app_subscription_id_")) { if (!v.type.equals("string")) throw new IllegalArgumentException(); reserved.add(suffix(key,"number_for_app_subscription_id_")); }
        else if (key.startsWith("subscription_mapping_conflict_")) { if (!v.type.equals("boolean")) throw new IllegalArgumentException(); reserved.add(suffix(key,"subscription_mapping_conflict_")); conflict |= v.text.equals("true"); }
      }
      for (Map.Entry<String,Value> entry : k.entrySet()) {
        String key=entry.getKey(), a="pref_identity_public_curve25519", b="pref_identity_private_curve25519";
        if (key.equals(a) || key.equals(b)) throw new IllegalArgumentException();
        if (key.startsWith(a+"_")) { if (!entry.getValue().type.equals("string") || entry.getValue().text.isEmpty()) throw new IllegalArgumentException(); pub.put(suffix(key,a+"_"),true); }
        if (key.startsWith(b+"_")) { if (!entry.getValue().type.equals("string") || entry.getValue().text.isEmpty()) throw new IllegalArgumentException(); priv.put(suffix(key,b+"_"),true); }
      }
      for (Map.Entry<String,byte[]> entry : files.entrySet()) {
        String prefix="files/sessions-v2/", name=entry.getKey();
        if (!name.startsWith(prefix)) continue;
        String[] parts=name.substring(prefix.length()).split("\\.",-1);
        if (parts.length != 2 || !parts[0].matches("[1-9][0-9]*") || entry.getValue().length == 0) throw new IllegalArgumentException();
        Long.parseLong(parts[0]); sessions.put(number(parts[1]),true);
      }
      reserved.addAll(pub.keySet()); reserved.addAll(priv.keySet()); reserved.addAll(sessions.keySet());
      for (int id : reserved) last=Math.max(last,id);
      for (Map.Entry<Integer,Integer> binding : bindings.entrySet()) {
        last=Math.max(last,binding.getValue());
        if (layout != Layout.NATIVE_EXTRACTED) last=Math.max(last,binding.getKey());
      }
      java.util.Set<Integer> crypto = new java.util.HashSet<>(); crypto.addAll(pub.keySet()); crypto.addAll(priv.keySet()); crypto.addAll(sessions.keySet());
      Map<Integer,RestoreSubscriptionPlanner.Namespace> namespaces = new HashMap<>();
      for (int id : crypto) {
        RestoreSubscriptionPlanner.Presence x=pub.containsKey(id)?RestoreSubscriptionPlanner.Presence.PRESENT:RestoreSubscriptionPlanner.Presence.ABSENT;
        RestoreSubscriptionPlanner.Presence y=priv.containsKey(id)?RestoreSubscriptionPlanner.Presence.PRESENT:RestoreSubscriptionPlanner.Presence.ABSENT;
        RestoreSubscriptionPlanner.Presence z=sessions.containsKey(id)?RestoreSubscriptionPlanner.Presence.PRESENT:RestoreSubscriptionPlanner.Presence.ABSENT;
        namespaces.put(id,new RestoreSubscriptionPlanner.Namespace(x,y,z,x==RestoreSubscriptionPlanner.Presence.ABSENT && y==RestoreSubscriptionPlanner.Presence.ABSENT?RestoreSubscriptionPlanner.Evidence.ABSENT:RestoreSubscriptionPlanner.Evidence.UNKNOWN,z==RestoreSubscriptionPlanner.Presence.ABSENT?RestoreSubscriptionPlanner.Evidence.ABSENT:RestoreSubscriptionPlanner.Evidence.UNKNOWN));
      }
      RestoreSubscriptionPlanner.Source source=layout==Layout.NATIVE_EXTRACTED?RestoreSubscriptionPlanner.Source.NATIVE:RestoreSubscriptionPlanner.Source.SILENCE;
      RestoreSubscriptionPlanner.Backup backup=new RestoreSubscriptionPlanner.Backup(source,false,false,false,bindings,iccs,namespaces,last,bindings.isEmpty()?RestoreSubscriptionPlanner.Evidence.ABSENT:RestoreSubscriptionPlanner.Evidence.KNOWN,RestoreSubscriptionPlanner.Evidence.KNOWN,RestoreSubscriptionPlanner.Evidence.UNKNOWN,iccs.isEmpty()?RestoreSubscriptionPlanner.Evidence.ABSENT:RestoreSubscriptionPlanner.Evidence.KNOWN,conflict);
      return new Parsed(ParseStatus.OK,backup);
    } catch (IllegalArgumentException e) { return new Parsed(ParseStatus.INVALID,null); }
  }
  private static int parseInt(Value value,String type) { if (!value.type.equals(type)) throw new IllegalArgumentException(); return number(value.text); }
  private static int suffix(String key,String prefix) { return number(key.substring(prefix.length())); }
  private static int number(String value) { if (!value.matches("0|[1-9][0-9]*")) throw new IllegalArgumentException(); return Integer.parseInt(value); }

  private static final class Grammar extends org.xml.sax.ext.DefaultHandler2 {
    private final java.util.Set<String> names = new java.util.HashSet<>();
    private int depth, elements, textSize;
    private String currentType, currentName, currentValue;
    private final StringBuilder content = new StringBuilder();
    private final Map<String, Value> values = new HashMap<>();
    private boolean complete;
    @Override public void startDTD(String name, String publicId, String systemId) throws org.xml.sax.SAXException { throw new org.xml.sax.SAXException(); }
    @Override public org.xml.sax.InputSource resolveEntity(String publicId, String systemId) throws org.xml.sax.SAXException { throw new org.xml.sax.SAXException(); }
    @Override public org.xml.sax.InputSource resolveEntity(String name, String publicId, String baseURI, String systemId) throws org.xml.sax.SAXException { throw new org.xml.sax.SAXException(); }
    @Override public void startElement(String uri, String local, String name, org.xml.sax.Attributes attributes) throws org.xml.sax.SAXException {
      if (++elements > MAX_FILES || ++depth > 3 || attributes.getLength() > 2 || complete) throw new org.xml.sax.SAXException();
      if (depth == 1) {
        if (!name.equals("map") || attributes.getLength() != 0) throw new org.xml.sax.SAXException();
      } else if (depth == 2) {
        currentType = name; String key = attributes.getValue("name"), value = attributes.getValue("value");
        currentName = key; currentValue = value; content.setLength(0);
        if (key == null || key.isEmpty() || !names.add(key)) throw new org.xml.sax.SAXException();
        if (name.equals("string") || name.equals("set")) {
          if (attributes.getLength() != 1 || value != null) throw new org.xml.sax.SAXException();
        } else if (name.equals("int") || name.equals("long") || name.equals("float") || name.equals("boolean")) {
          if (attributes.getLength() != 2 || value == null) throw new org.xml.sax.SAXException();
          try {
            if (name.equals("int")) Integer.parseInt(value);
            else if (name.equals("long")) Long.parseLong(value);
            else if (name.equals("float")) Float.parseFloat(value);
            else if (!value.equals("true") && !value.equals("false")) throw new NumberFormatException();
          } catch (NumberFormatException e) { throw new org.xml.sax.SAXException(); }
        } else throw new org.xml.sax.SAXException();
      } else if (!"set".equals(currentType) || !name.equals("string") || attributes.getLength() != 0) throw new org.xml.sax.SAXException();
    }
    @Override public void characters(char[] chars, int start, int count) throws org.xml.sax.SAXException {
      textSize += count; if (textSize > MAX_FILE) throw new org.xml.sax.SAXException();
      if (depth == 2 && "string".equals(currentType)) { content.append(chars,start,count); return; }
      if (depth == 3 && "set".equals(currentType)) return;
      for (int i = start; i < start + count; i++) if (!Character.isWhitespace(chars[i])) throw new org.xml.sax.SAXException();
    }
    @Override public void endElement(String uri, String local, String name) {
      if (depth == 2) values.put(currentName,new Value(currentType,"string".equals(currentType) ? content.toString() : currentValue));
      if (depth == 1) complete = true; depth--;
    }
    @Override public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
    @Override public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
  }

  private static boolean validName(String name) {
    if (name == null || name.isEmpty() || name.charAt(0) == '/' || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) return false;
    String[] parts = name.split("/", -1);
    if (parts.length < 2 || parts.length > 32 || !(parts[0].equals("files") || parts[0].equals("databases") || parts[0].equals("shared_prefs"))) return false;
    for (String part : parts) if (part.isEmpty() || part.length() > 255 || part.equals(".") || part.equals("..")) return false;
    return true;
  }
}
