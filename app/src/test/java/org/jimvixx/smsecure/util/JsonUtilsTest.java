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

import com.fasterxml.jackson.databind.type.TypeFactory;

import org.jimvixx.smsecure.database.documents.IdentityKeyMismatch;
import org.jimvixx.smsecure.database.documents.IdentityKeyMismatchList;
import org.jimvixx.smsecure.database.documents.NetworkFailure;
import org.jimvixx.smsecure.database.documents.NetworkFailureList;
import org.junit.Test;
import org.whispersystems.libsignal.IdentityKey;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class JsonUtilsTest {

  @Test
  public void malformedStreamIsRejectedWithoutReadingTheWholeInput() throws Exception {
    byte[] data = new byte[100_000];
    Arrays.fill(data, (byte) ' ');
    data[0] = '{';
    ByteArrayInputStream input = new ByteArrayInputStream(data);
    try (InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
      assertThatThrownBy(() -> JsonUtils.fromJson(reader, String[].class)).isInstanceOf(IOException.class);
      assertThat(input.available()).isGreaterThan(0);
    }
  }

  @Test
  public void nullDocumentListsRoundTripWithoutBecomingEmpty() throws Exception {
    String network = JsonUtils.toJson(new NetworkFailureList(null));
    String mismatch = JsonUtils.toJson(new IdentityKeyMismatchList(null));
    assertThat(network).isEqualTo("{\"l\":null}");
    assertThat(mismatch).isEqualTo("{\"list\":null,\"m\":null}");
    assertThat(JsonUtils.fromJson(network, NetworkFailureList.class).getList()).isNull();
    assertThat(JsonUtils.fromJson(mismatch, IdentityKeyMismatchList.class).getList()).isNull();
  }

  @Test
  public void networkFailureDocumentKeepsCompactSchema() throws Exception {
    NetworkFailureList document = new NetworkFailureList(
            Collections.singletonList(new NetworkFailure(42L)));

    assertThat(JsonUtils.toJson(document)).isEqualTo("{\"l\":[{\"r\":42}]}");
  }

  @Test
  public void persistedDocumentsIgnoreUnknownFields() throws Exception {
    String serialized = "{\"l\":[{\"r\":42,\"legacy\":true}],\"future\":\"ignored\"}";

    NetworkFailureList document = JsonUtils.fromJson(serialized, NetworkFailureList.class);

    assertThat(document.getList()).containsExactly(new NetworkFailure(42L));
  }

  @Test
  public void identityKeyMismatchRoundTripsWithCustomEncoding() throws Exception {
    IdentityKey identityKey = new IdentityKey(identityKeyBytes(), 0);
    IdentityKeyMismatchList document = new IdentityKeyMismatchList(
            Collections.singletonList(new IdentityKeyMismatch(7L, identityKey)));

    String serialized = JsonUtils.toJson(document);
    IdentityKeyMismatchList restored =
            JsonUtils.fromJson(serialized, IdentityKeyMismatchList.class);

    assertThat(serialized).contains("\"r\":7",
            "\"k\":\"" + Base64.encodeBytes(identityKey.serialize()) + "\"");
    assertThat(restored.getList()).containsExactly(new IdentityKeyMismatch(7L, identityKey));
  }

  @Test
  public void recentEmojiCollectionPreservesOrderAndUnicode() throws Exception {
    LinkedHashSet<String> emojis = readStringSet("[\"😀\",\"🚀\",\"📱\"]");

    assertThat(emojis).containsExactly("😀", "🚀", "📱");
    assertThat(JsonUtils.toJson(emojis)).isEqualTo("[\"😀\",\"🚀\",\"📱\"]");
  }


  private static final String KEY = "BQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
  private static final String ITEM = "{\"r\":7,\"k\":\"" + KEY + "\"}";
  private static final String LEGACY = "{\"list\":[" + ITEM + "],\"m\":[" + ITEM + "]}";

  @Test
  public void jacksonGoldenIdentityDocumentRemainsReadableAndWritable() throws Exception {
    IdentityKeyMismatchList decoded = JsonUtils.fromJson(LEGACY, IdentityKeyMismatchList.class);
    assertThat(decoded.getList()).hasSize(1);
    assertThat(decoded.getList().get(0).getRecipientId()).isEqualTo(7);
    assertThat(decoded.getList().get(0).getIdentityKey().serialize()).isEqualTo(identityKeyBytes());
    assertThat(JsonUtils.toJson(decoded)).isEqualTo(LEGACY);
    assertThat(JsonUtils.fromJson("{\"list\":[" + ITEM + "]}", IdentityKeyMismatchList.class)
            .getList()).containsExactlyElementsOf(decoded.getList());
    assertThat(JsonUtils.fromJson("{\"m\":[" + ITEM + "]}", IdentityKeyMismatchList.class)
            .getList()).containsExactlyElementsOf(decoded.getList());
  }

  @Test
  public void identityDocumentAcceptsAsciiWhitespaceAndRejectsInvalidBase64() throws Exception {
    String spacedKey = " \\t" + KEY.substring(0, 4) + "\\r\\n" + KEY.substring(4);
    IdentityKeyMismatchList decoded = JsonUtils.fromJson(LEGACY.replace(KEY, spacedKey),
            IdentityKeyMismatchList.class);
    assertThat(decoded.getList().get(0).getIdentityKey().serialize()).isEqualTo(identityKeyBytes());
    assertThatThrownBy(() -> JsonUtils.fromJson(LEGACY.replace(KEY, KEY + "!"),
            IdentityKeyMismatchList.class)).isInstanceOf(IOException.class);
  }

  @Test
  public void jackson2231MultiEntryGoldenPreservesOrder() throws Exception {
    // Captured from the pre-change HEAD document classes and Jackson 2.23.1.
    String second = "{\"r\":8,\"k\":\"" + KEY + "\"}";
    String entries = ITEM + "," + second;
    String golden = "{\"list\":[" + entries + "],\"m\":[" + entries + "]}";
    IdentityKeyMismatchList decoded = JsonUtils.fromJson(golden, IdentityKeyMismatchList.class);
    assertThat(decoded.getList()).extracting(IdentityKeyMismatch::getRecipientId).containsExactly(7L, 8L);
    assertThat(JsonUtils.toJson(decoded)).isEqualTo(golden);
    String network = "{\"l\":[{\"r\":42},{\"r\":43}]}";
    assertThat(JsonUtils.toJson(JsonUtils.fromJson(network, NetworkFailureList.class))).isEqualTo(network);
  }

  @Test
  public void networkMultipleAndLongBoundariesRoundTrip() throws Exception {
    NetworkFailureList original = new NetworkFailureList(Arrays.asList(
            new NetworkFailure(Long.MIN_VALUE), new NetworkFailure(0), new NetworkFailure(Long.MAX_VALUE)));
    String serialized = JsonUtils.toJson(original);
    assertThat(serialized).isEqualTo("{\"l\":[{\"r\":-9223372036854775808},{\"r\":0},{\"r\":9223372036854775807}]}");
    assertThat(JsonUtils.fromJson(serialized, NetworkFailureList.class).getList())
            .containsExactlyElementsOf(original.getList());
  }

  @Test
  public void mismatchMultipleEntriesRetainBytesAndOrder() throws Exception {
    IdentityKey key = new IdentityKey(identityKeyBytes(), 0);
    IdentityKeyMismatchList original = new IdentityKeyMismatchList(Arrays.asList(
            new IdentityKeyMismatch(Long.MIN_VALUE, key), new IdentityKeyMismatch(Long.MAX_VALUE, key)));
    IdentityKeyMismatchList restored = JsonUtils.fromJson(JsonUtils.toJson(original), IdentityKeyMismatchList.class);
    assertThat(restored.getList()).containsExactlyElementsOf(original.getList());
    for (IdentityKeyMismatch mismatch : restored.getList()) {
      assertThat(mismatch.getIdentityKey().serialize()).isEqualTo(identityKeyBytes());
    }
  }

  @Test
  public void historicalListPropertyRespectsPropertyOrder() throws Exception {
    assertThat(JsonUtils.fromJson("{\"list\":[" + ITEM + "],\"m\":[]}", IdentityKeyMismatchList.class).size()).isZero();
    assertThat(JsonUtils.fromJson("{\"m\":[" + ITEM + "],\"list\":[" + ITEM + "]}", IdentityKeyMismatchList.class).size()).isEqualTo(2);
  }

  @Test
  public void emptyAndUnknownPropertiesAreHandled() throws Exception {
    assertThat(JsonUtils.fromJson("{}", NetworkFailureList.class).getList()).isEmpty();
    assertThat(JsonUtils.fromJson("{}", IdentityKeyMismatchList.class).getList()).isEmpty();
    assertThat(JsonUtils.fromJson("{\"m\":[{\"r\":7,\"k\":\"" + KEY + "\",\"x\":{\"nested\":[1]}}],\"unknown\":[{}]}", IdentityKeyMismatchList.class).size()).isEqualTo(1);
    assertThat(JsonUtils.fromJson("{\"l\":null}", NetworkFailureList.class).getList()).isNull();
  }

  @Test
  public void emojiUnicodeEscapingAndDuplicatesArePreserved() throws Exception {
    LinkedHashSet<String> values = readStringSet("[\"Привет\",\"\\uD83D\\uDE00\",\"Привет\",\"a\\\"b\"]");
    assertThat(values).containsExactly("Привет", "😀", "a\"b");
    assertThat(readStringSet(JsonUtils.toJson(values))).containsExactlyElementsOf(values);
    assertThat(readStringSet("[]")).isEmpty();
  }

  @Test
  public void duplicatePropertiesAndHistoricalNumericCoercionsFollowJackson() throws Exception {
    String input = "{\"l\":[{\"r\":2}],\"l\":[{\"r\":\"42\"},{\"r\":1.8},{\"r\":null},{}]}";
    assertThat(JsonUtils.fromJson(input, NetworkFailureList.class).getList()).containsExactly(
            new NetworkFailure(42), new NetworkFailure(1), new NetworkFailure(0), new NetworkFailure(0));
  }

  @Test
  public void inputStreamReaderUsesSuppliedUtf8Decoder() throws Exception {
    byte[] bytes = "[\"Привет 😀\"]".getBytes(StandardCharsets.UTF_8);
    try (InputStreamReader reader = new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
      assertThat(JsonUtils.fromJson(reader, String[].class)).containsExactly("Привет 😀");
    }
  }

  private static LinkedHashSet<String> readStringSet(String value) throws IOException {
    return JsonUtils.getMapper().readValue(value, TypeFactory.defaultInstance()
            .constructCollectionType(LinkedHashSet.class, String.class));
  }

  private static byte[] identityKeyBytes() {
    byte[] bytes = new byte[33];
    bytes[0] = 0x05;
    return bytes;
  }
}
