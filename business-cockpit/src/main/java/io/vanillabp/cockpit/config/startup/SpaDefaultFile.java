package io.vanillabp.cockpit.config.startup;

import java.util.Optional;

import org.springframework.core.env.Environment;

/**
 * Where the shell of the single-page application is, read under both names of the key.
 * <p>
 * In cockpit 1.0 the key was {@code application.spa-default-file}, although every key of the cockpit
 * application starts with {@code business-cockpit} (decision 30 in the repository's DECISIONS.md). The
 * old name still works, so an application changes nothing on the upgrade.
 */
public final class SpaDefaultFile {

  private SpaDefaultFile() {
  }

  /**
   * The configured value, under whichever name it was written.
   *
   * @param environment The configuration of the application
   * @return The value, or empty if neither key has one
   */
  public static Optional<String> configuredIn(
      final Environment environment) {

    return CockpitConfiguration
        .valueOf(environment, CockpitConfiguration.SPA_DEFAULT_FILE)
        .or(() -> CockpitConfiguration.valueOf(environment, CockpitConfiguration.SPA_DEFAULT_FILE_OF_1_0))
        .map(String::trim);

  }

  /**
   * The place of the shell.
   *
   * @param environment The configuration of the application
   * @return The place, or empty if the application names none or says that it has none
   */
  public static Optional<String> shellIn(
      final Environment environment) {

    return configuredIn(environment)
        .filter(file -> !CockpitConfiguration.NO_SPA.equalsIgnoreCase(file));

  }

  /**
   * Whether both keys are set and say different things. Then nobody can tell which one is meant.
   *
   * @param environment The configuration of the application
   * @return The two values, or empty if there is no contradiction
   */
  static Optional<Contradiction> contradictionIn(
      final Environment environment) {

    final var value = CockpitConfiguration
        .valueOf(environment, CockpitConfiguration.SPA_DEFAULT_FILE)
        .map(String::trim);
    final var valueOfTheOldKey = CockpitConfiguration
        .valueOf(environment, CockpitConfiguration.SPA_DEFAULT_FILE_OF_1_0)
        .map(String::trim);
    return value.isPresent() && valueOfTheOldKey.isPresent() && !value.equals(valueOfTheOldKey)
        ? Optional.of(new Contradiction(value.get(), valueOfTheOldKey.get()))
        : Optional.empty();

  }

  /**
   * What the two keys say.
   *
   * @param value The value of the key
   * @param valueOfTheOldKey The value of the key under its name of cockpit 1.0
   */
  record Contradiction(String value, String valueOfTheOldKey) {
  }

}
