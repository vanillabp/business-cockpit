package io.vanillabp.cockpit.extension.test.support;

import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import io.vanillabp.cockpit.extension.test.support.WhatVanillaBpLogged.Line;

/** The half of {@link WhatVanillaBpLogged} which knows the log manager of Quarkus. */
final class QuarkusLines extends Handler {

  private final Consumer<Line> reader;

  private QuarkusLines(
      final Consumer<Line> reader) {

    this.reader = reader;

  }

  static Runnable sendTo(
      final Consumer<Line> reader) {

    final var logger = Logger.getLogger(WhatVanillaBpLogged.VANILLABP);
    final var lines = new QuarkusLines(reader);
    lines.setLevel(Level.ALL);
    logger.addHandler(lines);
    return () -> logger.removeHandler(lines);

  }

  @Override
  public void publish(
      final LogRecord event) {

    reader
        .accept(
            new Line(
                event.getLoggerName(), event.getLevel().intValue() >= Level.INFO.intValue(), formatted(event)));

  }

  /** SLF4J hands over a finished text, JBoss Logging one with its values beside it. */
  private static String formatted(
      final LogRecord event) {

    return event.getParameters() == null
        ? event.getMessage()
        : "%s %s".formatted(event.getMessage(), java.util.Arrays.toString(event.getParameters()));

  }

  @Override
  public void flush() {
    // nothing is buffered
  }

  @Override
  public void close() {
    // nothing is open
  }

}
