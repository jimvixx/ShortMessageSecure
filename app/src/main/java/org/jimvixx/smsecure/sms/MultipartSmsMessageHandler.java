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

import androidx.annotation.Nullable;

import org.jimvixx.smsecure.logging.Log;
import org.jimvixx.smsecure.util.Base64;

import java.io.IOException;

public class MultipartSmsMessageHandler {

  private static final String TAG = MultipartSmsMessageHandler.class.getSimpleName();

  private IncomingTextMessage processMessage(MultipartSmsTransportMessage message) {
    Log.w(TAG, "Processing message...");
    String strippedMessage = Base64.encodeBytesWithoutPadding(message.getStrippedMessage());

    if (message.getWireType() == MultipartSmsTransportMessage.WIRETYPE_KEY) {
      return new IncomingKeyExchangeMessage(message.getBaseMessage(), strippedMessage);
    } else if (message.getWireType() == MultipartSmsTransportMessage.WIRETYPE_PREKEY) {
      return new IncomingPreKeyBundleMessage(message.getBaseMessage(), strippedMessage);
    } else if (message.getWireType() == MultipartSmsTransportMessage.WIRETYPE_END_SESSION) {
      return new IncomingEndSessionMessage(message.getBaseMessage(), strippedMessage);
    } else if (message.getWireType() == MultipartSmsTransportMessage.WIRETYPE_XMPP_EXCHANGE) {
      return new IncomingXmppExchangeMessage(message.getBaseMessage(), strippedMessage);
    } else {
      return new IncomingEncryptedMessage(message.getBaseMessage(), strippedMessage);
    }
  }

  @Nullable
  public synchronized IncomingTextMessage processPotentialMultipartMessage(IncomingTextMessage message) {
    try {
      MultipartSmsTransportMessage transportMessage = new MultipartSmsTransportMessage(message);

      if (transportMessage.isInvalid()) return message;
      else if (transportMessage.isSinglePart()) return processMessage(transportMessage);
      else return null;
    } catch (IOException e) {
      Log.w(TAG, e);
      return message;
    }
  }

  public synchronized String getEncodedMessage(OutgoingTextMessage message) {
    return MultipartSmsTransportMessage.getEncodedMessage(message);
  }
}
