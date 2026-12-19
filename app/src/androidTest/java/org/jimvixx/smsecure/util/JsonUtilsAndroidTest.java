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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.jimvixx.smsecure.components.emoji.RecentEmojiPageModel;
import org.jimvixx.smsecure.database.documents.IdentityKeyMismatchList;
import org.jimvixx.smsecure.database.documents.NetworkFailure;
import org.jimvixx.smsecure.database.documents.NetworkFailureList;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class JsonUtilsAndroidTest {

  @Test
  public void recentEmojiPersistsAndRestoresInIsolatedPreferences() throws Exception {
    Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
    String name = "json-emoji-test-" + UUID.randomUUID();
    SharedPreferences prefs = target.getSharedPreferences(name, Context.MODE_PRIVATE);
    Context isolated = new ContextWrapper(target) {
      @Override public Context getApplicationContext() { return this; }
      @Override public SharedPreferences getSharedPreferences(String ignored, int mode) { return prefs; }
    };
    try {
      assertThat(prefs.edit().putString("pref_recent_emoji2", "[\"😀\",\"🚀\"]").commit()).isTrue();
      RecentEmojiPageModel model = new RecentEmojiPageModel(isolated);
      assertThat(model.getEmoji()).containsExactly("🚀", "😀");
      // Register after seeding so the signal corresponds to the asynchronous save.
      CountDownLatch saved = new CountDownLatch(1);
      SharedPreferences.OnSharedPreferenceChangeListener saveListener = (preferences, key) -> {
        if ("pref_recent_emoji2".equals(key)) saved.countDown();
      };
      prefs.registerOnSharedPreferenceChangeListener(saveListener);
      try {
        model.onCodePointSelected("📱");
        assertThat(saved.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(new RecentEmojiPageModel(isolated).getEmoji()).containsExactly("📱", "🚀", "😀");
      } finally {
        prefs.unregisterOnSharedPreferenceChangeListener(saveListener);
      }
    } finally {
      target.deleteSharedPreferences(name);
    }
  }

  @Test
  public void persistedDocumentReadsUnknownFieldsAndKeepsCompactSchema() throws Exception {
    String persisted = "{\"l\":[{\"r\":42,\"legacy\":true}],\"future\":\"ignored\"}";
    NetworkFailureList document = JsonUtils.fromJson(persisted, NetworkFailureList.class);

    assertThat(document.getList()).containsExactly(new NetworkFailure(42L));
    assertThat(JsonUtils.toJson(document)).isEqualTo("{\"l\":[{\"r\":42}]}");
  }

  @Test
  public void unicodeCollectionRoundTripsInInsertionOrder() throws Exception {
    String persisted = "[\"😀\",\"🚀\",\"📱\"]";
    LinkedHashSet<String> values = JsonUtils.getMapper().readValue(persisted, TypeFactory.defaultInstance()
            .constructCollectionType(LinkedHashSet.class, String.class));

    assertThat(values).containsExactly("😀", "🚀", "📱");
    assertThat(JsonUtils.toJson(values)).isEqualTo(persisted);
  }

  @Test
  public void inputStreamReaderReadsUtf8AndUnknownFields() throws Exception {
    String persisted = "{\"l\":[{\"r\":42}],\"future\":\"Привет 😀\"}";
    try (InputStreamReader reader = new InputStreamReader(
            new ByteArrayInputStream(persisted.getBytes(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8)) {
      NetworkFailureList document = JsonUtils.fromJson(reader, NetworkFailureList.class);
      assertThat(document.getList()).containsExactly(new NetworkFailure(42L));
    }

    String unicode = "[\"Привет 😀\"]";
    try (InputStreamReader reader = new InputStreamReader(
            new ByteArrayInputStream(unicode.getBytes(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8)) {
      assertThat(JsonUtils.fromJson(reader, String[].class)).containsExactly("Привет 😀");
    }
  }

  @Test
  public void malformedJsonFailsForStringAndReader() throws Exception {
    String malformed = "{\"l\":[{\"r\":42}";
    try {
      JsonUtils.fromJson(malformed, NetworkFailureList.class);
      fail("Malformed JSON must throw IOException");
    } catch (IOException expected) {
      assertThat(expected).isNotNull();
    }

    try (InputStreamReader reader = new InputStreamReader(
            new ByteArrayInputStream(malformed.getBytes(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8)) {
      try {
        JsonUtils.fromJson(reader, NetworkFailureList.class);
        fail("Malformed JSON from reader must throw IOException");
      } catch (IOException expected) {
        assertThat(expected).isNotNull();
      }
    }
  }

  @Test
  public void jacksonIdentityGoldenRetainsBytesAndLegacyProperties() throws Exception {
    String key = "BQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    String item = "{\"r\":7,\"k\":\"" + key + "\"}";
    String golden = "{\"list\":[" + item + "],\"m\":[" + item + "]}";
    IdentityKeyMismatchList restored = JsonUtils.fromJson(golden, IdentityKeyMismatchList.class);
    byte[] expected = new byte[33];
    expected[0] = 5;
    assertThat(restored.getList()).hasSize(1);
    assertThat(restored.getList().get(0).getIdentityKey().serialize()).isEqualTo(expected);
    assertThat(JsonUtils.getMapper().readTree(JsonUtils.toJson(restored)))
            .isEqualTo(JsonUtils.getMapper().readTree(golden));
  }

}
