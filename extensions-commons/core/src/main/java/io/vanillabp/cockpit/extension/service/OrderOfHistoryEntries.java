package io.vanillabp.cockpit.extension.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Gives each entry of the history its time and its id, so that the cockpit shows the entries in the
 * order of the calls.
 * <p>
 * The outbox promises no order, so the entries say themselves which one came first. Two calls in one
 * transaction are often only microseconds apart, and the clock may be set back between them. So the
 * time counted here never stands still and never goes back within one application. The cockpit stores
 * a time in milliseconds and sorts entries of the same millisecond by their id. That is why the id
 * starts with the same number.
 */
final class OrderOfHistoryEntries {

  private static final AtomicLong LATEST = new AtomicLong();

  private OrderOfHistoryEntries() {
  }

  /**
   * The place of one entry.
   *
   * @param eventId The id of the entry, unique over all instances of the application
   * @param timestamp When the entry was added
   */
  record Place(
               String eventId,
               OffsetDateTime timestamp) {
  }

  /**
   * The place after every entry of this application so far.
   *
   * @return A new id and its time
   */
  static Place next() {

    final var now = ChronoUnit.MICROS.between(Instant.EPOCH, Instant.now());
    final var micros = LATEST.updateAndGet(latest -> Math.max(latest + 1, now));
    return new Place(
        "%016d-%s".formatted(micros, UUID.randomUUID()), Instant.EPOCH
            .plus(micros, ChronoUnit.MICROS)
            .atOffset(ZoneOffset.UTC));

  }

}
