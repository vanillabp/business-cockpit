package io.vanillabp.cockpit.extension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/** The times of reports and of entries of the history, with a clock the test sets. */
@ExtendWith(SuppressOutputExtension.class)
public class MomentsOfThisApplicationTest {

  private Instant now = Instant.parse("2026-12-01T08:00:00.123456Z");

  private final MomentsOfThisApplication moments = new MomentsOfThisApplication(() -> now);

  private static OffsetDateTime at(
      final String time) {

    return OffsetDateTime.parse("2026-12-01T%sZ".formatted(time));

  }

  @Test
  @DisplayName("A time is never given twice and never goes back")
  public void timesGrow() {

    assertEquals(at("08:00:00.123456"), moments.next());
    assertEquals(at("08:00:00.123457"), moments.next(), "the clock stands still");
    now = now.minusSeconds(60);
    assertEquals(at("08:00:00.123458"), moments.next(), "the clock was set back");
    now = now.plusSeconds(120);
    assertEquals(at("08:01:00.123456"), moments.next());

  }

  @Test
  @DisplayName("Many threads never get the same time")
  public void threadsGetTimesOfTheirOwn() {

    final var given = new ConcurrentSkipListSet<OffsetDateTime>();

    IntStream.range(0, 10_000).parallel().forEach(call -> given.add(moments.next()));

    assertEquals(10_000, given.size());

  }

  /** An engine tells the end of a case in milliseconds, after its last task added an entry. */
  @Test
  @DisplayName("An event told in milliseconds comes after a call of the same millisecond")
  public void anEventInMilliseconds() {

    moments.next();

    assertEquals(at("08:00:00.123457"), moments.of(at("08:00:00.123")));
    assertEquals(at("08:00:00.123458"), moments.next());

  }

  @Test
  @DisplayName("An event with an exact time keeps it, and the next call comes after it")
  public void anEventWithAnExactTime() {

    assertEquals(at("08:00:00.123400"), moments.of(at("08:00:00.123400789")));
    now = Instant.parse("2026-12-01T08:00:00.123400Z");
    assertEquals(at("08:00:00.123401"), moments.next());

  }

  @Test
  @DisplayName("An event of an earlier millisecond stays there, because the cockpit weighs reports by their time")
  public void anOlderEvent() {

    moments.next();

    assertEquals(at("07:00:00.500"), moments.of(at("07:00:00.500")));
    assertEquals(at("08:00:00.123457"), moments.next());

  }

  @Test
  @DisplayName("An event of a clock which is ahead does not pull the next calls along")
  public void anEventOfAnotherClock() {

    assertEquals(at("09:00:00.500"), moments.of(at("09:00:00.500")));
    assertEquals(at("08:00:00.123456"), moments.next());

  }

  @Test
  @DisplayName("An event without a time happens now")
  public void anEventWithoutATime() {

    final var before = moments.next();

    assertTrue(moments.of(null).isAfter(before));

  }

}
