package io.vanillabp.cockpit.extension.test.support;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * Reads what VanillaBP and its extensions log while a test runs, with the trail of
 * <code>io.vanillabp.trail</code> switched on. A test of an extension opens it, lets something happen
 * and then compares the steps:
 *
 * <pre>
 * try (var log = WhatVanillaBpLogged.withLogback()) {
 *   ...
 *   assertEquals(List.of("RECEIVED_FROM_BPMS", ...), log.stepsAbout("workflow.aggregate.id=4711"));
 *   assertEquals(List.of(), log.louderThanDebug());
 * }
 * </pre>
 * <p>
 * The loggers get the level they had before once it is closed. On Quarkus the level has to be
 * configured, because a level which is not in the build is switched off for good. Start the test with
 * <code>quarkus.log.category."io.vanillabp".level=DEBUG</code>.
 */
public final class WhatVanillaBpLogged implements AutoCloseable {

  /** The logger above all others of VanillaBP and its extensions. */
  static final String VANILLABP = "io.vanillabp";

  private static final String TRAIL = "io.vanillabp.trail";

  /** The BPMS double is a test tool which writes at INFO on purpose. */
  private static final String BPMS_DOUBLE = "io.vanillabp.bpmsdouble";

  /**
   * One line of the log.
   *
   * @param logger The name of the logger
   * @param louderThanDebug Whether somebody sees the line who switched nothing on
   * @param message The line
   */
  record Line(
              String logger,
              boolean louderThanDebug,
              String message) {
  }

  private final List<Line> lines = new CopyOnWriteArrayList<>();

  private Runnable stopListening = () -> {
  };

  private WhatVanillaBpLogged() {
  }

  /**
   * Listens to Logback, which is what a Spring Boot application and a plain unit test log with.
   *
   * @return What is logged from now on
   */
  public static WhatVanillaBpLogged withLogback() {

    final var log = new WhatVanillaBpLogged();
    log.stopListening = LogbackLines.sendTo(log.lines::add);
    return log;

  }

  /**
   * Listens to the log manager of Quarkus.
   *
   * @return What is logged from now on
   */
  public static WhatVanillaBpLogged onQuarkus() {

    final var log = new WhatVanillaBpLogged();
    log.stopListening = QuarkusLines.sendTo(log.lines::add);
    return log;

  }

  /**
   * The lines of the trail which hold a text, in the order they were written.
   *
   * @param text For example <code>workflow.aggregate.id=4711</code>, so the lines of other workflows
   *          are left out
   * @return The lines
   */
  public List<String> trailAbout(
      final String text) {

    return lines
        .stream()
        .filter(line -> TRAIL.equals(line.logger()))
        .map(Line::message)
        .filter(message -> message.contains(text))
        .toList();

  }

  /**
   * The names of the steps of {@link #trailAbout(String)}.
   *
   * @param text What the lines hold
   * @return The names, in the order the steps were taken
   */
  public List<String> stepsAbout(
      final String text) {

    return trailAbout(text)
        .stream()
        .map(message -> message.substring(0, message.indexOf(':')))
        .toList();

  }

  /**
   * Waits until a step was taken, because an outbox dispatches on a thread of its own.
   *
   * @param step The name of the step
   * @param text What its line holds
   * @throws AssertionError If the step was not taken within thirty seconds
   */
  public void awaitStep(
      final String step,
      final String text) {

    final var giveUpAt = System.nanoTime() + 30_000_000_000L;
    while (!stepsAbout(text).contains(step)) {
      if (System.nanoTime() > giveUpAt) {
        throw new AssertionError("'%s' never came about '%s'. There was: %s".formatted(step, text, trailAbout(text)));
      }
      try {
        Thread.sleep(20);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError("Interrupted while waiting for '%s'".formatted(step), e);
      }
    }

  }

  /**
   * The lines somebody sees who switched nothing on. The BPMS double does not count.
   *
   * @return The lines above DEBUG
   */
  public List<String> louderThanDebug() {

    return messages(Line::louderThanDebug);

  }

  /**
   * The same for one part of VanillaBP. The test of an extension may run with an adapter which has
   * lines of its own.
   *
   * @param loggers What the names of the loggers start with, for example
   *          <code>io.vanillabp.cockpit</code>
   * @return The lines above DEBUG
   */
  public List<String> louderThanDebugFrom(
      final String loggers) {

    return messages(line -> line.louderThanDebug() && line.logger().startsWith(loggers));

  }

  /**
   * Every line of VanillaBP and its extensions, to look for something no line may hold.
   *
   * @return The lines of every level
   */
  public List<String> everything() {

    return messages(line -> true);

  }

  private List<String> messages(
      final Predicate<Line> which) {

    return lines
        .stream()
        .filter(line -> !line.logger().startsWith(BPMS_DOUBLE))
        .filter(which)
        .map(Line::message)
        .toList();

  }

  /** Forgets every line so far. */
  public void forget() {

    lines.clear();

  }

  @Override
  public void close() {

    stopListening.run();

  }

}
