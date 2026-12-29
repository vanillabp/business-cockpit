package io.vanillabp.cockpit.gui.api.v1;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.Supplier;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The value a browser recognizes a row by without being told its id. Each entry of a list carries
 * it, and so does the hint that somebody lost the sight of an entity. The hint goes to everybody
 * who may not see the entity, and nobody may learn the id of an entity they may not see.
 *
 * <p>It is a keyed hash, so nobody can test a guessed id. The id of the user is part of it, so two
 * users cannot compare theirs. Its key is derived from the signing key of the login token with a
 * label of its own. All instances of the cockpit share that key, so all of them compute the same
 * value.
 */
final class RowHash {

  private static final String HMAC = "HmacSHA256";

  private static final String LABEL_OF_THE_KEY = "business-cockpit row hash";

  /** 128 bits are enough that two rows never share a value, and they keep the lists small. */
  private static final int LENGTH_IN_BYTES = 16;

  private final Supplier<byte[]> signingKey;

  /**
   * Creates the hash.
   *
   * @param signingKey Gives the signing key of the login token. It is asked for each value, because
   *        a missing key must not stop anything which needs no hash
   */
  RowHash(
      final Supplier<byte[]> signingKey) {

    this.signingKey = signingKey;

  }

  /**
   * The value of one entity for one user.
   *
   * @param userId The id of the user
   * @param kindOfEntity The kind of entity, because a user task and a case may have the same id
   * @param entityId The id of the entity
   * @return The value, in the characters of a URL
   */
  String of(
      final String userId,
      final String kindOfEntity,
      final String entityId) {

    final var keyOfTheHash = hmac(signingKey.get(), LABEL_OF_THE_KEY);
    // the length keeps user 'a' with entity 'bc' apart from user 'ab' with entity 'c'
    final var value = hmac(keyOfTheHash, "%d:%s:%s:%s".formatted(userId.length(), userId, kindOfEntity, entityId));
    return Base64
        .getUrlEncoder()
        .withoutPadding()
        .encodeToString(Arrays.copyOf(value, LENGTH_IN_BYTES));

  }

  private static byte[] hmac(
      final byte[] key,
      final String text) {

    try {
      final var mac = Mac.getInstance(HMAC);
      mac.init(new SecretKeySpec(key, HMAC));
      return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      throw new IllegalStateException("Could not compute the hash of a row", e);
    }

  }

}
