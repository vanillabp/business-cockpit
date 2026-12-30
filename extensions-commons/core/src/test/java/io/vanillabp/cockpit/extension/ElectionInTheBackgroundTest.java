package io.vanillabp.cockpit.extension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vanillabp.cockpit.extension.ElectionInTheBackground.Question;
import io.vanillabp.integration.spi.observability.DebugTrail;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the log says when a question to the election gets no answer: an adapter which never returns,
 * and an application which stops.
 */
@ExtendWith(SuppressOutputExtension.class)
public class ElectionInTheBackgroundTest {

  private static final Question QUESTION = new Question("module", "Main", "aggregate-1");

  private final MovedClock clock = new MovedClock();

  private final CountDownLatch asked = new CountDownLatch(1);

  private final CountDownLatch theBpmsAnswers = new CountDownLatch(1);

  /** An adapter which waits for its BPMS without a time limit. */
  private final ElectionInTheBackground election = new ElectionInTheBackground(() -> (
      module,
      process,
      aggregate) -> {
    asked.countDown();
    try {
      theBpmsAnswers.await();
    } catch (final InterruptedException e) {
      throw new IllegalStateException(e);
    }
    return "c8";
  }, UnaryOperator.identity(), clock);

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();

  private final Logger logger = (Logger) LoggerFactory.getLogger(ElectionInTheBackground.class);

  private final Logger trail = (Logger) LoggerFactory.getLogger(DebugTrail.LOGGER_NAME);

  @BeforeEach
  public void readTheLog() {

    trail.setLevel(Level.DEBUG);
    trail.addAppender(log);
    logger.setLevel(Level.DEBUG);
    log.start();
    logger.addAppender(log);

  }

  @AfterEach
  public void stop() {

    election.stop();
    logger.detachAppender(log);
    logger.setLevel(null);
    trail.detachAppender(log);
    trail.setLevel(null);

  }

  @Test
  @DisplayName("A question which is open for longer than the window gets one warning, however often somebody looks")
  public void anElectionWhichDoesNotReturnIsSaidOnce() throws Exception {

    election.answerTo(QUESTION);
    assertTrue(asked.await(10, TimeUnit.SECONDS));

    clock.moveBy(Duration.ofMinutes(10).minusSeconds(1));
    election.answerTo(QUESTION);
    assertEquals(List.of(), warnings(), "it is too early for a warning");

    clock.moveBy(Duration.ofSeconds(1));
    for (var look = 0; look < 3; ++look) {
      assertTrue(election.answerTo(QUESTION).isEmpty());
    }

    assertEquals(1, warnings().size(), warnings().toString());
    assertTrue(warnings().getFirst().contains("aggregate 'aggregate-1' of 'module/Main'"), warnings().getFirst());
    assertTrue(warnings().getFirst().contains("has not returned"), warnings().getFirst());

    // the answer still counts when it comes at last
    theBpmsAnswers.countDown();
    final var later = Instant.now().plusSeconds(10);
    while (election.answerTo(QUESTION).isEmpty()) {
      assertTrue(Instant.now().isBefore(later), "the late answer was lost");
      Thread.sleep(5);
    }

  }

  @Test
  @DisplayName("A question after the stop is refused because the application stops, and not because of too many questions")
  public void aQuestionAfterTheStopSaysThatTheApplicationStops() {

    election.stop();

    assertTrue(election.answerTo(QUESTION).isEmpty());

    final var messages = refusals();
    assertEquals(1, messages.size(), messages.toString());
    assertTrue(messages.getFirst().contains("the application stops"), messages.getFirst());

  }

  @Test
  @DisplayName("A question is refused while too many wait, and the log says so")
  public void aQuestionTooManyIsRefused() {

    // four are asked and a thousand wait
    for (var number = 0; number < 1_005; ++number) {
      election.answerTo(new Question("module", "Main", "aggregate-"
          + number));
    }

    final var messages = refusals();
    assertEquals(1, messages.size(), messages.toString());
    assertTrue(messages.getFirst().contains("too many workflows are looked up already"), messages.getFirst());

  }

  /** The four questions which were taken write lines of their own, on their threads. */
  private List<String> refusals() {

    return List
        .copyOf(log.list)
        .stream()
        .map(ILoggingEvent::getFormattedMessage)
        .filter(message -> message.startsWith("CHANGE_NOT_RESOLVED_YET"))
        .toList();

  }

  private List<String> warnings() {

    return log.list
        .stream()
        .filter(event -> event.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();

  }

  private static final class MovedClock extends Clock {

    private volatile Instant now = Instant.now();

    private void moveBy(
        final Duration duration) {

      now = now.plus(duration);

    }

    @Override
    public Instant instant() {

      return now;

    }

    @Override
    public ZoneId getZone() {

      return ZoneOffset.UTC;

    }

    @Override
    public Clock withZone(
        final ZoneId zone) {

      return this;

    }

  }

}
