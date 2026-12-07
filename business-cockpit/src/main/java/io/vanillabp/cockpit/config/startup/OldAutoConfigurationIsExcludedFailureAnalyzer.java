package io.vanillabp.cockpit.config.startup;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns an old name in {@code spring.autoconfigure.exclude} into Spring Boot's "APPLICATION FAILED
 * TO START" report, the same way {@link RemovedPropertyIsSetFailureAnalyzer} does it for a removed
 * key.
 * <p>
 * Registered in {@code META-INF/spring.factories}, which is where Spring Boot looks for failure
 * analyzers.
 */
public class OldAutoConfigurationIsExcludedFailureAnalyzer extends AbstractFailureAnalyzer<OldAutoConfigurationIsExcludedException> {

  /**
   * Creates the analyzer. Spring Boot creates it from {@code META-INF/spring.factories}.
   */
  public OldAutoConfigurationIsExcludedFailureAnalyzer() {
  }

  @Override
  protected FailureAnalysis analyze(
      final Throwable rootFailure,
      final OldAutoConfigurationIsExcludedException cause) {

    return new FailureAnalysis(
        cause.describeWhatIsWrong(), cause.describeWhatToDo(), cause);

  }

}
