package io.vanillabp.cockpit.extension.test.support;

import java.util.function.Consumer;

import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import io.vanillabp.cockpit.extension.test.support.WhatVanillaBpLogged.Line;

/** The half of {@link WhatVanillaBpLogged} which knows Logback. Quarkus never loads this class. */
final class LogbackLines extends AppenderBase<ILoggingEvent> {

  private final Consumer<Line> reader;

  private LogbackLines(
      final Consumer<Line> reader) {

    this.reader = reader;

  }

  static Runnable sendTo(
      final Consumer<Line> reader) {

    final var logger = (Logger) LoggerFactory.getLogger(WhatVanillaBpLogged.VANILLABP);
    final var levelBefore = logger.getLevel();
    final var lines = new LogbackLines(reader);
    lines.setContext(logger.getLoggerContext());
    lines.start();
    logger.setLevel(Level.DEBUG);
    logger.addAppender(lines);
    return () -> {
      logger.detachAppender(lines);
      logger.setLevel(levelBefore);
      lines.stop();
    };

  }

  @Override
  protected void append(
      final ILoggingEvent event) {

    reader
        .accept(
            new Line(
                event.getLoggerName(), event.getLevel().isGreaterOrEqual(Level.INFO), event.getFormattedMessage()));

  }

}
