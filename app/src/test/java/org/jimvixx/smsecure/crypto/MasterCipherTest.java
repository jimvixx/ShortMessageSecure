package org.jimvixx.smsecure.crypto;

import org.jimvixx.smsecure.BaseUnitTest;
import org.jimvixx.smsecure.logging.Log;
import org.jimvixx.smsecure.util.Hex;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.whispersystems.libsignal.InvalidMessageException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mockStatic;

public class MasterCipherTest extends BaseUnitTest {

  // Fixed legacy IV + AES-CBC ciphertext + HMAC-SHA1, using the BaseUnitTest keys.
  private static final String LEGACY_ENVELOPE =
          "000102030405060708090a0b0c0d0e0fa11df0dab5dfdffb952661cbc305abc9" +
          "496c62f023ceadb6676d87f24f1fb211717bc15091a1edf924557d257354b97f28f09418";
  private static final byte[] LEGACY_PLAINTEXT = "legacy ciphertext".getBytes(StandardCharsets.US_ASCII);

  @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

  private MasterCipher masterCipher;
  private MockedStatic<Log> log;

  @Before
  @Override
  public void setUp() throws Exception {
    super.setUp();
    masterCipher = new MasterCipher(masterSecret);
    log = mockStatic(Log.class);
  }

  @After
  public void tearDown() {
    if (log != null) log.close();
  }

  @Test
  public void testEncryptBytesWithZeroBody() throws Exception {
    try {
      masterCipher.decryptBytes(new byte[]{});
      fail("Expected InvalidMessageException to be thrown");
    } catch (InvalidMessageException expected) {
      // success
    }
  }

  @Test
  public void acceptsCorrectMac() {
    String content = "authenticated body";
    assertTrue(masterCipher.verifyMacFor(content, masterCipher.getMacFor(content)));
  }

  @Test
  public void rejectsChangedMacBytes() {
    String content = "authenticated body";
    byte[] mac = masterCipher.getMacFor(content);
    for (int index : new int[]{0, mac.length / 2, mac.length - 1}) {
      byte[] modified = mac.clone();
      modified[index] ^= 1;
      assertFalse("MAC byte " + index, masterCipher.verifyMacFor(content, modified));
    }
  }

  @Test
  public void rejectsWrongMacLengths() {
    String content = "authenticated body";
    byte[] mac = masterCipher.getMacFor(content);
    for (int length : new int[]{0, mac.length - 1, mac.length + 1}) {
      assertFalse("MAC length " + length,
                  masterCipher.verifyMacFor(content, Arrays.copyOf(mac, length)));
    }
  }

  @Test
  public void decryptsLegacyEnvelope() throws Exception {
    assertArrayEquals(LEGACY_PLAINTEXT, masterCipher.decryptBytes(Hex.fromStringCondensed(LEGACY_ENVELOPE)));
  }

  @Test
  public void readsLegacyTextEnvelopeAndMapsMalformedBase64() throws Exception {
    String stored = "AAECAwQFBgcICQoLDA0OD6Ed8Nq139/7lSZhy8MFq8lJbGLwI86ttmdth/JPH7IRcXvBUJGh7fkkVX0lc1S5fyjwlBg=";
    assertEquals("legacy ciphertext", masterCipher.decryptBody(" \t" + stored.substring(0, 4)
            + "\r\n" + stored.substring(4)));
    InvalidMessageException invalid = assertThrows(InvalidMessageException.class,
            () -> masterCipher.decryptBody(stored + "A"));
    assertTrue(invalid.getCause() instanceof IOException);
  }

  @Test
  public void rejectsChangedMacInLegacyEnvelope() throws Exception {
    byte[] envelope = Hex.fromStringCondensed(LEGACY_ENVELOPE);
    for (int index : new int[]{envelope.length - 20, envelope.length - 10, envelope.length - 1}) {
      byte[] modified = envelope.clone();
      modified[index] ^= 1;
      assertThrows(InvalidMessageException.class, () -> masterCipher.decryptBytes(modified));
    }
  }

  @Test
  public void rejectsCorruptedCiphertext() throws Exception {
    byte[] envelope = Hex.fromStringCondensed(LEGACY_ENVELOPE);
    envelope[16] ^= 1;
    assertThrows(InvalidMessageException.class, () -> masterCipher.decryptBytes(envelope));
  }

  @Test
  public void readsLegacyEncryptedPart() throws Exception {
    assertArrayEquals(LEGACY_PLAINTEXT, readEncryptedPart(Hex.fromStringCondensed(LEGACY_ENVELOPE)));
  }

  @Test
  public void rejectsChangedMacInLegacyPart() throws Exception {
    byte[] envelope = Hex.fromStringCondensed(LEGACY_ENVELOPE);
    for (int index : new int[]{envelope.length - 20, envelope.length - 10, envelope.length - 1}) {
      byte[] modified = envelope.clone();
      modified[index] ^= 1;
      IOException failure = assertThrows(IOException.class, () -> readEncryptedPart(modified));
      assertTrue(failure.getMessage().startsWith("MAC doesn't match!"));
    }
  }

  private byte[] readEncryptedPart(byte[] encrypted) throws IOException {
    File file = temporaryFolder.newFile();
    Files.write(file.toPath(), encrypted);
    try (DecryptingPartInputStream stream = new DecryptingPartInputStream(file, masterSecret)) {
      ByteArrayOutputStream plaintext = new ByteArrayOutputStream();
      byte[] buffer = new byte[64];
      int count;
      while ((count = stream.read(buffer)) != -1) {
        plaintext.write(buffer, 0, count);
      }
      return plaintext.toByteArray();
    }
  }
}
