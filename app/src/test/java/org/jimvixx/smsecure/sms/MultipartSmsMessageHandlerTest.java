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
    byte[] legacy = {0x00, 0x01, 0x42};
    String payload = Base64.encodeBytesWithoutPadding(legacy);
    IncomingTextMessage message = message(WirePrefix.calculateEncryptedMesagePrefix(payload) + payload);
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      IncomingTextMessage result = new MultipartSmsMessageHandler().processPotentialMultipartMessage(message);
      assertTrue(result instanceof IncomingEncryptedMessage);
      assertEquals(payload, result.getMessageBody());
    }
  }

  @Test public void validSinglePartWireTypesArePreserved() {
    String payload = "EAFC";
    String[] wires = {"8rE1EAFC", "8tjwEAFC", "Xo1aEAFC", "eYH0EAFC"};
    String[] prefixes = {WirePrefix.calculateEncryptedMesagePrefix(payload),
            WirePrefix.calculatePreKeyBundlePrefix(payload),
            WirePrefix.calculateEndSessionPrefix(payload),
            WirePrefix.calculateKeyExchangePrefix(payload)};
    Class<?>[] types = {IncomingEncryptedMessage.class, IncomingPreKeyBundleMessage.class,
            IncomingEndSessionMessage.class, IncomingKeyExchangeMessage.class};
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      for (int i = 0; i < prefixes.length; i++) {
        assertEquals(wires[i], prefixes[i] + payload);
        IncomingTextMessage result = new MultipartSmsMessageHandler()
                .processPotentialMultipartMessage(message(wires[i]));
        assertEquals(types[i], result.getClass());
        assertEquals("EEI", result.getMessageBody());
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

  @Test public void multipartFragmentsStillAssemble() {
    String first = Base64.encodeBytesWithoutPadding(new byte[]{0x10, 0x02, 0x21, 0x42});
    String second = Base64.encodeBytesWithoutPadding(new byte[]{0x10, 0x12, 0x21, 0x43});
    IncomingTextMessage firstMessage = message(WirePrefix.calculateEncryptedMesagePrefix(first) + first);
    IncomingTextMessage secondMessage = message(WirePrefix.calculateEncryptedMesagePrefix(second) + second);
    try (MockedStatic<Log> logs = mockStatic(Log.class)) {
      MultipartSmsMessageHandler handler = new MultipartSmsMessageHandler();
      assertSame(firstMessage, handler.processPotentialMultipartMessage(firstMessage));
      IncomingTextMessage result = handler.processPotentialMultipartMessage(secondMessage);
      assertTrue(result instanceof IncomingEncryptedMessage);
      assertEquals(Base64.encodeBytesWithoutPadding(new byte[]{0x10, 0x42, 0x43}), result.getMessageBody());
    }
  }

  private static IncomingTextMessage message(String body) {
    return new IncomingTextMessage("sender", 1, 0, body, 1);
  }
}
