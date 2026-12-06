package io.vanillabp.cockpit.config.startup;

import java.util.List;

/**
 * Raised while the application context is still being prepared, when a key which holds a time is
 * no ISO-8601 duration. It carries the description and the remedy as plain text, so
 * {@link TimeIsNoIsoDurationFailureAnalyzer} can show them as Spring Boot's failure report instead
 * of a stack trace.
 * <p>
 * Such a value stops the start. Spring Boot would read <code>1500</code> as milliseconds and
 * <code>5s</code> as five seconds without a word, and a workflow module on Quarkus reads the
 * same text differently.
 */
public class TimeIsNoIsoDurationException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private static final String WHAT_TO_DO = "Write each value as an ISO-8601 duration, for example "
      + "'PT30S' for thirty seconds, 'PT1H' for one hour or 'P7D' for seven days, or leave the key "
      + "out to use its default. The wiki page Configuration lists every key with its default.";

  /**
   * Which values cannot be used and why, for the description of the failure report.
   */
  private final String whatIsWrong;

  TimeIsNoIsoDurationException(
      final List<String> wrong) {

    super(whatIsWrong(wrong)
        + "\n\n"
        + WHAT_TO_DO);
    this.whatIsWrong = whatIsWrong(wrong);

  }

  private static String whatIsWrong(
      final List<String> wrong) {

    return "The Business Cockpit accepts only ISO-8601 durations for the keys which hold a time:\n\n  - "
        + String.join("\n  - ", wrong);

  }

  String describeWhatIsWrong() {
    return whatIsWrong;
  }

  String describeWhatToDo() {
    return WHAT_TO_DO;
  }

}
