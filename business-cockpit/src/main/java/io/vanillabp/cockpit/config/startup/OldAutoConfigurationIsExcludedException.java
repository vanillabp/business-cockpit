package io.vanillabp.cockpit.config.startup;

import java.util.List;

/**
 * Raised while the application context is still being prepared, when
 * {@code spring.autoconfigure.exclude} names a class of the module {@code commons}, which no longer
 * exists. It carries the description and the remedy as plain text, so
 * {@link OldAutoConfigurationIsExcludedFailureAnalyzer} can show them as Spring Boot's failure
 * report instead of a stack trace.
 */
public class OldAutoConfigurationIsExcludedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private static final String WHAT_TO_DO = "Replace each old name in '"
      + OldAutoConfigurationNames.EXCLUDE
      + "' with the new one, for example:\n\n  "
      + OldAutoConfigurationNames.EXCLUDE
      + ": com.phactum.mongodb.changesets.ChangesetAutoConfiguration\n\n"
      + "Remove an entry whose class is gone without a new one. It switched nothing off.";

  /**
   * Which old names are excluded and what became of them, for the description of the failure
   * report.
   */
  private final String whatIsWrong;

  OldAutoConfigurationIsExcludedException(
      final List<String> oldNames) {

    super(whatIsWrong(oldNames)
        + "\n\n"
        + WHAT_TO_DO);
    this.whatIsWrong = whatIsWrong(oldNames);

  }

  private static String whatIsWrong(
      final List<String> oldNames) {

    return "'"
        + OldAutoConfigurationNames.EXCLUDE
        + "' names auto-configurations by a name which no longer exists. Spring Boot ignores "
        + "such an entry, so it switches nothing off:\n\n  "
        + String.join("\n  ", oldNames);

  }

  String describeWhatIsWrong() {
    return whatIsWrong;
  }

  String describeWhatToDo() {
    return WHAT_TO_DO;
  }

}
