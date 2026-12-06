package io.vanillabp.cockpit.config.startup;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a time which is no ISO-8601 duration into Spring Boot's "APPLICATION FAILED TO START"
 * report, the same way {@link CockpitIsNotConfiguredFailureAnalyzer} does it for a missing value.
 * <p>
 * Registered in {@code META-INF/spring.factories}, which is where Spring Boot looks for failure
 * analyzers.
 */
public class TimeIsNoIsoDurationFailureAnalyzer extends AbstractFailureAnalyzer<TimeIsNoIsoDurationException> {

  /**
   * Creates the analyzer. Spring Boot creates it from {@code META-INF/spring.factories}.
   */
  public TimeIsNoIsoDurationFailureAnalyzer() {
  }

  @Override
  protected FailureAnalysis analyze(
      final Throwable rootFailure,
      final TimeIsNoIsoDurationException cause) {

    return new FailureAnalysis(
        cause.describeWhatIsWrong(), cause.describeWhatToDo(), cause);

  }

}
