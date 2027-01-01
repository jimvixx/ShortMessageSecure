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

package org.jimvixx.smsecure.util;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class Base64Test {
  @Test public void encodesAndDecodesKnownPaddedAndUnpaddedValues() throws Exception {
    byte[][] bytes = {{}, {(byte) 0xfb}, {(byte) 0xfb, (byte) 0xff},
            {(byte) 0xfb, (byte) 0xff, (byte) 0xff}};
    String[] padded = {"", "+w==", "+/8=", "+///"};
    String[] unpadded = {"", "+w", "+/8", "+///"};
    for (int i = 0; i < bytes.length; i++) {
      assertEquals(padded[i], Base64.encodeBytes(bytes[i]));
      assertEquals(unpadded[i], Base64.encodeBytesWithoutPadding(bytes[i]));
      assertArrayEquals(bytes[i], Base64.decode(padded[i]));
      assertArrayEquals(bytes[i], Base64.decodeWithoutPadding(unpadded[i]));
    }
  }

  @Test public void encodersDoNotWrapAndSliceUsesOffsetAndLength() {
    byte[] longValue = new byte[120];
    Arrays.fill(longValue, (byte) 0xff);
    assertEquals("/".repeat(160), Base64.encodeBytes(longValue));
    assertEquals("/".repeat(160), Base64.encodeBytesWithoutPadding(longValue));
    byte[] source = {1, (byte) 0xfb, (byte) 0xff, 2};
    assertEquals("+/8=", Base64.encodeBytes(source, 1, 2));
    assertEquals("", Base64.encodeBytes(source, source.length, 0));
    assertThrows(IllegalArgumentException.class, () -> Base64.encodeBytes(source, -1, 1));
    assertThrows(IllegalArgumentException.class, () -> Base64.encodeBytes(source, 0, -1));
    assertThrows(IllegalArgumentException.class, () -> Base64.encodeBytes(source, 1, Integer.MAX_VALUE));
  }

  @Test public void ignoresOnlySupportedAsciiWhitespace() throws Exception {
    assertArrayEquals(new byte[]{'f'}, Base64.decode(" Z\tg=\r=\n"));
    assertArrayEquals(new byte[]{'f'}, Base64.decodeWithoutPadding(" Z\tg\r\n"));
    assertArrayEquals(new byte[0], Base64.decode(" \t\r\n"));
    for (String invalid : new String[]{"Zg==!", "Zg==AA", "Zg=", "Zg===", "=Zg=", "Z", "Zm9vA",
            "Z!g==", "Zg\f==", "Zg\u000b==", "Zg\u00a0==", "Žg==", "-w==", "_w=="}) {
      assertTrue(assertThrows(IOException.class, () -> Base64.decode(invalid))
              .getCause() instanceof IllegalArgumentException);
      assertThrows(IOException.class, () -> Base64.decodeWithoutPadding(invalid));
    }
  }

  @Test public void gzipPayloadDecodesToOriginalBytes() throws Exception {
    byte[] gzip = HexFormat.of().parseHex("1f8b08000000000002ffcb48cdc9c9070086a6103605000000");
    assertArrayEquals(gzip, Base64.decode("H4sIAAAAAAAC/8tIzcnJBwCGphA2BQAAAA=="));
  }
}
