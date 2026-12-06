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

package org.jimvixx.smsecure.sms;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class MultipartSmsTransportMessageFragmentsTest {

  @Test public void joinsOutOfOrderFragmentsOnlyAfterMissingIndexArrives() {
    MultipartSmsTransportMessageFragments fragments = new MultipartSmsTransportMessageFragments(4);
    assertEquals(4, fragments.getSize());
    assertFalse(fragments.isComplete());

    fragments.add(fragment(3, (byte) 4, (byte) 5, (byte) 6));
    assertFalse(fragments.isComplete());
    fragments.add(fragment(1));
    assertFalse(fragments.isComplete());
    fragments.add(fragment(0, (byte) 1));
    assertFalse(fragments.isComplete());
    fragments.add(fragment(2, (byte) 2, (byte) 3));

    assertTrue(fragments.isComplete());
    assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6}, fragments.getJoined());
  }

  @Test public void duplicateIndexReplacesFragmentWithoutCompletingMissingIndex() {
    MultipartSmsTransportMessageFragments fragments = new MultipartSmsTransportMessageFragments(2);
    fragments.add(fragment(1, (byte) 9));
    assertFalse(fragments.isComplete());
    fragments.add(fragment(1, (byte) 2, (byte) 3));
    assertFalse(fragments.isComplete());

    fragments.add(fragment(0, (byte) 1));
    assertTrue(fragments.isComplete());
    assertArrayEquals(new byte[]{1, 2, 3}, fragments.getJoined());
  }

  @Test public void singleFragmentCompletesAndPreservesBytes() {
    MultipartSmsTransportMessageFragments fragments = new MultipartSmsTransportMessageFragments(1);
    assertEquals(1, fragments.getSize());
    assertFalse(fragments.isComplete());

    fragments.add(fragment(0, (byte) 0, (byte) 127, (byte) -1));
    assertTrue(fragments.isComplete());
    assertArrayEquals(new byte[]{0, 127, -1}, fragments.getJoined());
  }

  private static MultipartSmsTransportMessage fragment(int index, byte... bytes) {
    MultipartSmsTransportMessage fragment = mock(MultipartSmsTransportMessage.class);
    when(fragment.getMultipartIndex()).thenReturn(index);
    when(fragment.getStrippedMessage()).thenReturn(bytes);
    return fragment;
  }
}
