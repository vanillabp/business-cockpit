package io.vanillabp.cockpit.config.startup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.logging.LoggingSystem;

import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Up to 0.4.x the cockpit injected a {@link Logger} into every field or parameter of that type, and
 * the cockpit no longer does. An application which still asks for one has to learn at the start what
 * to write instead.
 * <p>
 * Each test starts a real Spring Boot application, which finds the analyzers in
 * {@code META-INF/spring.factories} the way a cockpit does, and reads the report Spring Boot logs.
 * The application's only bean is the class below which asks for the bean. The classes carry no
 * {@code @Component}, so the component scan of other tests in this package does not pick them up.
 */
@ExtendWith(SuppressOutputExtension.class)
class AnInjectedLoggerIsExplainedTest {

  private static final String OUR_DESCRIPTION = "Up to 0.4.x, the Business Cockpit had a bean which handed a "
      + "logger to every field or parameter of this type. The cockpit no longer has it.";

  /** Asks for the logger at a field, the way most code written for 0.4.x did. */
  static class AsksForALoggerAtAField {

    @Autowired
    Logger logger;

  }

  /** Asks for the logger at a parameter of its constructor. */
  static class AsksForALoggerInItsConstructor {

    AsksForALoggerInItsConstructor(
        final Logger logger) {
    }

  }

  /** Asks for a bean of another type which is missing as well. */
  static class AsksForAClock {

    @Autowired
    Clock clock;

  }

  @Test
  void aLoggerAtAFieldIsExplainedStepByStep(
      final CapturedOutput output) {

    start(AsksForALoggerAtAField.class);

    final var report = output.getAllOfThisTest();
    assertThat(report)
        .contains("APPLICATION FAILED TO START")
        .contains("Field logger in "
            + AsksForALoggerAtAField.class.getName()
            + " asks for a bean of type 'org.slf4j.Logger', and there is none.")
        .contains(OUR_DESCRIPTION)
        .contains("1. Remove the field or parameter of type 'Logger' named above, and its @Autowired.")
        .contains("annotate the class with Lombok's @Slf4j")
        .contains("private static final Logger logger = LoggerFactory.getLogger(AsksForALoggerAtAField.class);")
        .contains("The section \"The cockpit no longer injects a `Logger`\" of the Business Cockpit's UPGRADE.md")
        // Spring Boot's own report on a missing bean is not shown in addition
        .doesNotContain("Consider defining a bean of type 'org.slf4j.Logger'");

  }

  @Test
  void aLoggerInAConstructorNamesTheParameter(
      final CapturedOutput output) {

    start(AsksForALoggerInItsConstructor.class);

    assertThat(output.getAllOfThisTest())
        .contains("Parameter 0 of constructor in "
            + AsksForALoggerInItsConstructor.class.getName()
            + " asks for a bean of type 'org.slf4j.Logger'")
        .contains("LoggerFactory.getLogger(AsksForALoggerInItsConstructor.class);");

  }

  @Test
  void anyOtherMissingBeanKeepsTheReportOfSpringBoot(
      final CapturedOutput output) {

    start(AsksForAClock.class);

    assertThat(output.getAllOfThisTest())
        .contains("APPLICATION FAILED TO START")
        .contains("required a bean of type 'java.time.Clock' that could not be found.")
        .contains("Consider defining a bean of type 'java.time.Clock' in your configuration.")
        .doesNotContain(OUR_DESCRIPTION);

  }

  private static void start(
      final Class<?> theOnlyBean) {

    final var application = new SpringApplication(theOnlyBean);
    application.setWebApplicationType(WebApplicationType.NONE);
    application.setRegisterShutdownHook(false);
    // A Spring Boot application configures logback anew when it starts. In a test JVM that would
    // send the log of every later test class past the output capture which those tests read.
    final var before = System.getProperty(LoggingSystem.SYSTEM_PROPERTY);
    System.setProperty(LoggingSystem.SYSTEM_PROPERTY, LoggingSystem.NONE);
    try {
      assertThatThrownBy(() -> application.run());
    } finally {
      if (before == null) {
        System.clearProperty(LoggingSystem.SYSTEM_PROPERTY);
      } else {
        System.setProperty(LoggingSystem.SYSTEM_PROPERTY, before);
      }
    }

  }

}
