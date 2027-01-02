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

import org.jimvixx.smsecure.logging.Log;
import org.jimvixx.smsecure.protocol.WirePrefix;
import org.jimvixx.smsecure.util.Base64;
import org.junit.Test;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mockStatic;

public class MultipartSmsMessageHandlerTest {
  @Test public void truncatedVersionHeaderReturnsOriginal() throws Exception {
    assertTruncatedReturnsOriginal("t9qsEA", new byte[]{0x10});
  }

  @Test public void truncatedMultipartHeaderReturnsOriginal() throws Exception {
    assertTruncatedReturnsOriginal("2RlmEAI", new byte[]{0x10, 0x02});
  }

  @Test public void whitespacePayloadDecodingToEmptyReturnsOriginal() throws Exception {
    String payload = "    ";
    String body = WirePrefix.calculateEncryptedMesagePrefix(payload) + payload;
    assertTruncatedReturnsOriginal(body, new byte[0]);
  }

  private void assertTruncatedReturnsOriginal(String body, byte[] decoded) throws Exception {
    assertTrue(WirePrefix.isEncryptedMessage(body));
    assertArrayEquals(decoded, Base64.decodeWithoutPadding(body.substring(WirePrefix.PREFIX_SIZE)));
    IncomingTextMessage message = new IncomingTextMessage("sender", 1, 0, body, 1);
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      assertSame(message, new MultipartSmsMessageHandler().processPotentialMultipartMessage(message));
    }
  }

  @Test public void twoByteSinglePartPreservesVersion() {
    String payload = Base64.encodeBytesWithoutPadding(new byte[]{0x10, 0x01});
    IncomingTextMessage message = message(WirePrefix.calculateEncryptedMesagePrefix(payload) + payload);
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      IncomingTextMessage result = new MultipartSmsMessageHandler().processPotentialMultipartMessage(message);
      assertTrue(result instanceof IncomingEncryptedMessage);
      assertEquals(Base64.encodeBytesWithoutPadding(new byte[]{0x10}), result.getMessageBody());
    }
  }

  @Test public void legacyVersionZeroRetainsEntireMessage() {
    byte[] legacy = {0x00, 0x02, 0x42};
    String payload = Base64.encodeBytesWithoutPadding(legacy);
    IncomingTextMessage message = message(WirePrefix.calculateEncryptedMesagePrefix(payload) + payload);
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      IncomingTextMessage result = new MultipartSmsMessageHandler().processPotentialMultipartMessage(message);
      assertTrue(result instanceof IncomingEncryptedMessage);
      assertEquals(payload, result.getMessageBody());
    }
  }

  @Test public void validSinglePartWireTypesArePreserved() {
    String[] wires = {"8rE1EAFC", "8tjwEAFC", "Xo1aEAFC", "eYH0EAFC", "VNl8EAFC"};
    Class<?>[] types = {IncomingEncryptedMessage.class, IncomingPreKeyBundleMessage.class,
            IncomingEndSessionMessage.class, IncomingKeyExchangeMessage.class, IncomingXmppExchangeMessage.class};
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      for (int i = 0; i < wires.length; i++) {
        assertTrue(WirePrefix.isPrefixedMessage(wires[i]));
        IncomingTextMessage original = message(wires[i]);
        IncomingTextMessage result = new MultipartSmsMessageHandler()
                .processPotentialMultipartMessage(original);
        assertEquals(types[i], result.getClass());
        assertEquals("EEI", result.getMessageBody());
        assertEquals(original.getSender(), result.getSender());
        assertEquals(original.getSenderDeviceId(), result.getSenderDeviceId());
        assertEquals(original.getSentTimestampMillis(), result.getSentTimestampMillis());
        assertEquals(original.getSubscriptionId(), result.getSubscriptionId());
      }
    }
  }

  @Test public void outboundEncoderPreservesExactWireBytes() throws Exception {
    MultipartSmsMessageHandler handler = new MultipartSmsMessageHandler();
    OutgoingTextMessage encrypted = new OutgoingEncryptedMessage(null, "EEI", 1);
    OutgoingTextMessage[] messages = {encrypted, new OutgoingPrekeyBundleMessage(encrypted, "EEI"),
            new OutgoingEndSessionMessage(encrypted), new OutgoingKeyExchangeMessage(null, "EEI", 1)};
    String[] expectedWires = {"8rE1EAFC", "8tjwEAFC", "Xo1aEAFC", "eYH0EAFC"};

    for (int i = 0; i < messages.length; i++) {
      String encoded = handler.getEncodedMessage(messages[i]);
      assertEquals(expectedWires[i], encoded);
      assertArrayEquals(new byte[]{0x10, 0x01, 0x42},
              Base64.decodeWithoutPadding(encoded.substring(WirePrefix.PREFIX_SIZE)));
    }
  }

  @Test public void invalidFragmentCountOrIndexReturnsOriginal() {
    String[] wires = {
            "AWohEAA",     // Index 0, count 0.
            "rLHKEBEh",    // Index 1, count 1.
            "+5MFECIh",    // Index 2, count 2.
            "Ir2tABJC"     // Version zero, index 1, effective count 1.
    };
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      MultipartSmsMessageHandler handler = new MultipartSmsMessageHandler();
      for (String wire : wires) {
        assertTrue(WirePrefix.isPrefixedMessage(wire));
        IncomingTextMessage original = message(wire);
        assertSame(wire, original, handler.processPotentialMultipartMessage(original));
      }
    }
  }

  @Test public void invalidBase64WithValidWirePrefixReturnsOriginal() {
    String body = "FIgA!A";
    assertTrue(WirePrefix.isEncryptedMessage(body));
    IncomingTextMessage message = message(body);
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      assertSame(message, new MultipartSmsMessageHandler().processPotentialMultipartMessage(message));
    }
  }

  @Test public void transportSizingAndDecodeBoundaryArePreserved() throws Exception {
    SmsTransportDetails details = new SmsTransportDetails();
    assertEquals(117, SmsTransportDetails.BASE_MAX_BYTES);
    assertEquals(116, SmsTransportDetails.SINGLE_MESSAGE_MAX_BYTES);
    assertEquals(63, SmsTransportDetails.ENCRYPTED_SINGLE_MESSAGE_BODY_MAX_SIZE);
    assertEquals(115, SmsTransportDetails.FIRST_MULTI_MESSAGE_MAX_BYTES);
    assertEquals(114, SmsTransportDetails.MULTI_MESSAGE_MAX_BYTES);
    assertEquals(1, details.getMessageCountForBytes(116));
    assertEquals(2, details.getMessageCountForBytes(117));
    assertEquals(2, details.getMessageCountForBytes(229));
    assertEquals(3, details.getMessageCountForBytes(230));

    assertArrayEquals(new byte[]{0x10, 0x42},
            details.getDecodedMessage("E \tE\rI\n".getBytes(StandardCharsets.US_ASCII)));
    assertThrows(IOException.class, () -> details.getDecodedMessage("EEI=Z".getBytes(StandardCharsets.US_ASCII)));
  }

  @Test public void paddingPreservesBytesAtSizingBoundaries() {
    SmsTransportDetails details = new SmsTransportDetails();
    int[] bodyLengths = {62, 63, 64, 176, 177};
    int[] paddedLengths = {63, 63, 176, 176, 290};
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      for (int i = 0; i < bodyLengths.length; i++) {
        byte[] body = new byte[bodyLengths[i]];
        Arrays.fill(body, (byte) 0x42);
        byte[] padded = details.getPaddedMessageBody(body);
        assertArrayEquals(Arrays.copyOf(body, paddedLengths[i]), padded);
        assertArrayEquals(body, details.getStrippedPaddingMessageBody(padded));
      }
    }
  }

  @Test public void obsoleteFragmentsAreDiscardedInBothArrivalOrders() {
    IncomingTextMessage first = message("hUIvEAIhQg");
    IncomingTextMessage second = message("xpWiEBIhQw");
    assertTrue(WirePrefix.isPrefixedMessage(first.getMessageBody()));
    assertTrue(WirePrefix.isPrefixedMessage(second.getMessageBody()));

    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      MultipartSmsMessageHandler forward = new MultipartSmsMessageHandler();
      assertNull(forward.processPotentialMultipartMessage(first));
      assertNull(forward.processPotentialMultipartMessage(second));

      MultipartSmsMessageHandler reverse = new MultipartSmsMessageHandler();
      assertNull(reverse.processPotentialMultipartMessage(second));
      assertNull(reverse.processPotentialMultipartMessage(first));
    }
  }

  private static IncomingTextMessage message(String body) {
    return new IncomingTextMessage("sender", 1, 0, body, 1);
  }
}
