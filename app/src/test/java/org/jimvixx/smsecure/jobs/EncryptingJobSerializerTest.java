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

package org.jimvixx.smsecure.jobs;

import android.content.Context;
import org.jimvixx.smsecure.jobs.persistence.EncryptingJobSerializer;
import org.junit.Test;
import org.whispersystems.jobqueue.Job;
import org.whispersystems.jobqueue.persistence.JavaJobSerializer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;

public class EncryptingJobSerializerTest {
  private static final String GENERATE_KEYS = "SMSecureJob:AAAAAQANZ2VuZXJhdGVfa2V5cw==";

  private final Context context = mock(Context.class);
  private final EncryptingJobSerializer serializer = new EncryptingJobSerializer(context);

  @Test public void stableEnvelopeMatchesKnownBytesAndReadsAsciiWhitespace() throws Exception {
    assertEquals(GENERATE_KEYS, serializer.serialize(new GenerateKeysJob(context)));
    for (String stored : new String[]{GENERATE_KEYS, "SMSecureJob: \tAAAAAQAN\r\nZ2VuZXJhdGVfa2V5cw= ="}) {
      assertTrue(serializer.deserialize(null, false, stored) instanceof GenerateKeysJob);
    }
  }

  @Test public void readsHistoricalJavaFixtureWithWhitespaceAndMigratesToStableEnvelope() throws Exception {
    try (InputStream fixture = getClass().getResourceAsStream("/jobs/sms-send-before-recovery.ser")) {
      assertNotNull(fixture);
      String legacy = Base64.getMimeEncoder(64, " \t\r\n".getBytes(StandardCharsets.US_ASCII))
              .encodeToString(fixture.readAllBytes());
      SmsSendJob restored = (SmsSendJob) serializer.deserialize(null, false, legacy);
      assertEquals(42, restored.messageId);
      assertEquals("attempt", restored.sendAttemptId);
      assertEquals(0, restored.mappingGeneration);
      assertEquals("group", restored.getGroupId());
      assertEquals("SMSecureJob:AAAAAQAIc21zX3NlbmQAAAAAAAAAKgEABWdyb3VwAQAHYXR0ZW1wdA==",
              serializer.serialize(restored));
    }
  }

  @Test public void legacyWriterPreservesPaddedUnwrappedJavaSerialization() throws Exception {
    Job job = new GenerateKeysJob(context);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ObjectOutputStream stream = new ObjectOutputStream(bytes)) {
      stream.writeObject(job);
    }
    String expected = Base64.getMimeEncoder(Integer.MAX_VALUE, new byte[0]).encodeToString(bytes.toByteArray());
    assertEquals(expected, new JavaJobSerializer().serialize(job));
    Job restored = serializer.deserialize(null, false, expected);
    assertEquals(GENERATE_KEYS, serializer.serialize(restored));
  }

  @Test public void malformedAndNonJobLegacyRecordsFailWithCheckedErrors() {
    for (String malformed : new String[]{"!!!", "A", "Zg=", "Zg==AA", "Zg\f=="}) {
      IOException stable = assertThrows(IOException.class,
              () -> serializer.deserialize(null, false, "SMSecureJob:" + malformed));
      assertEquals("Invalid job encoding", stable.getMessage());
      IOException legacy = assertThrows(IOException.class, () -> serializer.deserialize(null, false, malformed));
      assertEquals("Invalid legacy job encoding", legacy.getMessage());
    }
    IOException nonJob = assertThrows(IOException.class,
            () -> serializer.deserialize(null, false, "rO0ABXQACW5vdCBhIGpvYg=="));
    assertEquals("Invalid legacy job type", nonJob.getMessage());
  }
}
