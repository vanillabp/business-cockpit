package io.vanillabp.cockpit.config.startup;

/**
 * Raised while the application context is still being prepared, when the shell of the user interface
 * is named under both names of its key, with two different values. It carries the description and the
 * remedy as plain text, so {@link SpaDefaultFileContradictsItselfFailureAnalyzer} can show them as
 * Spring Boot's failure report instead of a stack trace.
 */
public class SpaDefaultFileContradictsItselfException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private static final String WHAT_TO_DO = "Keep '"
      + CockpitConfiguration.SPA_DEFAULT_FILE
      + "' with the value you mean, and remove '"
      + CockpitConfiguration.SPA_DEFAULT_FILE_OF_1_0
      + "'.";

  /**
   * Both keys with their values, for the description of the failure report.
   */
  private final String whatIsWrong;

  SpaDefaultFileContradictsItselfException(
      final SpaDefaultFile.Contradiction contradiction) {

    super(whatIsWrong(contradiction)
        + "\n\n"
        + WHAT_TO_DO);
    this.whatIsWrong = whatIsWrong(contradiction);

  }

  private static String whatIsWrong(
      final SpaDefaultFile.Contradiction contradiction) {

    return """
        The shell of the user interface is configured twice, with different values:

          %s: %s
          %s: %s

        The second key is the name of the first one in version 1.0.""".formatted(
        CockpitConfiguration.SPA_DEFAULT_FILE,
        contradiction.value(),
        CockpitConfiguration.SPA_DEFAULT_FILE_OF_1_0,
        contradiction.valueOfTheOldKey());

  }

  String describeWhatIsWrong() {
    return whatIsWrong;
  }

  String describeWhatToDo() {
    return WHAT_TO_DO;
  }

}
