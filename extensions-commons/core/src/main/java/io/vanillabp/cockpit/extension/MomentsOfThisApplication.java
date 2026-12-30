package io.vanillabp.cockpit.extension;

import java.time.Instant;
import java.time.InstantSource;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The one source of the times this application reports with. The cockpit sorts the history by them,
 * and the outbox promises no order, so the times themselves have to say which call came first.
 * <p>
 * Two calls in one transaction are often only microseconds apart. So a time counts microseconds, it
 * is never given twice, and it never goes back, also where the clock of the machine is set back. A
 * clock which was set back a lot makes the times advance by a microsecond per call until it has
 * caught up.
 */
final class MomentsOfThisApplication {

  private final InstantSource clock;

  /** The latest time given out, in microseconds since 1970. */
  private final AtomicLong latest = new AtomicLong();

  /** Counts by the clock of the machine. */
  MomentsOfThisApplication() {

    this(InstantSource.system());

  }

  /**
   * Counts by another clock, which is what a test hands in.
   *
   * @param clock The clock
   */
  MomentsOfThisApplication(
      final InstantSource clock) {

    this.clock = clock;

  }

  /**
   * The time of something which happens right now.
   *
   * @return A time later than every one given out before
   */
  OffsetDateTime next() {

    final var now = microsOf(clock.instant());
    return momentOf(latest.updateAndGet(last -> Math.max(last + 1, now)));

  }

  /**
   * The time of an event a BPMS half reports, fitted in between the calls of the application.
   * <p>
   * Some engines tell the time of an event in milliseconds. Such a time can lie before a call the
   * application made earlier in the same millisecond, and the end of a case would be shown before the
   * sentence its last task added. So a time from the millisecond which was given out last moves behind
   * the last one, by less than a millisecond. Any other time stays: an older one is about something
   * which was found out later, and the cockpit weighs the reports by it.
   *
   * @param reported When the event happened, or <code>null</code> where the half does not say
   * @return The time to report the event with, in microseconds
   */
  OffsetDateTime of(
      final OffsetDateTime reported) {

    if (reported == null) {
      return next();
    }
    final var micros = microsOf(reported.toInstant());
    final var now = microsOf(clock.instant());
    final var fitted = new long[1];
    latest.updateAndGet(last -> {
      final var inTheLatestMillisecond = Math.floorDiv(micros, 1_000L) == Math.floorDiv(last, 1_000L);
      fitted[0] = inTheLatestMillisecond ? Math.max(last + 1, micros) : micros;
      // a time ahead of this clock comes from another one, and must not pull the next calls along
      return fitted[0] <= Math.max(now, last + 1) ? Math.max(last, fitted[0]) : last;
    });
    return momentOf(fitted[0]).withOffsetSameInstant(reported.getOffset());

  }

  private static long microsOf(
      final Instant instant) {

    return ChronoUnit.MICROS.between(Instant.EPOCH, instant);

  }

  private static OffsetDateTime momentOf(
      final long micros) {

    return Instant.EPOCH.plus(micros, ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);

  }

}
