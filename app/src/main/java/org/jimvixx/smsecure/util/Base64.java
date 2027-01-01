/*
 * Copyright (C) 2014 Open Whisper Systems
 * Copyright (C) 2025 Jimvixx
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

import java.io.IOException;
import java.util.Arrays;

public final class Base64 {
  private Base64() {}

  public static String encodeBytes(byte[] source) {
    return java.util.Base64.getEncoder().encodeToString(source);
  }

  public static String encodeBytes(byte[] source, int offset, int length) {
    if (offset < 0 || length < 0 || offset > source.length - length) {
      throw new IllegalArgumentException("Invalid Base64 source range");
    }

    return encodeBytes(Arrays.copyOfRange(source, offset, offset + length));
  }

  public static String encodeBytesWithoutPadding(byte[] source) {
    return java.util.Base64.getEncoder().withoutPadding().encodeToString(source);
  }

  public static byte[] decode(String source) throws IOException {
    String normalized = source.replace(" ", "").replace("\t", "").replace("\r", "").replace("\n", "");
    try {
      return java.util.Base64.getDecoder().decode(normalized);
    } catch (IllegalArgumentException e) {
      throw new IOException("Invalid Base64 encoding", e);
    }
  }

  public static byte[] decodeWithoutPadding(String source) throws IOException {
    return decode(source);
  }

  public static int getEncodedBytesForTarget(int targetSize) {
    return (targetSize * 3) / 4;
  }
}
