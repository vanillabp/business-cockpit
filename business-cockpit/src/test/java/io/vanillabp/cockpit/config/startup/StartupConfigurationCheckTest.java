package io.vanillabp.cockpit.config.startup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.support.ServletContextPropertySource;
import org.springframework.web.context.support.StandardServletEnvironment;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vanillabp.cockpit.support.security.jwt.JwtUserDetailsProvider;
import io.vanillabp.cockpit.support.security.usercontext.UserDetailsProvider;
import io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What a cockpit application is told about its configuration, and which of it stops the start.
 *
 * <p>Every assertion is about the two things a message must carry to be useful: the exact property
 * name to add and an example value. Nothing here asserts on wording beyond that, so the texts stay
 * free to improve.
 */
@ExtendWith(SuppressOutputExtension.class)
class StartupConfigurationCheckTest {

  /**
   * Everything a cockpit needs, as a starting point for taking exactly one value away.
   */
  private static final Map<String, String> COMPLETE_CONFIGURATION = Map.of(
      CockpitConfiguration.MONGODB_URI, "mongodb://localhost:27017/business-cockpit",
      CockpitConfiguration.TITLE_SHORT, "TestCockpit",
      CockpitConfiguration.TITLE_LONG, "Test Business Cockpit",
      CockpitConfiguration.APPLICATION_VERSION, "1.0",
      CockpitConfiguration.JWT_KEY, "0aH1oXQ4wZk5H0nB8mS1uQ8pQ0kZ1x2y3z4A5b6C7d8=",
      CockpitConfiguration.BPMS_API_REALM_NAME, "BPMS-API",
      CockpitConfiguration.BPMS_API_USERNAME, "bpms",
      CockpitConfiguration.BPMS_API_PASSWORD, "{noop}secret",
      CockpitConfiguration.SPA_DEFAULT_FILE, "classpath:/static/index.html");

  private final StartupConfigurationCheck check = new StartupConfigurationCheck();

  private ListAppender<ILoggingEvent> recordedLog;

  @BeforeEach
  void recordWhatIsLogged() {

    recordedLog = new ListAppender<>();
    recordedLog.start();
    ((ch.qos.logback.classic.Logger) LoggerFactory
        .getLogger(StartupConfigurationCheck.class))
        .addAppender(recordedLog);

  }

  @AfterEach
  void stopRecording() {

    ((ch.qos.logback.classic.Logger) LoggerFactory
        .getLogger(StartupConfigurationCheck.class))
        .detachAppender(recordedLog);

  }

  private MockEnvironment configurationWithout(
      final String... propertyNames) {

    final var left = new HashMap<>(COMPLETE_CONFIGURATION);
    for (final var propertyName : propertyNames) {
      left.remove(propertyName);
    }
    final var environment = new MockEnvironment();
    left.forEach(environment::withProperty);
    return environment;

  }

  private String warnings() {

    return recordedLog.list
        .stream()
        .filter(event -> event.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .reduce((
            left,
            right) -> left
                + "\n"
                + right)
        .orElse("");

  }

  @Test
  void aFullyConfiguredApplicationIsToldNothing() {

    check.checkConfigurationOf(configurationWithout());

    assertThat(warnings()).isEmpty();

  }

  @Test
  void aMissingDatabaseStopsTheStartAndNamesTheProperty() {

    assertThatThrownBy(() -> check.checkConfigurationOf(
        configurationWithout(CockpitConfiguration.MONGODB_URI)))
        .isInstanceOf(CockpitIsNotConfiguredException.class)
        .hasMessageContaining(CockpitConfiguration.MONGODB_URI)
        .hasMessageContaining("Example: "
            + CockpitConfiguration.MONGODB_URI
            + ": mongodb://");

  }

  @Test
  void aDatabaseGivenByHostInsteadOfUriIsAccepted() {

    final var environment = configurationWithout(CockpitConfiguration.MONGODB_URI);
    environment.withProperty(CockpitConfiguration.MONGODB_HOST, "localhost");

    assertThatCode(() -> check.checkConfigurationOf(environment))
        .doesNotThrowAnyException();

  }

  @Test
  void aMissingShortTitleStopsTheStartAndNamesTheProperty() {

    assertThatThrownBy(() -> check.checkConfigurationOf(
        configurationWithout(CockpitConfiguration.TITLE_SHORT)))
        .isInstanceOf(CockpitIsNotConfiguredException.class)
        .hasMessageContaining(CockpitConfiguration.TITLE_SHORT)
        .hasMessageContaining("Example: "
            + CockpitConfiguration.TITLE_SHORT
            + ": ");

  }

  /**
   * This is why the check collects. A developer who starts from nothing reads one message and
   * adds everything at once, instead of restarting into the next single complaint.
   */
  @Test
  void allMandatoryValuesAreReportedInOneMessage() {

    assertThatThrownBy(() -> check.checkConfigurationOf(configurationWithout(
        CockpitConfiguration.MONGODB_URI, CockpitConfiguration.TITLE_SHORT)))
        .isInstanceOf(CockpitIsNotConfiguredException.class)
        .hasMessageContaining("2 mandatory configuration values")
        .hasMessageContaining(CockpitConfiguration.MONGODB_URI)
        .hasMessageContaining(CockpitConfiguration.TITLE_SHORT);

  }

  /**
   * A property set to an empty string is how somebody writes "I will fill this in later", and it
   * is how a start parameter unsets an inherited value. It has to count as missing, otherwise the
   * empty value reaches the code which used to throw.
   */
  @Test
  void anEmptyValueCountsAsAMissingOne() {

    final var environment = configurationWithout();
    environment.withProperty(CockpitConfiguration.TITLE_SHORT, "   ");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(CockpitIsNotConfiguredException.class)
        .hasMessageContaining(CockpitConfiguration.TITLE_SHORT);

  }

  /**
   * Bean definitions as the check sees them before the first bean is built. Every name stands for a
   * bean which the application defines.
   */
  private DefaultListableBeanFactory applicationWith(
      final String... beanNames) {

    final var beanFactory = new DefaultListableBeanFactory();
    for (final var beanName : beanNames) {
      beanFactory.registerBeanDefinition(beanName, new RootBeanDefinition(Object.class));
    }
    beanFactory.registerBeanDefinition(
        "userDetailsProvider", new RootBeanDefinition(JwtUserDetailsProvider.class));
    beanFactory.registerBeanDefinition(
        "userDirectoryService", new RootBeanDefinition(UserDirectoryService.class));
    return beanFactory;

  }

  @Test
  void anApplicationWithBothChainsIsToldNothingAboutThem() {

    check.checkTheSecurityOf(configurationWithout(), applicationWith(
        StartupConfigurationCheck.GUI_CHAIN, StartupConfigurationCheck.BPMS_API_CHAIN));

    assertThat(warnings()).isEmpty();

  }

  /**
   * The library brings no chain. The application still starts, and the warning names the bean to
   * write and where the wiki describes it.
   */
  @Test
  void aMissingGuiChainLetsTheApplicationBootAndNamesTheBean() {

    check.checkTheSecurityOf(configurationWithout(), applicationWith(
        StartupConfigurationCheck.BPMS_API_CHAIN));

    assertThat(warnings())
        .contains("'guiHttpSecurity'")
        .contains("wiki/Security")
        .doesNotContain("'bpmsApiHttpSecurity'");

  }

  @Test
  void aMissingBpmsApiChainLetsTheApplicationBootAndNamesAllThreeProperties() {

    check.checkTheSecurityOf(configurationWithout(
        CockpitConfiguration.BPMS_API_REALM_NAME,
        CockpitConfiguration.BPMS_API_USERNAME,
        CockpitConfiguration.BPMS_API_PASSWORD), applicationWith(StartupConfigurationCheck.GUI_CHAIN));

    assertThat(warnings())
        .contains("'bpmsApiHttpSecurity'")
        .contains("BPMS API")
        .contains(CockpitConfiguration.BPMS_API_REALM_NAME)
        .contains(CockpitConfiguration.BPMS_API_USERNAME)
        .contains(CockpitConfiguration.BPMS_API_PASSWORD)
        .contains("Example: "
            + CockpitConfiguration.BPMS_API_USERNAME
            + ": ");

  }

  @Test
  void aMissingBpmsApiChainIsReportedWithTheMissingPropertyOnly() {

    check.checkTheSecurityOf(configurationWithout(CockpitConfiguration.BPMS_API_PASSWORD),
        applicationWith(StartupConfigurationCheck.GUI_CHAIN));

    assertThat(warnings())
        .contains(CockpitConfiguration.BPMS_API_PASSWORD)
        .doesNotContain(CockpitConfiguration.BPMS_API_USERNAME);

  }

  /**
   * An application which set the three values for the library's chain of an older release has
   * them still. The warning has to say that nothing is built from them now.
   */
  @Test
  void aMissingBpmsApiChainIsReportedEvenIfAllThreePropertiesAreSet() {

    check.checkTheSecurityOf(configurationWithout(), applicationWith(StartupConfigurationCheck.GUI_CHAIN));

    assertThat(warnings())
        .contains("'bpmsApiHttpSecurity'")
        .contains("The library does not build a chain from them");

  }

  @Test
  void aMissingUserDetailsProviderStopsTheStartAndShowsTheBeanAndWhereTheGroupsComeFrom() {

    final var beanFactory = new DefaultListableBeanFactory();

    assertThatThrownBy(() -> check.checkTheSecurityOf(configurationWithout(), beanFactory))
        .isInstanceOf(UserDetailsProviderIsMissingException.class)
        .hasMessageContaining(UserDetailsProvider.class.getName())
        .hasMessageContaining("new JwtUserDetailsProvider()")
        .hasMessageContaining("'UserDirectoryService'");

  }

  /**
   * The key is the one value the check can make up itself, so it does, for this start only. The
   * key in use never appears in the log: whoever reads the log could sign a login with it. The
   * message says how to create a key of one's own instead.
   */
  @Test
  void aMissingSigningKeyIsGeneratedForThisStartButNeverLogged() {

    final var environment = configurationWithout(CockpitConfiguration.JWT_KEY);

    check.checkConfigurationOf(environment);

    final var generated = environment.getProperty(CockpitConfiguration.JWT_KEY);
    assertThat(generated).isNotBlank();
    assertThat(warnings())
        .contains(CockpitConfiguration.JWT_KEY)
        .contains("openssl rand -base64 32")
        .contains("for this start only")
        .doesNotContain(generated);

  }

  /**
   * The profile 'local' and the simulators bring a key which anybody can read in the sources. It
   * is fine on a developer's machine, so it is a warning, which names the command for a key of
   * one's own.
   */
  @Test
  void thePublishedKeyOfTheProfileLocalIsAWarning() {

    check.checkConfigurationOf(configurationWithout()
        .withProperty(CockpitConfiguration.JWT_KEY, "4FTHgU8uHPy/ahy8IhXHj/K/BVlh7snSUtf3m1XWLkg="));

    assertThat(warnings())
        .contains(CockpitConfiguration.JWT_KEY)
        .contains("profile 'local'")
        .contains("openssl rand -base64 32");

  }

  @ParameterizedTest
  @ValueSource(strings = {
      "abc", "123", "MTIz"
  })
  void aKeyWhichIsTooShortOrNoBase64IsAWarning(
      final String key) {

    check.checkConfigurationOf(configurationWithout().withProperty(CockpitConfiguration.JWT_KEY, key));

    assertThat(warnings())
        .contains(CockpitConfiguration.JWT_KEY)
        .contains("openssl rand -base64 32")
        .doesNotContain(key
            + "'");

  }

  @Test
  void valuesTheUserInterfaceOnlyDisplaysAreAWarning() {

    check.checkConfigurationOf(configurationWithout(
        CockpitConfiguration.TITLE_LONG, CockpitConfiguration.APPLICATION_VERSION));

    assertThat(warnings())
        .contains(CockpitConfiguration.TITLE_LONG)
        .contains(CockpitConfiguration.APPLICATION_VERSION)
        .contains("Example: "
            + CockpitConfiguration.TITLE_LONG
            + ": ");

  }

  /**
   * Both values only matter once e-mails are actually sent, so an installation without
   * notification is told nothing about them.
   */
  @Test
  void notificationValuesAreOnlyAskedForOnceNotificationIsSwitchedOn() {

    check.checkConfigurationOf(configurationWithout());
    assertThat(warnings())
        .doesNotContain(CockpitConfiguration.APPLICATION_URI)
        .doesNotContain(CockpitConfiguration.DEFAULT_LOCALE);

    final var withNotification = configurationWithout();
    withNotification.withProperty(CockpitConfiguration.SMTP_ENABLED, "true");
    check.checkConfigurationOf(withNotification);

    assertThat(warnings())
        .contains(CockpitConfiguration.APPLICATION_URI)
        .contains(CockpitConfiguration.SMTP_FROM)
        .contains("Example: "
            + CockpitConfiguration.DEFAULT_LOCALE
            + ": en");

  }

  /**
   * The library has no shell of a user interface and no value for where one is. The application
   * starts, and the warning says what to write if it brings one.
   */
  @Test
  void aMissingShellOfTheUserInterfaceIsAWarning() {

    check.checkConfigurationOf(configurationWithout(CockpitConfiguration.SPA_DEFAULT_FILE));

    assertThat(warnings())
        .contains(CockpitConfiguration.SPA_DEFAULT_FILE)
        .contains("404")
        .contains("Example: "
            + CockpitConfiguration.SPA_DEFAULT_FILE
            + ": classpath:/static/index.html")
        .contains("write 'none'");

  }

  /**
   * Another server may deliver the user interface, an nginx behind a route of the cockpit for
   * example. The application says so, and nothing is missing.
   */
  @Test
  void anApplicationWhichSaysThatItHasNoShellIsNotWarned() {

    final var environment = configurationWithout(CockpitConfiguration.SPA_DEFAULT_FILE);
    environment.setProperty(CockpitConfiguration.SPA_DEFAULT_FILE, CockpitConfiguration.NO_SPA);

    check.checkConfigurationOf(environment);

    assertThat(warnings()).doesNotContain(CockpitConfiguration.SPA_DEFAULT_FILE);

  }

  /**
   * An application on cockpit 1.0 has the key under its old name. It works, and one line names the
   * new one.
   */
  @Test
  void theOldNameOfTheKeyOfTheShellWorks() {

    final var environment = configurationWithout(CockpitConfiguration.SPA_DEFAULT_FILE);
    environment.setProperty(CockpitConfiguration.SPA_DEFAULT_FILE_OF_1_0, "classpath:/static/index.html");

    check.checkConfigurationOf(environment);

    assertThat(warnings()).doesNotContain("spa-default-file");
    assertThat(recordedLog.list)
        .filteredOn(event -> event.getLevel() == Level.INFO)
        .extracting(ILoggingEvent::getFormattedMessage)
        .containsExactly("The key 'application.spa-default-file' is called "
            + "'business-cockpit.spa-default-file' now. The old name still works.");

  }

  @Test
  void bothNamesOfTheKeyOfTheShellMayHoldTheSameValue() {

    final var environment = configurationWithout();
    // a blank at the end is no other value
    environment.setProperty(CockpitConfiguration.SPA_DEFAULT_FILE_OF_1_0, "classpath:/static/index.html ");

    check.checkConfigurationOf(environment);

    assertThat(SpaDefaultFile.configuredIn(environment)).contains("classpath:/static/index.html");

  }

  @Test
  void twoValuesForTheShellEndTheStart() {

    final var environment = configurationWithout();
    environment.setProperty(CockpitConfiguration.SPA_DEFAULT_FILE_OF_1_0, "none");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(SpaDefaultFileContradictsItselfException.class)
        .hasMessageContaining("business-cockpit.spa-default-file: classpath:/static/index.html")
        .hasMessageContaining("application.spa-default-file: none")
        .hasMessageContaining("remove 'application.spa-default-file'");

  }

  @Test
  void theContradictionIsShownAsAFailureReport() {

    final var failure = new SpaDefaultFileContradictsItselfException(
        new SpaDefaultFile.Contradiction("none", "classpath:/static/index.html"));

    final var report = new SpaDefaultFileContradictsItselfFailureAnalyzer().analyze(failure);

    assertThat(report.getDescription()).contains("business-cockpit.spa-default-file: none");
    assertThat(report.getAction()).startsWith("Keep 'business-cockpit.spa-default-file'");

  }

  /**
   * Kafka ingestion switches on only when all three topics are set. With only some of them it
   * looks configured and consumes nothing.
   */
  @Test
  void kafkaTopicsConfiguredOnlyInPartAreAWarning() {

    final var environment = configurationWithout();
    environment.withProperty(CockpitConfiguration.KAFKA_TOPIC_USER_TASK, "user-tasks");

    check.checkConfigurationOf(environment);

    assertThat(warnings())
        .contains("Kafka")
        .contains(CockpitConfiguration.KAFKA_TOPIC_WORKFLOW)
        .contains(CockpitConfiguration.KAFKA_TOPIC_WORKFLOW_MODULE);

  }

  @Test
  void kafkaIngestionWithoutAWorkerIdStopsTheStart() {

    final var environment = configurationWithout();
    environment.withProperty(CockpitConfiguration.KAFKA_TOPIC_USER_TASK, "user-tasks");
    environment.withProperty(CockpitConfiguration.KAFKA_TOPIC_WORKFLOW, "workflows");
    environment.withProperty(CockpitConfiguration.KAFKA_TOPIC_WORKFLOW_MODULE, "modules");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(CockpitIsNotConfiguredException.class)
        .hasMessageContaining(CockpitConfiguration.WORKER_ID)
        .hasMessageContaining(CockpitConfiguration.KAFKA_GROUP_ID_SUFFIX);

  }

  /**
   * The signing key is written in camel case, which is not a valid configuration property name.
   * Spring's relaxed binding still binds it, and the check has to find it under
   * exactly the spelling the reference application writes into its yaml.
   */
  @Test
  void theSigningKeyIsFoundUnderTheSpellingUsedInYaml() {

    final var environment = new MockEnvironment()
        .withProperty("business-cockpit.jwt.hmacSHA256-base64", "a-key");

    assertThat(CockpitConfiguration.valueOf(environment, CockpitConfiguration.JWT_KEY))
        .contains("a-key");

  }

  @Test
  void noReplacementOfADotIsAccepted() {

    assertThatCode(() -> check.checkConfigurationOf(configurationWithout()))
        .doesNotThrowAnyException();

  }

  @Test
  void aReplacementOfADotWhichCanWorkIsAccepted() {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.MONGODB_MAP_KEY_DOT_REPLACEMENT, "~");

    assertThatCode(() -> check.checkConfigurationOf(environment))
        .doesNotThrowAnyException();
    assertThat(MapKeyDotReplacement.configuredIn(environment)).contains("~");

  }

  /**
   * A value which cannot work stops the start, and the message says why, which property to
   * change, what it costs and which value to copy.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "", " ", ".", "_._", "$", "a$", "\u0000"
  })
  void aReplacementOfADotWhichCannotWorkStopsTheStart(
      final String replacement) {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.MONGODB_MAP_KEY_DOT_REPLACEMENT, replacement);

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(MapKeyDotReplacementIsNotUsableException.class)
        .hasMessageContaining("cannot use '"
            + replacement
            + "'")
        .hasMessageContaining(CockpitConfiguration.MONGODB_MAP_KEY_DOT_REPLACEMENT)
        .hasMessageContaining("Search and sorting then find such a key only by its stored form")
        .hasMessageContaining("Example: "
            + CockpitConfiguration.MONGODB_MAP_KEY_DOT_REPLACEMENT
            + ": \"~\"");

  }

  @Test
  void aReplacementOfADotWhichCannotWorkIsShownAsTheFailureReport() {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.MONGODB_MAP_KEY_DOT_REPLACEMENT, ".");
    final var failure = catchThrowableOfType(
        MapKeyDotReplacementIsNotUsableException.class,
        () -> check.checkConfigurationOf(environment));

    final var analysis = new MapKeyDotReplacementIsNotUsableFailureAnalyzer().analyze(failure);

    assertThat(analysis.getDescription()).contains("It contains a dot.");
    assertThat(analysis.getAction())
        .contains("leave the property out")
        .contains(CockpitConfiguration.MONGODB_MAP_KEY_DOT_REPLACEMENT);

  }


  @ParameterizedTest
  @ValueSource(strings = {
      "0", "30", " 45 ", "60"
  })
  void aLimitOfSortIndexesWhichCanWorkIsAccepted(
      final String limit) {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.MONGODB_SORT_INDEXES_PER_COLLECTION, limit);

    assertThatCode(() -> check.checkConfigurationOf(environment))
        .doesNotThrowAnyException();
    assertThat(SortIndexLimit.configuredIn(environment)).isEqualTo(Integer.parseInt(limit.trim()));

  }

  @Test
  void withoutALimitOfSortIndexesTheDefaultHolds() {

    assertThat(SortIndexLimit.configuredIn(configurationWithout())).isEqualTo(30);

  }

  /**
   * The limit is read only when a list is sorted by a new path. A value which cannot work stops
   * the start instead, and the message names the property and a value to copy.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "-1", "61", "thirty", "1.5"
  })
  void aLimitOfSortIndexesWhichCannotWorkStopsTheStart(
      final String limit) {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.MONGODB_SORT_INDEXES_PER_COLLECTION, limit);

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(SortIndexLimitIsNotUsableException.class)
        .hasMessageContaining("The value '"
            + limit
            + "'")
        .hasMessageContaining("Example: "
            + CockpitConfiguration.MONGODB_SORT_INDEXES_PER_COLLECTION
            + ": 30");

  }

  @Test
  void aLimitOfSortIndexesWhichCannotWorkIsShownAsTheFailureReport() {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.MONGODB_SORT_INDEXES_PER_COLLECTION, "100");
    final var failure = catchThrowableOfType(
        SortIndexLimitIsNotUsableException.class,
        () -> check.checkConfigurationOf(environment));

    final var analysis = new SortIndexLimitIsNotUsableFailureAnalyzer().analyze(failure);

    assertThat(analysis.getDescription())
        .contains(CockpitConfiguration.MONGODB_SORT_INDEXES_PER_COLLECTION)
        .contains("not between 0 and 60");
    assertThat(analysis.getAction()).contains("leave the property out");

  }

  /**
   * A lifetime of the login token is read only when somebody logs in. One which cannot be read
   * stops the start instead, and the message names the property and a value to copy.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "12h", "PT0S", "-PT1H", "P1X"
  })
  void aTokenLifetimeWhichIsNoDurationStopsTheStart(
      final String lifetime) {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.JWT_EXPIRES_DURATION, lifetime);

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(JwtLifetimeIsNotUsableException.class)
        .hasMessageContaining("'"
            + CockpitConfiguration.JWT_EXPIRES_DURATION
            + "' is '"
            + lifetime
            + "'")
        .hasMessageContaining("Example: "
            + CockpitConfiguration.JWT_EXPIRES_DURATION
            + ": PT12H")
        .hasMessageNotContaining(CockpitConfiguration.JWT_MAX_LOGIN_DURATION);

  }

  @Test
  void aTokenLifetimeInTheShortFormIsToldItsIsoForm() {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.JWT_MAX_LOGIN_DURATION, "7d");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(JwtLifetimeIsNotUsableException.class)
        .hasMessageContaining("'"
            + CockpitConfiguration.JWT_MAX_LOGIN_DURATION
            + "' is '7d'. Write it as an ISO-8601 duration: 'P7D'.");

  }

  /**
   * Spring Boot would read a number without a unit as milliseconds and a short form like
   * {@code 5s} in its own way, while a workflow module on Quarkus reads a number as seconds. So
   * both stop the start, and the message shows the ISO form to copy.
   */
  @Test
  void aTimeWithoutAUnitOrInTheShortFormStopsTheStart() {

    final var environment = configurationWithout()
        .withProperty("business-cockpit.notification.interval", "60000")
        .withProperty("business-cockpit.gui-sse.collecting-interval", "250ms")
        .withProperty("mongodb.use-timeout", "5s");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(TimeIsNoIsoDurationException.class)
        .hasMessageContaining("'business-cockpit.notification.interval' is 60000, a number without a unit. "
            + "Spring Boot reads such a number as milliseconds and Quarkus as seconds, so VanillaBP reads neither. "
            + "Write an ISO-8601 duration: 'PT1M' if you meant 60000 milliseconds, "
            + "or 'PT16H40M' if you meant 60000 seconds.")
        .hasMessageContaining("'business-cockpit.gui-sse.collecting-interval' is '250ms'. "
            + "Write it as an ISO-8601 duration: 'PT0.25S'.")
        .hasMessageContaining("'mongodb.use-timeout' is '5s'. Write it as an ISO-8601 duration: 'PT5S'.");

  }

  @ParameterizedTest
  @ValueSource(strings = {
      "business-cockpit.notification.interval", "business-cockpit.notification.cleanup-interval", "business-cockpit.notification.cleanup-sent-older-than", "business-cockpit.notification.recipients-active-within", "business-cockpit.follow-up.check-rate", "business-cockpit.gui-sse.update-interval", "business-cockpit.gui-sse.collecting-interval", "business-cockpit.gui-sse.filtering-interval", "mongodb.use-timeout", "mongodb.change-stream-max-await-time"
  })
  void everyKeyWhichHoldsATimeRefusesANumberWithoutAUnit(
      final String key) {

    final var environment = configurationWithout().withProperty(key, "5");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(TimeIsNoIsoDurationException.class)
        .hasMessageContaining("'"
            + key
            + "' is 5, a number without a unit.");

  }

  @Test
  void aSchedulerIntervalOfZeroStopsTheStart() {

    final var environment = configurationWithout()
        .withProperty("business-cockpit.follow-up.check-rate", "PT0S");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(TimeIsNoIsoDurationException.class)
        .hasMessageContaining(
            "'business-cockpit.follow-up.check-rate' is 'PT0S', which is zero. "
                + "Write one millisecond or longer, such as 'PT5S'.");

  }

  @Test
  void timesWrittenAsIsoDurationsAreAccepted() {

    final var environment = configurationWithout()
        .withProperty("business-cockpit.notification.interval", "PT30S")
        .withProperty("business-cockpit.notification.cleanup-sent-older-than", "PT0S")
        .withProperty("business-cockpit.gui-sse.update-interval", "PT0S")
        .withProperty("business-cockpit.gui-sse.filtering-interval", "PT0.1S")
        .withProperty("mongodb.change-stream-max-await-time", "PT2S");

    check.checkConfigurationOf(environment);

    assertThat(warnings()).isEmpty();

  }

  /**
   * An empty value does not mean "take the default". Nobody can tell whether it means the default,
   * zero or a value which got lost, so the start ends and asks for a duration or for the key to go.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "", "   "
  })
  void aTimeWhichIsEmptyStopsTheStart(
      final String empty) {

    final var environment = configurationWithout()
        .withProperty("business-cockpit.notification.interval", empty)
        .withProperty("mongodb.use-timeout", empty);

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(TimeIsNoIsoDurationException.class)
        .hasMessageContaining(emptyMessageOf("business-cockpit.notification.interval", "PT1M"))
        .hasMessageContaining(emptyMessageOf("mongodb.use-timeout", "PT5S"));

  }

  @ParameterizedTest
  @ValueSource(strings = {
      CockpitConfiguration.JWT_EXPIRES_DURATION, CockpitConfiguration.JWT_MAX_LOGIN_DURATION
  })
  void aTokenLifetimeWhichIsEmptyStopsTheStart(
      final String key) {

    for (final var empty : new String[]{
        "", "   "
    }) {
      final var environment = configurationWithout().withProperty(key, empty);

      assertThatThrownBy(() -> check.checkConfigurationOf(environment))
          .isInstanceOf(JwtLifetimeIsNotUsableException.class)
          .hasMessageContaining(emptyMessageOf(key, CockpitConfiguration.JWT_EXPIRES_DURATION.equals(key)
              ? "PT12H"
              : "P7D"));
    }

  }

  /**
   * The application reads its configuration through Spring Boot, not from a map. This proves that
   * an empty value in a properties file, in a YAML file or in an environment variable still
   * reaches the check, under every spelling Spring Boot accepts for the key.
   */
  @Test
  void aTimeWhichIsEmptyIsSeenWhereverItIsWritten() throws Exception {

    final var properties = new PropertiesPropertySourceLoader()
        .load("application.properties", new ByteArrayResource(
            "business-cockpit.notification.interval=\n".getBytes(StandardCharsets.UTF_8)));
    final var yaml = new YamlPropertySourceLoader()
        .load("application.yaml", new ByteArrayResource("""
            business-cockpit:
              jwt:
                cookie:
                  expires-duration:
            """.getBytes(StandardCharsets.UTF_8)));
    final var variables = new SystemEnvironmentPropertySource(
        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, Map
            .of("BUSINESSCOCKPIT_JWT_COOKIE_MAXLOGINDURATION", "", "MONGODB_USETIMEOUT", ""));

    final var environment = configurationWithout();
    properties.forEach(source -> environment.getPropertySources().addFirst(source));
    yaml.forEach(source -> environment.getPropertySources().addFirst(source));
    environment.getPropertySources().addFirst(variables);

    assertThat(CockpitConfiguration.writtenValueOf(environment, "business-cockpit.notification.interval"))
        .contains("");
    assertThat(CockpitConfiguration.writtenValueOf(environment, CockpitConfiguration.JWT_EXPIRES_DURATION))
        .contains("");
    assertThat(CockpitConfiguration.writtenValueOf(environment, CockpitConfiguration.JWT_MAX_LOGIN_DURATION))
        .contains("");
    assertThat(CockpitConfiguration.writtenValueOf(environment, "mongodb.use-timeout"))
        .contains("");
    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(TimeIsNoIsoDurationException.class)
        .hasMessageContaining(emptyMessageOf("business-cockpit.notification.interval", "PT1M"))
        .hasMessageContaining(emptyMessageOf("mongodb.use-timeout", "PT5S"));

    environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
    properties.forEach(source -> environment.getPropertySources().remove(source.getName()));
    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(JwtLifetimeIsNotUsableException.class)
        .hasMessageContaining(emptyMessageOf(CockpitConfiguration.JWT_EXPIRES_DURATION, "PT12H"));

  }

  /**
   * Only a time key reads an empty value as a mistake. Every other key still reads it as not set.
   */
  @Test
  void anEmptyValueOfAKeyWhichHoldsNoTimeStaysUnset() {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.APPLICATION_URI, "")
        .withProperty(CockpitConfiguration.JWT_SAME_SITE, "   ");

    assertThat(CockpitConfiguration.valueOf(environment, CockpitConfiguration.APPLICATION_URI)).isEmpty();
    assertThat(CockpitConfiguration.isMissing(environment, CockpitConfiguration.JWT_SAME_SITE)).isTrue();
    assertThatCode(() -> check.checkConfigurationOf(environment)).doesNotThrowAnyException();

  }

  @Test
  void aTimeKeyWhichIsNotSetKeepsItsDefault() {

    final var environment = configurationWithout();

    assertThat(CockpitConfiguration.writtenValueOf(environment, "business-cockpit.notification.interval")).isEmpty();
    assertThat(CockpitConfiguration.writtenValueOf(environment, CockpitConfiguration.JWT_EXPIRES_DURATION)).isEmpty();
    assertThatCode(() -> check.checkConfigurationOf(environment)).doesNotThrowAnyException();
    assertThat(warnings()).isEmpty();

  }

  @Test
  void aTimeWhichIsEmptyIsShownAsTheFailureReport() {

    final var environment = configurationWithout()
        .withProperty("business-cockpit.follow-up.check-rate", "");
    final var failure = catchThrowableOfType(
        TimeIsNoIsoDurationException.class,
        () -> check.checkConfigurationOf(environment));

    final var analysis = new TimeIsNoIsoDurationFailureAnalyzer().analyze(failure);

    assertThat(analysis.getDescription())
        .contains(emptyMessageOf("business-cockpit.follow-up.check-rate", "PT1M"));
    assertThat(analysis.getAction()).contains("leave the key out");

  }

  private static String emptyMessageOf(
      final String key,
      final String theDefault) {

    return "'"
        + key
        + "' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default '"
        + theDefault
        + "'.";

  }

  @Test
  void aTimeWhichIsNoIsoDurationIsShownAsTheFailureReport() {

    final var environment = configurationWithout()
        .withProperty("business-cockpit.notification.recipients-active-within", "90d");
    final var failure = catchThrowableOfType(
        TimeIsNoIsoDurationException.class,
        () -> check.checkConfigurationOf(environment));

    final var analysis = new TimeIsNoIsoDurationFailureAnalyzer().analyze(failure);

    assertThat(analysis.getDescription())
        .contains("'business-cockpit.notification.recipients-active-within' is '90d'. "
            + "Write it as an ISO-8601 duration: 'P90D'.");
    assertThat(analysis.getAction())
        .contains("ISO-8601 duration")
        .contains("leave the key out");

  }

  /**
   * A browser drops a cookie with {@code SameSite=None} which is not {@code Secure}, so nobody
   * could log in.
   */
  @Test
  void aCookieForOtherSitesWhichIsNotSecureStopsTheStart() {

    final var environment = configurationWithout()
        .withProperty("business-cockpit.jwt.cookie.same-site", "none");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .hasMessageContaining("business-cockpit.jwt.cookie.same-site")
        .hasMessageContaining("Example: business-cockpit.jwt.cookie.secure: true");

  }

  @Test
  void aCookieForOtherSitesWhichIsSecureIsAccepted() {

    check.checkConfigurationOf(configurationWithout()
        .withProperty("business-cockpit.jwt.cookie.same-site", "None")
        .withProperty("business-cockpit.jwt.cookie.secure", "true"));

    assertThat(warnings()).isEmpty();

  }

  /**
   * A cockpit reached over HTTPS should send its login cookie over HTTPS only. Without
   * {@code secure} the browser sends it over plain HTTP as well, for example after a link to
   * {@code http://}. The application starts, and the warning shows the line to copy.
   */
  @Test
  void aCockpitReachedOverHttpsWithACookieWhichIsNotSecureIsAWarning() {

    check.checkConfigurationOf(configurationWithout()
        .withProperty(CockpitConfiguration.APPLICATION_URI, "https://cockpit.example.com"));

    assertThat(warnings())
        .contains(CockpitConfiguration.APPLICATION_URI)
        .contains("business-cockpit.jwt.cookie.secure: true");

  }

  @Test
  void aCockpitReachedOverHttpsWithASecureCookieIsToldNothingAboutIt() {

    check.checkConfigurationOf(configurationWithout()
        .withProperty(CockpitConfiguration.APPLICATION_URI, "https://cockpit.example.com")
        .withProperty("business-cockpit.jwt.cookie.secure", "true"));

    assertThat(warnings()).doesNotContain("business-cockpit.jwt.cookie.secure");

  }

  @Test
  void bothTokenLifetimesAreReportedInOneMessage() {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.JWT_EXPIRES_DURATION, "twelve hours")
        .withProperty(CockpitConfiguration.JWT_MAX_LOGIN_DURATION, "a week");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(JwtLifetimeIsNotUsableException.class)
        .hasMessageContaining("Example: "
            + CockpitConfiguration.JWT_EXPIRES_DURATION
            + ": PT12H")
        .hasMessageContaining("Example: "
            + CockpitConfiguration.JWT_MAX_LOGIN_DURATION
            + ": P7D");

  }

  @Test
  void aTokenLifetimeWhichIsNoDurationIsShownAsTheFailureReport() {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.JWT_MAX_LOGIN_DURATION, "7d");
    final var failure = catchThrowableOfType(
        JwtLifetimeIsNotUsableException.class,
        () -> check.checkConfigurationOf(environment));

    final var analysis = new JwtLifetimeIsNotUsableFailureAnalyzer().analyze(failure);

    assertThat(analysis.getDescription()).contains(CockpitConfiguration.JWT_MAX_LOGIN_DURATION);
    assertThat(analysis.getAction())
        .contains("ISO-8601 duration")
        .contains("leave the property out");

  }

  /**
   * Configured token lifetimes which work are accepted under the spelling used in YAML, too.
   */
  @Test
  void tokenLifetimesWhichWorkAreAccepted() {

    final var environment = configurationWithout()
        .withProperty("business-cockpit.jwt.cookie.expiresDuration", "PT8H")
        .withProperty("business-cockpit.jwt.cookie.maxLoginDuration", "P1D");

    check.checkConfigurationOf(environment);

    assertThat(warnings()).isEmpty();

  }

  /**
   * A maximum shorter than one token switches the renewal off. That boots, with a word about it.
   * {@link #aFullyConfiguredApplicationIsToldNothing()} and
   * {@link #tokenLifetimesWhichWorkAreAccepted()} hold that the default and a longer maximum say
   * nothing.
   */
  @Test
  void aMaximumShorterThanOneTokenIsAWarning() {

    final var environment = configurationWithout()
        .withProperty(CockpitConfiguration.JWT_MAX_LOGIN_DURATION, "PT8H");

    check.checkConfigurationOf(environment);

    assertThat(warnings())
        .contains("Logins are never renewed")
        .contains(CockpitConfiguration.JWT_MAX_LOGIN_DURATION
            + ": P7D");

  }


  /**
   * A key the cockpit bound once and never read is gone. Somebody who still sets it believes it
   * changes something, so the start stops and says what to do. The key is found in every spelling
   * relaxed binding accepts.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "mongodb.change-stream-executor.core-pool-size", "mongodb.changeStreamExecutor.max-pool-size"
  })
  void aRemovedKeyStopsTheStartAndSaysWhatToDo(
      final String key) {

    final var environment = configurationWithout().withProperty(key, "4");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .hasMessageContaining("'mongodb.change-stream-executor'")
        .hasMessageContaining("Remove");

  }

  @Test
  void aRemovedKeyIsShownAsTheFailureReport() {

    final var environment = configurationWithout()
        .withProperty("mongodb.change-stream-executor.core-pool-size", "4");
    final var failure = catchThrowableOfType(
        RemovedPropertyIsSetException.class,
        () -> check.checkConfigurationOf(environment));

    final var analysis = new RemovedPropertyIsSetFailureAnalyzer().analyze(failure);

    assertThat(analysis.getDescription()).contains("'mongodb.change-stream-executor'");
    assertThat(analysis.getAction()).contains("Remove these keys");

  }


  /**
   * An old name of an auto-configuration is meant to switch something off, and Spring Boot ignores
   * it because the class is gone. So the start stops and names the new class.
   */
  @Test
  void anOldNameInTheExcludesStopsTheStartAndNamesTheNewClass() {

    final var environment = configurationWithout()
        .withProperty(OldAutoConfigurationNames.EXCLUDE,
            "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration, "
                + "io.vanillabp.cockpit.commons.mongo.changesets.ChangesetAutoConfiguration");

    assertThatThrownBy(() -> check.checkConfigurationOf(environment))
        .isInstanceOf(OldAutoConfigurationIsExcludedException.class)
        .hasMessageContaining("'io.vanillabp.cockpit.commons.mongo.changesets.ChangesetAutoConfiguration'")
        .hasMessageContaining("'com.phactum.mongodb.changesets.ChangesetAutoConfiguration'");

  }

  /**
   * Every old name is reported in one start. An old name without a new one is reported as gone. The entries which are
   * not old names are left alone.
   */
  @Test
  void allOldNamesInTheExcludesAreReportedAndTheOthersAreLeftAlone() {

    final var environment = configurationWithout()
        .withProperty(OldAutoConfigurationNames.EXCLUDE
            + "[0]",
            "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration")
        .withProperty(OldAutoConfigurationNames.EXCLUDE
            + "[1]",
            "io.vanillabp.cockpit.commons.mongo.BusinessCockpitMongoDbAutoConfiguration")
        .withProperty(OldAutoConfigurationNames.EXCLUDE
            + "[2]",
            "io.vanillabp.cockpit.commons.mongo.ChangesetPropertiesAutoConfiguration")
        .withProperty(OldAutoConfigurationNames.EXCLUDE
            + "[3]",
            "io.vanillabp.cockpit.commons.something.Unknown");

    final var failure = catchThrowableOfType(
        OldAutoConfigurationIsExcludedException.class,
        () -> check.checkConfigurationOf(environment));

    assertThat(failure.getMessage())
        .contains("'io.vanillabp.cockpit.mongo.BusinessCockpitMongoDbAutoConfiguration'")
        .contains("'io.vanillabp.cockpit.mongo.ChangesetPropertiesAutoConfiguration'")
        .contains("'io.vanillabp.cockpit.commons.something.Unknown': this class is gone")
        .doesNotContain("KafkaAutoConfiguration");

  }

  @Test
  void excludesWithoutAnOldNameStartAsBefore() {

    final var environment = configurationWithout()
        .withProperty(OldAutoConfigurationNames.EXCLUDE,
            "com.phactum.mongodb.changesets.ChangesetAutoConfiguration,"
                + "io.vanillabp.cockpit.mongo.BusinessCockpitMongoDbAutoConfiguration");

    assertThatCode(() -> check.checkConfigurationOf(environment)).doesNotThrowAnyException();

  }

  @Test
  void anOldNameInTheExcludesIsShownAsTheFailureReport() {

    final var environment = configurationWithout()
        .withProperty(OldAutoConfigurationNames.EXCLUDE,
            "io.vanillabp.cockpit.commons.mongo.changesets.ChangesetAutoConfiguration");
    final var failure = catchThrowableOfType(
        OldAutoConfigurationIsExcludedException.class,
        () -> check.checkConfigurationOf(environment));

    final var analysis = new OldAutoConfigurationIsExcludedFailureAnalyzer().analyze(failure);

    assertThat(analysis.getDescription())
        .contains("'com.phactum.mongodb.changesets.ChangesetAutoConfiguration'");
    assertThat(analysis.getAction())
        .contains(OldAutoConfigurationNames.EXCLUDE
            + ": com.phactum.mongodb.changesets.ChangesetAutoConfiguration");

  }

  /**
   * An application with both chains which starts a Tomcat of its own, so the only warning left is
   * the one about the forwarded headers.
   */
  private DefaultListableBeanFactory applicationOnTomcat() {

    final var beanFactory = applicationWith(
        StartupConfigurationCheck.GUI_CHAIN, StartupConfigurationCheck.BPMS_API_CHAIN);
    beanFactory.registerBeanDefinition(
        "tomcatServletWebServerFactory", new RootBeanDefinition(TomcatServletWebServerFactory.class));
    return beanFactory;

  }

  /**
   * Adds the variables Kubernetes gives every container. Spring Boot looks for them in the
   * environment variables only, so they cannot be plain properties.
   */
  private MockEnvironment onKubernetes(
      final MockEnvironment environment) {

    environment
        .getPropertySources()
        .addLast(new SystemEnvironmentPropertySource(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, Map.of(
                "KUBERNETES_SERVICE_HOST", "10.96.0.1", "KUBERNETES_SERVICE_PORT", "443")));
    return environment;

  }

  private void theStartSaysNothingAboutForwardedHeaders(
      final MockEnvironment environment) {

    check.checkTheSecurityOf(environment, applicationOnTomcat());

    assertThat(warnings()).isEmpty();

  }

  @Test
  void onKubernetesTheTrustInEveryPrivateNetworkIsAWarningWithThreeWaysOut() {

    check.checkTheSecurityOf(onKubernetes(configurationWithout()), applicationOnTomcat());

    assertThat(warnings())
        .contains("KUBERNETES")
        .contains("\n  server.tomcat.remoteip.internal-proxies: '10\\.0\\.0\\.5|10\\.0\\.0\\.6'\n")
        .contains("\n  server.request.header.forwarded.strategy: none\n")
        .endsWith("\n  business-cockpit.trust-forwarded-headers-of-private-networks: true");

  }

  /**
   * Spring Boot 4.1 does not read the newer key, so the start must not propose it there.
   */
  @Test
  void onSpringBoot41TheWarningProposesTheKeyWhichSpringBootReads() {

    check.setBeanClassLoader(new FilteredClassLoader(
        "org.springframework.boot.web.server.autoconfigure.ForwardedHeaderStrategy"));

    check.checkTheSecurityOf(onKubernetes(configurationWithout()), applicationOnTomcat());

    assertThat(warnings())
        .contains("\n  server.forward-headers-strategy: none\n")
        .doesNotContain(ForwardedHeaders.STRATEGY_SINCE_4_2);

  }

  @Test
  void onSpringBoot41TheNewerKeyDoesNotEndTheWarning() {

    check.setBeanClassLoader(new FilteredClassLoader(
        "org.springframework.boot.web.server.autoconfigure.ForwardedHeaderStrategy"));

    check.checkTheSecurityOf(
        onKubernetes(configurationWithout()).withProperty(ForwardedHeaders.STRATEGY_SINCE_4_2, "none"),
        applicationOnTomcat());

    assertThat(warnings()).contains(ForwardedHeaders.INTERNAL_PROXIES);

  }

  /**
   * Spring Boot refuses to start with both keys, so the way out names the key which is set already.
   */
  @ParameterizedTest
  @CsvSource({
      "server.forward-headers-strategy, native", "server.forward-headers-strategy, NATIVE", "server.request.header.forwarded.strategy, web-server", "server.request.header.forwarded.strategy, WEB_SERVER"
  })
  void aStrategyWhichLetsTomcatReadTheHeadersIsAWarningOnEveryPlatform(
      final String key,
      final String strategy) {

    check.checkTheSecurityOf(configurationWithout().withProperty(key, strategy), applicationOnTomcat());

    assertThat(warnings())
        .contains("'"
            + key
            + "' is '"
            + strategy
            + "'")
        .contains("\n  "
            + key
            + ": none\n");

  }

  @Test
  void withoutAStrategyAndWithoutACloudPlatformThereIsNothingToSay() {

    theStartSaysNothingAboutForwardedHeaders(configurationWithout());

  }

  @ParameterizedTest
  @CsvSource({
      "server.forward-headers-strategy, none", "server.forward-headers-strategy, framework", "server.request.header.forwarded.strategy, none", "server.request.header.forwarded.strategy, framework", "spring.main.cloud-platform, none"
  })
  void onKubernetesASettingWhichKeepsTomcatFromReadingTheHeadersEndsTheWarning(
      final String key,
      final String value) {

    theStartSaysNothingAboutForwardedHeaders(onKubernetes(configurationWithout()).withProperty(key, value));

  }

  /**
   * An empty value counts as well, because Tomcat then believes nobody.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "10\\.0\\.0\\.5", ""
  })
  void theAddressesOfTheIngressEndTheWarning(
      final String internalProxies) {

    theStartSaysNothingAboutForwardedHeaders(onKubernetes(configurationWithout())
        .withProperty(ForwardedHeaders.INTERNAL_PROXIES, internalProxies));

  }

  /**
   * The key adds clients Tomcat believes. The private networks stay among them.
   */
  @Test
  void trustedProxiesDoNotEndTheWarning() {

    check.checkTheSecurityOf(onKubernetes(configurationWithout())
        .withProperty("server.tomcat.remoteip.trusted-proxies", "10\\.0\\.0\\.5"), applicationOnTomcat());

    assertThat(warnings()).contains(ForwardedHeaders.INTERNAL_PROXIES);

  }

  @Test
  void theTrustOnPurposeEndsTheWarning() {

    theStartSaysNothingAboutForwardedHeaders(onKubernetes(configurationWithout())
        .withProperty(CockpitConfiguration.TRUST_FORWARDED_HEADERS_OF_PRIVATE_NETWORKS, "true"));

  }

  @Test
  void theKeyOfTheTrustSetToFalseKeepsTheWarning() {

    check.checkTheSecurityOf(onKubernetes(configurationWithout())
        .withProperty(CockpitConfiguration.TRUST_FORWARDED_HEADERS_OF_PRIVATE_NETWORKS, "false"),
        applicationOnTomcat());

    assertThat(warnings()).contains(ForwardedHeaders.INTERNAL_PROXIES);

  }

  /**
   * With one of these keys Tomcat reads the headers although the strategy does not ask for it. So
   * removing the key is the second way out, and there is no strategy to change.
   */
  @ParameterizedTest
  @CsvSource({
      "server.tomcat.remoteip.remote-ip-header, server.forward-headers-strategy, none", "server.tomcat.remoteip.protocol-header, server.forward-headers-strategy, none", "server.tomcat.remoteip.remote-ip-header, server.request.header.forwarded.strategy, none", "server.tomcat.remoteip.protocol-header, server.request.header.forwarded.strategy, none", "server.tomcat.remoteip.remote-ip-header, , ", "server.tomcat.remoteip.protocol-header, , "
  })
  void aKeyWhichMakesTomcatReadTheHeadersIsAReasonOfItsOwn(
      final String key,
      final String strategyKey,
      final String strategy) {

    final var environment = configurationWithout().withProperty(key, "x-some-header");
    if (strategyKey != null) {
      environment.withProperty(strategyKey, strategy);
    }

    check.checkTheSecurityOf(environment, applicationOnTomcat());

    assertThat(warnings())
        .contains("because '"
            + key
            + "' is set. ")
        .contains("'x-some-header'")
        .contains("Remove '"
            + key
            + "' from the configuration.\n")
        .doesNotContain(": none")
        .doesNotContain("Spring reads the headers");

  }

  /**
   * Without the key, Spring would still read the headers and believe every client. So both ways out
   * change the strategy as well.
   */
  @ParameterizedTest
  @CsvSource({
      "server.forward-headers-strategy, native", "server.request.header.forwarded.strategy, web-server"
  })
  void withTheStrategyFrameworkTheKeyIsAWarningWhichNamesTheStrategyAsWell(
      final String strategyKey,
      final String strategyWhichMeansTomcat) {

    check.checkTheSecurityOf(configurationWithout()
        .withProperty("server.tomcat.remoteip.remote-ip-header", "x-forwarded-for")
        .withProperty(strategyKey, "framework"), applicationOnTomcat());

    assertThat(warnings())
        .contains("Also set '%s' to '%s'".formatted(strategyKey, strategyWhichMeansTomcat))
        .contains("Remove 'server.tomcat.remoteip.remote-ip-header' from the configuration, and set:\n\n  "
            + strategyKey
            + ": none\n");

  }

  @Test
  void onKubernetesTheWarningNamesBothKeysAndTheStrategy() {

    check.checkTheSecurityOf(onKubernetes(configurationWithout())
        .withProperty("server.tomcat.remoteip.remote-ip-header", "x-client")
        .withProperty("server.tomcat.remoteip.protocol-header", "x-scheme"), applicationOnTomcat());

    assertThat(warnings())
        .contains("'X-Forwarded-Host', 'x-scheme', 'X-Forwarded-Port', 'x-client'")
        .contains("KUBERNETES")
        .contains("Remove 'server.tomcat.remoteip.remote-ip-header' and "
            + "'server.tomcat.remoteip.protocol-header' from the configuration, and set:")
        .contains("\n  server.request.header.forwarded.strategy: none\n");

  }

  @ParameterizedTest
  @ValueSource(strings = {
      "server.tomcat.remoteip.remote-ip-header", "server.tomcat.remoteip.protocol-header"
  })
  void theAddressesOfTheIngressEndTheWarningAboutSuchAKeyToo(
      final String key) {

    theStartSaysNothingAboutForwardedHeaders(configurationWithout()
        .withProperty(key, "x-some-header")
        .withProperty(ForwardedHeaders.INTERNAL_PROXIES, "10\\.0\\.0\\.5"));

  }

  /**
   * Spring Boot adds nothing to Tomcat for such a value.
   */
  @ParameterizedTest
  @CsvSource({
      "server.tomcat.remoteip.remote-ip-header, ''", "server.tomcat.remoteip.remote-ip-header, ' '", "server.tomcat.remoteip.protocol-header, ''", "server.tomcat.remoteip.protocol-header, ' '"
  })
  void anEmptyOrBlankKeyIsNoReason(
      final String key,
      final String value) {

    theStartSaysNothingAboutForwardedHeaders(configurationWithout().withProperty(key, value));

  }

  @Test
  void anotherServerThanTomcatIsToldNothingAboutTomcat() {

    check.checkTheSecurityOf(onKubernetes(configurationWithout()), applicationWith(
        StartupConfigurationCheck.GUI_CHAIN, StartupConfigurationCheck.BPMS_API_CHAIN));

    assertThat(warnings()).isEmpty();

  }

  @Test
  void anApplicationWithoutTomcatOnItsClasspathIsToldNothingAboutTomcat() {

    check.setBeanClassLoader(new FilteredClassLoader(TomcatServletWebServerFactory.class));

    theStartSaysNothingAboutForwardedHeaders(onKubernetes(configurationWithout()));

  }

  /**
   * The keys of Spring Boot do not reach a Tomcat which was there before the application.
   */
  @Test
  void anApplicationDeployedIntoAServerIsToldNothingAboutTomcat() {

    final var environment = onKubernetes(configurationWithout());
    environment
        .getPropertySources()
        .addLast(new ServletContextPropertySource(
            StandardServletEnvironment.SERVLET_CONTEXT_PROPERTY_SOURCE_NAME, new MockServletContext()));

    theStartSaysNothingAboutForwardedHeaders(environment);

  }

}
