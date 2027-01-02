/*
 * Copyright (C) 2011 Whisper Systems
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

package org.jimvixx.smsecure.sms;

import org.jimvixx.smsecure.logging.Log;
import org.jimvixx.smsecure.protocol.WirePrefix;
import org.jimvixx.smsecure.util.Base64;
import org.jimvixx.smsecure.util.Conversions;

import java.io.IOException;

public class MultipartSmsTransportMessage {

  public static final int SINGLE_MESSAGE_MULTIPART_OVERHEAD = 1;
  public static final int MULTI_MESSAGE_MULTIPART_OVERHEAD = 3;
  public static final int FIRST_MULTI_MESSAGE_MULTIPART_OVERHEAD = 2;
  public static final int WIRETYPE_SECURE = 1;
  public static final int WIRETYPE_PREKEY = 2;
  public static final int WIRETYPE_END_SESSION = 3;
  public static final int WIRETYPE_XMPP_EXCHANGE = 4;
  public static final int WIRETYPE_KEY = 5;
  private static final String TAG = MultipartSmsTransportMessage.class.getName();
  private static final int MULTIPART_SUPPORTED_AFTER_VERSION = 1;
  private static final int VERSION_OFFSET = 0;
  private static final int MULTIPART_OFFSET = 1;
  private final byte[] decodedMessage;
  private final IncomingTextMessage message;
  private final int wireType;

  public MultipartSmsTransportMessage(IncomingTextMessage message) throws IOException {
    try {
      this.message = message;
      this.decodedMessage = decodeMessage(message.getMessageBody());

      this.wireType = classifyWireType(message.getMessageBody());
      Log.w(TAG, "Decoded message with version:   " + getCurrentVersion(decodedMessage));
      Log.w(TAG, "Decoded message with wire type: " + wireType);
    } catch (IllegalArgumentException e) {
      throw new IOException(e);
    }
  }

  /** Checks a message with a recognized wire prefix for an obsolete fragment without logging. */
  public static boolean isObsoleteFragment(String prefixedBody) {
    try {
      byte[] decoded = decodeMessage(prefixedBody);
      return !isInvalid(decoded) && !isSinglePart(decoded);
    } catch (IOException | IllegalArgumentException e) {
      return false;
    }
  }

  private static byte[] decodeMessage(String body) throws IOException {
    byte[] decoded = Base64.decodeWithoutPadding(body.substring(WirePrefix.PREFIX_SIZE));

    // The version and index are read for all transports, including version zero.
    if (decoded.length < 2) throw new IOException("Truncated message header");
    // Obsolete multipart fragments still require a complete three-byte header.
    if (getMultipartCount(decoded) > 1 && decoded.length < 3) {
      throw new IOException("Truncated multipart message header");
    }
    return decoded;
  }

  public static String getEncodedMessage(OutgoingTextMessage message) {
    try {
      byte[] decoded = Base64.decodeWithoutPadding(message.getMessageBody());

      return getEncoded(decoded, message);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }

  private static String getEncoded(byte[] decoded, OutgoingTextMessage message) {
    byte[] messageWithMultipartHeader = new byte[decoded.length + 1];

    System.arraycopy(decoded, 0, messageWithMultipartHeader, 1, decoded.length);

    messageWithMultipartHeader[VERSION_OFFSET] = decoded[VERSION_OFFSET];
    messageWithMultipartHeader[MULTIPART_OFFSET] = Conversions.intsToByteHighAndLow(0, 1);

    String encodedMessage = Base64.encodeBytesWithoutPadding(messageWithMultipartHeader);
    String prefix = calculateWirePrefix(message, encodedMessage);

    return prefix + encodedMessage;
  }

  private static String calculateWirePrefix(OutgoingTextMessage message, String encodedMessage) {
    if (message.isKeyExchange()) {
      return WirePrefix.calculateKeyExchangePrefix(encodedMessage);
    }

    if (message.isPreKeyBundle()) {
      return WirePrefix.calculatePreKeyBundlePrefix(encodedMessage);
    }

    if (message.isEndSession()) {
      return WirePrefix.calculateEndSessionPrefix(encodedMessage);
    }

    return WirePrefix.calculateEncryptedMesagePrefix(encodedMessage);
  }

  private static int classifyWireType(String body) {
    if (WirePrefix.isEncryptedMessage(body)) {
      return WIRETYPE_SECURE;
    } else if (WirePrefix.isPreKeyBundle(body)) {
      return WIRETYPE_PREKEY;
    } else if (WirePrefix.isEndSession(body)) {
      return WIRETYPE_END_SESSION;
    } else if (WirePrefix.isXmppExchange(body)) {
      return WIRETYPE_XMPP_EXCHANGE;
    } else {
      return WIRETYPE_KEY;
    }
  }

  public int getWireType() {
    return wireType;
  }

  private static int getCurrentVersion(byte[] decoded) {
    return Conversions.highBitsToInt(decoded[VERSION_OFFSET]);
  }

  private static int getMultipartIndex(byte[] decoded) {
    return Conversions.highBitsToInt(decoded[MULTIPART_OFFSET]);
  }

  private static int getMultipartCount(byte[] decoded) {
    if (isDeprecatedTransport(decoded)) {
      return 1;
    }

    return Conversions.lowBitsToInt(decoded[MULTIPART_OFFSET]);
  }

  private static boolean isDeprecatedTransport(byte[] decoded) {
    return getCurrentVersion(decoded) < MULTIPART_SUPPORTED_AFTER_VERSION;
  }

  public boolean isInvalid() {
    return isInvalid(decodedMessage);
  }

  private static boolean isInvalid(byte[] decoded) {
    return getMultipartIndex(decoded) >= getMultipartCount(decoded);
  }

  public boolean isSinglePart() {
    return isSinglePart(decodedMessage);
  }

  private static boolean isSinglePart(byte[] decoded) {
    return getMultipartCount(decoded) == 1;
  }

  public byte[] getStrippedMessage() {
    if (isDeprecatedTransport(decodedMessage)) {
      return decodedMessage;
    }

    byte[] stripped = new byte[decodedMessage.length - 1];
    System.arraycopy(decodedMessage, 1, stripped, 0, decodedMessage.length - 1);
    stripped[0] = decodedMessage[VERSION_OFFSET];
    return stripped;
  }

  public IncomingTextMessage getBaseMessage() {
    return message;
  }
}
