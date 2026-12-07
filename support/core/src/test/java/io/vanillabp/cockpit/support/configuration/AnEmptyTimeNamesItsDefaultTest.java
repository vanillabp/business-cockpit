package io.vanillabp.cockpit.support.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The message about an empty value names the default a key keeps when it is removed. The words are
 * the same in all copies of {@link IsoDuration}, so these tests are the same in each of them.
 */
@ExtendWith(SuppressOutputExtension.class)
class AnEmptyTimeNamesItsDefaultTest {

  @Test
  void anEmptyValueNamesTheDefault() {

    assertEquals(
        Optional.of(
            "'a.timeout' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT10S'."),
        IsoDuration.whatIsWrongWith("a.timeout", "", IsoDuration.Lowest.ONE_MILLISECOND, Duration.ofSeconds(10)));
    assertEquals(
        Optional.of(
            "'a.timeout' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT1.5S'."),
        IsoDuration.whatIsWrongWith("a.timeout", "   ", IsoDuration.Lowest.ONE_MILLISECOND, Duration.ofMillis(1500)));

  }

  @Test
  void aKeyWithoutAFixedDefaultIsOnlyToldToGo() {

    assertEquals(
        Optional.of("'a.timeout' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key."),
        IsoDuration.whatIsWrongWith("a.timeout", "", IsoDuration.Lowest.ONE_MILLISECOND, null));
    assertEquals(
        IsoDuration.whatIsWrongWith("a.timeout", " ", IsoDuration.Lowest.ONE_MILLISECOND, null),
        IsoDuration.whatIsWrongWith("a.timeout", " ", IsoDuration.Lowest.ONE_MILLISECOND));

  }

  @Test
  void wholeDaysAreWrittenAsDays() {

    assertEquals("P7D", IsoDuration.written(Duration.ofDays(7)));
    assertEquals("P2D", IsoDuration.written(Duration.ofHours(48)));
    assertEquals("PT25H", IsoDuration.written(Duration.ofHours(25)));
    assertEquals("PT1.5S", IsoDuration.written(Duration.ofMillis(1500)));
    assertEquals("PT0S", IsoDuration.written(Duration.ZERO));

  }

}
