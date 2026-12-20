package io.vanillabp.cockpit.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;

import com.phactum.mongodb.changesets.ChangesetProperties;

import io.vanillabp.cockpit.config.startup.ChangesetKeyIsSetFailureAnalyzer;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The changeset library reads {@code mongodb.changesets.mode}, and the cockpit hands it the value
 * of its own {@code mongodb.mode} instead. A developer who sets the key of the library has to learn
 * that at the start, and not find out later that the value was never read. That rests on the strict
 * binding of the prefix {@code mongodb} in {@link MongoDbProperties}. A change there, for example
 * a nested field, could let the key through without a word. These tests notice that.
 * <p>
 * The context holds the two auto-configurations which register {@link MongoDbProperties} and hand
 * its mode to the library, the way a cockpit application gets them. No MongoDB is needed, because
 * the binding fails before anything connects.
 */
@ExtendWith(SuppressOutputExtension.class)
class TheKeyOfTheChangesetLibraryEndsTheStartTest {

  /**
   * The part of a cockpit application which binds the keys below {@code mongodb}. It carries no
   * {@code @Configuration}, so the component scan of other tests does not pick it up.
   */
  @ImportAutoConfiguration({
      ConfigurationPropertiesAutoConfiguration.class, BusinessCockpitMongoDbAutoConfiguration.class, ChangesetPropertiesAutoConfiguration.class
  })
  static class TheMongoDbPartOfACockpit {
  }

  private final ApplicationContextRunner cockpit = new ApplicationContextRunner()
      .withConfiguration(AutoConfigurations.of(
          ConfigurationPropertiesAutoConfiguration.class, BusinessCockpitMongoDbAutoConfiguration.class,
          ChangesetPropertiesAutoConfiguration.class));

  /**
   * Relaxed binding accepts more than one spelling of a key, and each one ends the start.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "mongodb.changesets.mode", "mongodb.changesets.MODE"
  })
  void theKeyOfTheLibraryEndsTheStartAndIsNamed(
      final String key) {

    cockpit
        .withPropertyValues(key
            + "=AZURE_COSMOS_MONGO_4_2")
        .run(context -> {
          assertThat(context).hasFailed();
          assertThat(NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()))
              .hasMessageContaining("mongodb.changesets.mode");
        });

  }

  /**
   * A real Spring Boot application, which finds the failure analyzers in
   * {@code META-INF/spring.factories} the way a cockpit does. The report it logs names the key and
   * says which key to set instead, and Spring Boot's own report about an unbound key is not shown.
   */
  @Test
  void theReportSaysToSetMongodbModeInstead(
      final CapturedOutput output) {

    final var application = new SpringApplication(TheMongoDbPartOfACockpit.class);
    application.setWebApplicationType(WebApplicationType.NONE);
    application.setRegisterShutdownHook(false);
    // A Spring Boot application configures logback anew when it starts. In a test JVM that would
    // send the log of every later test class past the output capture which those tests read.
    final var before = System.getProperty(LoggingSystem.SYSTEM_PROPERTY);
    System.setProperty(LoggingSystem.SYSTEM_PROPERTY, LoggingSystem.NONE);
    try {
      assertThatThrownBy(() -> application.run("--mongodb.changesets.mode=AZURE_COSMOS_MONGO_4_2"));
    } finally {
      if (before == null) {
        System.clearProperty(LoggingSystem.SYSTEM_PROPERTY);
      } else {
        System.setProperty(LoggingSystem.SYSTEM_PROPERTY, before);
      }
    }

    assertThat(output.getAllOfThisTest())
        .contains("APPLICATION FAILED TO START")
        .contains("'mongodb.changesets.mode'")
        .contains("Remove the keys below 'mongodb.changesets' and set 'mongodb.mode' instead")
        .doesNotContain("Update your application's configuration");

  }

  /**
   * Another key the cockpit does not know ends the start as well, and Spring Boot's own report
   * about it is the right one. So the analyzer stays out of it.
   */
  @Test
  void anotherUnknownKeyIsLeftToSpringBoot() {

    cockpit
        .withPropertyValues("mongodb.no-such-key=1")
        .run(context -> {
          assertThat(context).hasFailed();
          assertThat(new ChangesetKeyIsSetFailureAnalyzer().analyze(context.getStartupFailure())).isNull();
        });

  }

  /**
   * The key the cockpit reads starts the context and reaches the library. Without this, the tests
   * above would also pass if the context failed for some other reason.
   */
  @Test
  void mongodbModeReachesTheLibrary() {

    cockpit
        .withPropertyValues("mongodb.mode=AZURE_COSMOS_MONGO_4_2")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(ChangesetProperties.class).getMode())
              .isEqualTo(ChangesetProperties.MongoDbMode.AZURE_COSMOS_MONGO_4_2);
        });

  }

}
