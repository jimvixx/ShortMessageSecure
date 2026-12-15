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

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.Assert.assertEquals;

@RunWith(AndroidJUnit4.class)
public class StagedByteSnapshotAndroidTest {
  @Test public void validPreferencesAndForbiddenXml() {
    assertStructure(StagedByteSnapshot.Structure.VALID, "<map><string name='x'>hello &amp; goodbye</string></map>");
    assertStructure(StagedByteSnapshot.Structure.INVALID, "<!DOCTYPE map><map/>");
    assertStructure(StagedByteSnapshot.Structure.INVALID, "<!DOCTYPE map [<!ENTITY x SYSTEM 'file:///nonexistent'>]><map><string name='x'>&x;</string></map>");
    assertStructure(StagedByteSnapshot.Structure.INVALID, "<!DOCTYPE map SYSTEM 'file:///nonexistent'><map/>");
    assertStructure(StagedByteSnapshot.Structure.INVALID, "<!DOCTYPE map [<!ENTITY % ext SYSTEM 'file:///nonexistent'>%ext;]><map/>");
    assertStructure(StagedByteSnapshot.Structure.INVALID, "<!DOCTYPE map [<!ENTITY x 'expanded'>]><map><string name='x'>&x;</string></map>");
    assertStructure(StagedByteSnapshot.Structure.INVALID, "<!DOCTYPE map [<!ENTITY a 'x'><!ENTITY b '&a;&a;'>]><map><string name='x'>&b;</string></map>");
    assertStructure(StagedByteSnapshot.Structure.INVALID, "<map><xi:include xmlns:xi='http://www.w3.org/2001/XInclude' href='file:///nonexistent'/></map>");
  }

  @Test public void utf16DtdIsRejected() {
    byte[] xml = "<?xml version='1.0' encoding='UTF-16'?><!DOCTYPE map [<!ENTITY x 'value'>]><map><string name='x'>&x;</string></map>".getBytes(StandardCharsets.UTF_16);
    StagedByteSnapshot snapshot = StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,
        Collections.singletonMap("shared_prefs/a.xml", xml));
    assertEquals(StagedByteSnapshot.Structure.INVALID, snapshot.preferenceStructure("shared_prefs/a.xml"));
  }

  @Test public void utf16PreferencesAreValid() {
    byte[] xml = "<?xml version='1.0' encoding='UTF-16'?><map><string name='x'>value</string></map>".getBytes(StandardCharsets.UTF_16);
    StagedByteSnapshot snapshot = StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,
        Collections.singletonMap("shared_prefs/a.xml", xml));
    assertEquals(StagedByteSnapshot.Structure.VALID, snapshot.preferenceStructure("shared_prefs/a.xml"));
  }

  private static void assertStructure(StagedByteSnapshot.Structure expected, String xml) {
    StagedByteSnapshot snapshot = StagedByteSnapshot.create(StagedByteSnapshot.Layout.NATIVE_EXTRACTED,
        Collections.singletonMap("shared_prefs/a.xml", xml.getBytes(StandardCharsets.UTF_8)));
    assertEquals(xml, expected, snapshot.preferenceStructure("shared_prefs/a.xml"));
  }
}
