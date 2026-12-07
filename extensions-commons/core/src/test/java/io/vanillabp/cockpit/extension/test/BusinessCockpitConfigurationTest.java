package io.vanillabp.cockpit.extension.test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.cockpit.extension.config.BusinessCockpitConfiguration;
import io.vanillabp.cockpit.extension.transport.BusinessCockpitTransport;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What an application is told about its configuration, and when.
 * <p>
 * Every defect is reported while the application starts, all of them in one message, and every
 * line names the property key which fixes it. The tests make sure that a developer gets to a
 * working setup from the log, without reading the documentation.
 * <p>
 * The tests use the keys which version 1 of the Business Cockpit read. An application which
 * upgrades already has them in this spelling.
 */
@ExtendWith(SuppressOutputExtension.class)
public class BusinessCockpitConfigurationTest {

  private static BusinessCockpitConfiguration read(
      final ConfigurationFixture fixture,
      final boolean templatingAvailable) {

    return read(fixture, templatingAvailable, false);

  }

  private static BusinessCockpitConfiguration read(
      final ConfigurationFixture fixture,
      final boolean templatingAvailable,
      final boolean transportProvidedByTheApplication) {

    return BusinessCockpitConfiguration
        .readAndValidate(
            fixture.properties(), fixture.settings(), templatingAvailable, transportProvidedByTheApplication);

  }

  private static String defectsOf(
      final ConfigurationFixture fixture,
      final boolean templatingAvailable) {

    return defectsOf(fixture, templatingAvailable, false);

  }

  private static String defectsOf(
      final ConfigurationFixture fixture,
      final boolean templatingAvailable,
      final boolean transportProvidedByTheApplication) {

    return assertThrows(
        IllegalStateException.class,
        () -> read(fixture, templatingAvailable, transportProvidedByTheApplication)).getMessage();

  }

  @Test
  @DisplayName("A complete REST configuration is read")
  public void restIsRead() {

    final var configuration = read(ConfigurationFixture.aConfiguredApplication(), false);

    assertNotNull(configuration.getRest());
    assertEquals("http://localhost:8080", configuration.getRest().baseUrl());
    assertNull(configuration.getKafka());
    final var module = configuration.workflowModule(ConfigurationFixture.WORKFLOW_MODULE);
    assertEquals("http://localhost:8081", module.workflowModuleUri());
    assertEquals("WEBPACK_MF_REACT", module.uiUriType());
    assertEquals(List.of("en", "de"), module.i18nLanguages());
    assertEquals("en", module.bpmnDescriptionLanguage());
    assertEquals(ConfigurationFixture.WORKFLOW_MODULE, module.templatePath());

  }

  @Test
  @DisplayName("An address which ends with the path of the BPMS API stops the start and names the address without it")
  public void anAddressWithThePathOfTheApiIsRefused() {

    for (final var baseUrl : List.of(
        "http://localhost:8080/bpms/api/v1_1",
        "http://localhost:8080/bpms/api/v1_1/")) {
      final var defects = defectsOf(
          ConfigurationFixture.aConfiguredApplication().with("rest.base-url", baseUrl), false);

      assertTrue(defects.contains("'vanillabp.cockpit.rest.base-url'"), defects);
      assertTrue(defects.contains("ends with '/bpms/api/v1_1'"), defects);
      assertTrue(defects.contains("without it: 'http://localhost:8080'"), defects);
    }

  }

  @Test
  @DisplayName("An address with a path of its own in front of the cockpit is kept as it is")
  public void anAddressWithAPathOfItsOwnIsRead() {

    final var configuration = read(
        ConfigurationFixture.aConfiguredApplication().with("rest.base-url", "https://example.com/cockpit/"),
        false);

    assertEquals("https://example.com/cockpit/", configuration.getRest().baseUrl());

  }

  @Test
  @DisplayName("Both halves of the cockpit are reported to unless a switch says otherwise")
  public void theTwoSwitchesAreRead() {

    final var byDefault = read(ConfigurationFixture.aConfiguredApplication(), false);
    assertTrue(byDefault.isUserTasksEnabled());
    assertTrue(byDefault.isWorkflowListEnabled());

    final var switchedOff = read(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("user-tasks-enabled", "false")
            .with("workflow-list-enabled", "false"),
        false);
    assertFalse(switchedOff.isUserTasksEnabled());
    assertFalse(switchedOff.isWorkflowListEnabled());

    final var defects = defectsOf(
        ConfigurationFixture.aConfiguredApplication().with("user-tasks-enabled", "sometimes"),
        false);
    assertTrue(defects.contains("vanillabp.cockpit.user-tasks-enabled"), defects);
    assertTrue(defects.contains("'true' or 'false'"), defects);

  }

  @Test
  @DisplayName("A complete Kafka configuration is read, including free-form producer settings")
  public void kafkaIsRead() {

    final var configuration = read(
        ConfigurationFixture
            .aConfiguredApplication()
            .without("rest.base-url")
            .with("kafka.bootstrap-servers", "broker:9092")
            .with("kafka.topics.user-task", "user-task")
            .with("kafka.topics.workflow", "workflow")
            .with("kafka.topics.workflow-module", "workflow-module")
            .with("kafka.properties.security.protocol", "SSL"),
        false);

    assertNull(configuration.getRest());
    assertNotNull(configuration.getKafka());
    assertEquals("broker:9092", configuration.getKafka().bootstrapServers());
    assertEquals("user-task", configuration.getKafka().userTaskTopic());
    assertEquals(
        "SSL", configuration.getKafka().producerProperties().get("security.protocol"));

  }

  @Test
  @DisplayName("Without a transport the application is told about both of them")
  public void neitherTransportNamesBoth() {

    final var defects = defectsOf(
        ConfigurationFixture.aConfiguredApplication().without("rest.base-url"), false);

    assertTrue(defects.contains("vanillabp.cockpit.rest.base-url"), defects);
    assertTrue(defects.contains("vanillabp.cockpit.kafka.bootstrap-servers"), defects);
    assertTrue(defects.contains("vanillabp.cockpit.kafka.topics.user-task"), defects);

  }

  @Test
  @DisplayName("With both transports the application is told to remove one")
  public void bothTransportsAreRefused() {

    final var defects = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("kafka.bootstrap-servers", "broker:9092")
            .with("kafka.topics.user-task", "user-task")
            .with("kafka.topics.workflow", "workflow")
            .with("kafka.topics.workflow-module", "workflow-module"),
        false);

    assertTrue(defects.contains("reported twice"), defects);
    assertTrue(defects.contains("rest.base-url"), defects);

  }

  @Test
  @DisplayName("Without a transport the application is told that it can bring one itself")
  public void neitherTransportNamesTheOwnWayAsWell() {

    final var defects = defectsOf(
        ConfigurationFixture.aConfiguredApplication().without("rest.base-url"), false);

    assertTrue(defects.contains(BusinessCockpitTransport.class.getName()), defects);

  }

  @Test
  @DisplayName("An application bringing its own transport needs neither of the shipped ones")
  public void anOwnTransportNeedsNeitherShippedTransport(
      final CapturedOutput output) {

    final var configuration = assertDoesNotThrow(
        () -> read(
            ConfigurationFixture.aConfiguredApplication().without("rest.base-url"), false, true));

    assertNull(configuration.getRest());
    assertNull(configuration.getKafka());
    assertTrue(configuration.isTransportProvidedByTheApplication());

    final var reported = output.getAll();
    assertTrue(reported.contains(BusinessCockpitTransport.class.getName()), reported);
    assertTrue(reported.contains("vanillabp.cockpit.rest.base-url"), reported);
    assertTrue(reported.contains("vanillabp.cockpit.kafka.bootstrap-servers"), reported);

  }

  @Test
  @DisplayName("An own transport next to a configured one says which key stays unread")
  public void anOwnTransportSaysWhichKeyStaysUnread(
      final CapturedOutput output) {

    assertDoesNotThrow(
        () -> read(ConfigurationFixture.aConfiguredApplication(), false, true));

    final var reported = output.getAll();
    assertTrue(reported.contains("vanillabp.cockpit.rest.base-url"), reported);
    assertTrue(reported.contains("is not read by the adapter itself"), reported);
    assertTrue(reported.contains("wraps the shipped one"), reported);

  }

  @Test
  @DisplayName("Both shipped transports next to an own one are refused all the same")
  public void bothTransportsAreRefusedNextToAnOwnTransport() {

    final var defects = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("kafka.bootstrap-servers", "broker:9092")
            .with("kafka.topics.user-task", "user-task")
            .with("kafka.topics.workflow", "workflow")
            .with("kafka.topics.workflow-module", "workflow-module"),
        false, true);

    assertTrue(defects.contains("wraps a shipped one"), defects);
    assertTrue(defects.contains("vanillabp.cockpit.rest.base-url"), defects);
    assertTrue(defects.contains("vanillabp.cockpit.kafka.bootstrap-servers"), defects);

  }

  @Test
  @DisplayName("Kafka without all three topics names the ones which are missing")
  public void kafkaWithoutTopicsNamesThem() {

    final var defects = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .without("rest.base-url")
            .with("kafka.bootstrap-servers", "broker:9092")
            .with("kafka.topics.user-task", "user-task"),
        false);

    assertTrue(defects.contains("kafka.topics.workflow"), defects);
    assertTrue(defects.contains("kafka.topics.workflow-module"), defects);

  }

  @Test
  @DisplayName("Without templates the BPMN language is mandatory, with templates it is not")
  public void bpmnDescriptionLanguageIsMandatoryWithoutTemplates() {

    final var withoutTemplates = ConfigurationFixture
        .aConfiguredApplication()
        .withoutWorkflowModule("bpmn-description-language");

    final var defects = defectsOf(withoutTemplates, true);
    assertTrue(defects.contains("bpmn-description-language"), defects);
    assertTrue(defects.contains("template-loader-path"), defects);

    final var withTemplates = ConfigurationFixture
        .aConfiguredApplication()
        .withoutWorkflowModule("bpmn-description-language")
        .with("template-loader-path", "file:/tmp/templates");
    assertNull(
        read(withTemplates, true)
            .workflowModule(ConfigurationFixture.WORKFLOW_MODULE)
            .bpmnDescriptionLanguage());

  }

  @Test
  @DisplayName("A template path without a template engine is reported rather than ignored")
  public void templatePathWithoutAnEngineIsReported() {

    final var defects = defectsOf(
        ConfigurationFixture.aConfiguredApplication().with("template-loader-path", "file:/tmp"),
        false);

    assertTrue(defects.contains("org.freemarker:freemarker"), defects);

  }

  @Test
  @DisplayName("A template directory without a prefix is refused, showing both and the value")
  public void aTemplateDirectoryWithoutItsPlaceIsRefused() {

    final var defects = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("template-loader-path", "notification-templates"),
        true);

    assertTrue(defects.contains("vanillabp.cockpit.template-loader-path"), defects);
    assertTrue(defects.contains("'classpath:notification-templates'"), defects);
    assertTrue(defects.contains("'file:notification-templates'"), defects);

  }

  @Test
  @DisplayName("Both classpath spellings and the file one are accepted")
  public void everySpellingOfATemplateDirectoryIsAccepted() {

    for (final var templateDirectory : List
        .of("classpath:templates", "classpath*:/templates/", "file:/tmp/templates")) {
      final var configuration = read(
          ConfigurationFixture
              .aConfiguredApplication()
              .with("template-loader-path", templateDirectory),
          true);
      assertEquals(templateDirectory, configuration.getTemplateLoaderPath());
    }

  }

  @Test
  @DisplayName("Every missing setting of a workflow module is named in one message")
  public void missingWorkflowModuleSettingsAreNamedAtOnce() {

    final var defects = defectsOf(
        ConfigurationFixture
            .anApplication()
            .with("rest.base-url", "http://localhost:8080")
            .withWorkflowModule("workflow-module-uri", "http://localhost:8081"),
        false);

    assertTrue(defects.contains("ui-uri-type"), defects);
    assertTrue(defects.contains("ui-uri-path"), defects);
    assertTrue(defects.contains("i18n-languages"), defects);
    assertTrue(defects.contains("bpmn-description-language"), defects);
    assertTrue(defects.contains("vanillabp.workflow-modules.test-module.cockpit"), defects);

  }

  @Test
  @DisplayName("A workflow module URI which the cockpit cannot call stops the start")
  public void aWorkflowModuleUriWhichIsNoHttpAddressStopsTheStart() {

    for (final var uri : List.of("http://my host:8080", "my-module:8080", "ftp://my-module", "/relative")) {
      final var defects = defectsOf(
          ConfigurationFixture.aConfiguredApplication().withWorkflowModule("workflow-module-uri", uri),
          false);

      assertTrue(
          defects.contains("'vanillabp.workflow-modules.test-module.cockpit.workflow-module-uri' is '"
              + uri
              + "', which is no absolute http or https URI with a host"),
          defects);
    }
    assertDoesNotThrow(() -> read(
        ConfigurationFixture.aConfiguredApplication().withWorkflowModule("workflow-module-uri",
            "https://my-module:8443/base"),
        false));

  }

  @Test
  @DisplayName("A workflow module id which is no plain path segment stops the start")
  public void aWorkflowModuleIdWhichIsNoPlainPathSegmentStopsTheStart() {

    for (final var id : List.of("{x}", "*", "..", "with space")) {
      final var defects = defectsOf(
          ConfigurationFixture.aConfiguredApplication().withWorkflowModuleId(id),
          false);

      assertTrue(defects.contains("The id of the workflow module '"
          + id
          + "' cannot report to the cockpit"), defects);
    }

  }

  @Test
  @DisplayName("A workflow module which says nothing about the cockpit reports nothing")
  public void aSilentWorkflowModuleTakesNoPart() {

    final var configuration = read(
        ConfigurationFixture.anApplication().with("rest.base-url", "http://localhost:8080"),
        false);

    assertFalse(configuration.reportsToTheCockpit(ConfigurationFixture.WORKFLOW_MODULE));
    final var failure = assertThrows(
        IllegalStateException.class,
        () -> configuration.workflowModule(ConfigurationFixture.WORKFLOW_MODULE));
    assertTrue(
        failure
            .getMessage()
            .contains("vanillabp.workflow-modules.test-module.cockpit.workflow-module-uri"),
        failure.getMessage());

  }

  @Test
  @DisplayName("A UI URI type the cockpit never heard of is read all the same")
  public void anUnknownUiUriTypeIsRead() {

    final var configuration = read(
        ConfigurationFixture.aConfiguredApplication().withWorkflowModule("ui-uri-type", "IFRAME"),
        false);

    assertEquals(
        "IFRAME",
        configuration.workflowModule(ConfigurationFixture.WORKFLOW_MODULE).uiUriType());

  }

  @Test
  @DisplayName("A missing UI URI type sends the developer to the user interface and offers no names")
  public void aMissingUiUriTypeSendsTheDeveloperToTheUserInterface() {

    final var defects = defectsOf(
        ConfigurationFixture.aConfiguredApplication().withoutWorkflowModule("ui-uri-type"),
        false);

    assertTrue(defects.contains("ui-uri-type"), defects);
    assertTrue(defects.contains("the name your cockpit user interface expects"), defects);
    assertFalse(defects.contains("EXTERNAL"), defects);
    assertFalse(defects.contains("WEBPACK_MF_REACT"), defects);

  }

  @Test
  @DisplayName("The group hierarchy is read as one list per group")
  public void groupHierarchyIsRead() {

    final var configuration = read(
        ConfigurationFixture
            .aConfiguredApplication()
            .withWorkflowModule("group-hierarchy.TEAM_LEAD", "TEAM_MEMBER, ASSISTANT"),
        false);

    assertEquals(
        List.of("TEAM_MEMBER", "ASSISTANT"),
        List
            .copyOf(
                configuration
                    .workflowModule(ConfigurationFixture.WORKFLOW_MODULE)
                    .groupHierarchy()
                    .get("TEAM_LEAD")));

  }

  @Test
  @DisplayName("A single workflow says what it differs from its module in")
  public void aWorkflowOverridesItsModule() {

    final var configuration = read(
        ConfigurationFixture
            .aConfiguredApplication()
            .withWorkflow("TaxiRide", "i18n-languages", "fr")
            .withWorkflow("TaxiRide", "bpmn-description-language", "fr")
            .withWorkflow("TaxiRide", "template-path", "taxi")
            .withUserTask("TaxiRide", "approve", "template-path", "approval"),
        false);

    final var module = configuration.workflowModule(ConfigurationFixture.WORKFLOW_MODULE);
    assertEquals(List.of("fr"), module.i18nLanguages("TaxiRide"));
    assertEquals("fr", module.bpmnDescriptionLanguage("TaxiRide"));
    assertEquals("taxi", module.templatePathOfWorkflow("TaxiRide"));
    assertEquals("approval", module.templatePathOfUserTask("TaxiRide", "approve"));

    // every other workflow, and every other task of this one, keeps what the module says
    assertEquals(List.of("en", "de"), module.i18nLanguages("Delivery"));
    assertEquals("en", module.bpmnDescriptionLanguage("Delivery"));
    assertEquals("Delivery", module.templatePathOfWorkflow("Delivery"));
    assertEquals("decide", module.templatePathOfUserTask("TaxiRide", "decide"));

  }

  @Test
  @DisplayName("A workflow may say what its module left out, as in version 1")
  public void aWorkflowMaySayWhatItsModuleLeftOut() {

    final var everyWorkflowSaysIt = ConfigurationFixture
        .aConfiguredApplication()
        .withoutWorkflowModule("i18n-languages")
        .withoutWorkflowModule("bpmn-description-language")
        .withWorkflow("TaxiRide", "i18n-languages", "fr")
        .withWorkflow("TaxiRide", "bpmn-description-language", "fr");

    final var configuration = read(everyWorkflowSaysIt, false);
    final var module = configuration.workflowModule(ConfigurationFixture.WORKFLOW_MODULE);
    assertEquals(List.of("fr"), module.i18nLanguages("TaxiRide"));
    assertDoesNotThrow(
        () -> configuration
            .validateWhatTheWorkflowsHaveToSay(
                ConfigurationFixture.WORKFLOW_MODULE, List.of("TaxiRide")));

    // the module holds a second process, and that one sets nothing
    final var deployed = assertThrows(
        IllegalStateException.class,
        () -> configuration
            .validateWhatTheWorkflowsHaveToSay(
                ConfigurationFixture.WORKFLOW_MODULE, List.of("TaxiRide", "Delivery")))
        .getMessage();
    assertTrue(
        deployed
            .contains(
                "vanillabp.workflow-modules.test-module.workflows.Delivery.cockpit.i18n-languages"),
        deployed);

    // a workflow which sets one of the two leaves the other one to the module
    final var oneWorkflowIsSilent = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .withoutWorkflowModule("i18n-languages")
            .withWorkflow("TaxiRide", "bpmn-description-language", "fr"),
        false);
    assertTrue(
        oneWorkflowIsSilent
            .contains("vanillabp.workflow-modules.test-module.cockpit.i18n-languages"),
        oneWorkflowIsSilent);
    assertTrue(
        oneWorkflowIsSilent
            .contains(
                "vanillabp.workflow-modules.test-module.workflows.<process>.cockpit.i18n-languages"),
        oneWorkflowIsSilent);

  }

  @Test
  @DisplayName("A user task said something although its workflow said nothing")
  public void aUserTaskWithoutAWorkflowSection() {

    final var configuration = read(
        ConfigurationFixture
            .aConfiguredApplication()
            .withUserTask("TaxiRide", "approve", "template-path", "approval"),
        false);

    final var module = configuration.workflowModule(ConfigurationFixture.WORKFLOW_MODULE);
    assertEquals("approval", module.templatePathOfUserTask("TaxiRide", "approve"));
    assertEquals("TaxiRide", module.templatePathOfWorkflow("TaxiRide"));

  }

  @Test
  @DisplayName("The REST client's timeouts, proxy, truststore and OAuth flow are read")
  public void theRestClientIsConfigured() {

    final var configuration = read(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.connect-timeout", "PT1.5S")
            .with("rest.read-timeout", "PT20S")
            .with("rest.proxy.host", "proxy.internal")
            .with("rest.proxy.port", "3128")
            .with("rest.proxy.username", "walter")
            .with("rest.proxy.password", "secret")
            .with("rest.verify-ssl", "false")
            .with("rest.authentication.oauth.base-url", "http://localhost:9000/token")
            .with("rest.authentication.oauth.client-id", "taxi-ride")
            .with("rest.authentication.oauth.client-secret", "s3cret")
            .with("rest.authentication.oauth.basic", "true"),
        false);

    final var rest = configuration.getRest();
    assertEquals(Duration.ofMillis(1500), rest.connectTimeout());
    assertEquals(Duration.ofSeconds(20), rest.readTimeout());
    assertEquals("proxy.internal", rest.proxy().host());
    assertEquals(3128, rest.proxy().port());
    assertTrue(rest.proxy().authenticates());
    assertFalse(rest.verifySsl());
    assertEquals("taxi-ride", rest.oauth().clientId());
    assertTrue(rest.oauth().clientInAuthorizationHeader());
    assertTrue(rest.needsAClientOfItsOwn());

  }

  @Test
  @DisplayName("The timeouts are what version 1 waited when nothing is configured")
  public void timeoutsKeepTheirVersionOneDefaults() {

    final var byDefault = read(ConfigurationFixture.aConfiguredApplication(), false).getRest();
    assertEquals(Duration.ofMillis(1500), byDefault.connectTimeout());
    assertEquals(Duration.ofMillis(10000), byDefault.readTimeout());

  }

  @Test
  @DisplayName("A timeout as version 1 wrote it is refused with the ISO form of its milliseconds")
  public void aTimeoutAsVersionOneWroteItIsRefused() {

    final var defects = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.connect-timeout", "2000")
            .with("rest.read-timeout", "20000"),
        false);

    assertTrue(defects.contains(
        "'vanillabp.cockpit.rest.connect-timeout' is 2000, a number without a unit."), defects);
    assertTrue(defects.contains(
        "Write an ISO-8601 duration: 'PT2S' if you meant 2000 milliseconds, or 'PT33M20S' if you meant 2000 seconds."),
        defects);
    assertTrue(defects.contains(
        "Write an ISO-8601 duration: 'PT20S' if you meant 20000 milliseconds, or 'PT5H33M20S' if you meant 20000 seconds."),
        defects);

  }

  @Test
  @DisplayName("A timeout in the short form of a platform is refused with its ISO form")
  public void aTimeoutInAShortFormIsRefused() {

    final var defects = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.connect-timeout", "1500ms")
            .with("rest.authentication.oauth.base-url", "http://localhost:9000/token")
            .with("rest.authentication.oauth.client-id", "taxi-ride")
            .with("rest.authentication.oauth.client-secret", "s3cret")
            .with("rest.authentication.oauth.read-timeout", "2m"),
        false);

    assertTrue(defects.contains(
        "'vanillabp.cockpit.rest.connect-timeout' is '1500ms'. Write it as an ISO-8601 duration: 'PT1.5S'."), defects);
    assertTrue(defects.contains(
        "'vanillabp.cockpit.rest.authentication.oauth.read-timeout' is '2m'. Write it as an ISO-8601 duration: 'PT2M'."),
        defects);

  }

  @Test
  @DisplayName("An empty timeout is refused, because only a timeout which is not set keeps the default")
  public void anEmptyTimeoutIsRefused() {

    final var defects = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.connect-timeout", "")
            .with("rest.read-timeout", "   ")
            .with("rest.authentication.oauth.base-url", "http://localhost:9000/token")
            .with("rest.authentication.oauth.client-id", "taxi-ride")
            .with("rest.authentication.oauth.client-secret", "s3cret")
            .with("rest.authentication.oauth.connect-timeout", "")
            .with("rest.authentication.oauth.read-timeout", "  "),
        false);

    for (final var key : List.of(
        "vanillabp.cockpit.rest.connect-timeout", "vanillabp.cockpit.rest.authentication.oauth.connect-timeout")) {
      assertTrue(defects.contains("'"
          + key
          + "' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT1.5S'."),
          defects);
    }
    for (final var key : List.of(
        "vanillabp.cockpit.rest.read-timeout", "vanillabp.cockpit.rest.authentication.oauth.read-timeout")) {
      assertTrue(defects.contains("'"
          + key
          + "' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT10S'."),
          defects);
    }

  }

  @Test
  @DisplayName("A timeout of zero or less is refused, because a client which waits no time reaches nothing")
  public void aTimeoutOfZeroIsRefused() {

    final var defects = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.connect-timeout", "PT0S")
            .with("rest.read-timeout", "-PT1S"),
        false);

    assertTrue(
        defects.contains(
            "'vanillabp.cockpit.rest.connect-timeout' is 'PT0S', which is zero. Write one millisecond or longer, such as 'PT5S'."),
        defects);
    assertTrue(defects.contains("'vanillabp.cockpit.rest.read-timeout' is '-PT1S', which is negative."), defects);

  }

  @Test
  @DisplayName("The token client is configured for itself, not from the cockpit server's client")
  public void theTokenClientHasItsOwnConnection() {

    final var oauth = read(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.connect-timeout", "PT5S")
            .with("rest.proxy.host", "cockpit-proxy.internal")
            .with("rest.proxy.port", "3128")
            .with("rest.authentication.oauth.base-url", "http://localhost:9000/token")
            .with("rest.authentication.oauth.client-id", "taxi-ride")
            .with("rest.authentication.oauth.client-secret", "s3cret")
            .with("rest.authentication.oauth.connect-timeout", "PT0.5S")
            .with("rest.authentication.oauth.verify-ssl", "false")
            .with("rest.authentication.oauth.proxy.host", "token-proxy.internal")
            .with("rest.authentication.oauth.proxy.port", "8080"),
        false).getRest().oauth();

    assertEquals(Duration.ofMillis(500), oauth.connectTimeout());
    assertEquals(Duration.ofMillis(10000), oauth.readTimeout());
    assertEquals("token-proxy.internal", oauth.proxy().host());
    assertEquals(8080, oauth.proxy().port());
    assertFalse(oauth.verifySsl());

  }

  @Test
  @DisplayName("A timeout which is no span of time is refused with an example of the ISO form")
  public void aBrokenTimeoutShowsTheIsoForm() {

    final var defects = defectsOf(
        ConfigurationFixture.aConfiguredApplication().with("rest.read-timeout", "soon"), false);

    assertTrue(defects.contains("'vanillabp.cockpit.rest.read-timeout' is 'soon', which is no ISO-8601 duration."),
        defects);
    assertTrue(defects.contains("'PT5S' for five seconds"), defects);

  }

  @Test
  @DisplayName("A basic authentication is sent where version 1's switch says so")
  public void basicAuthenticationIsSwitchedOn() {

    final var rest = read(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.authentication.basic", "true")
            .with("rest.authentication.username", "cockpit")
            .with("rest.authentication.password", "s3cret"),
        false).getRest();

    assertTrue(rest.authenticates());
    assertEquals("cockpit", rest.username());

  }

  @Test
  @DisplayName("A user name without the switch, and the switch without a user name, are reported")
  public void anIncompleteBasicAuthenticationIsReported() {

    final var withoutTheSwitch = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.authentication.username", "cockpit"),
        false);
    assertTrue(withoutTheSwitch.contains("vanillabp.cockpit.rest.authentication.basic"),
        withoutTheSwitch);

    final var withoutAUser = defectsOf(
        ConfigurationFixture.aConfiguredApplication().with("rest.authentication.basic", "true"),
        false);
    assertTrue(withoutAUser.contains("vanillabp.cockpit.rest.authentication.username"),
        withoutAUser);

  }

  @Test
  @DisplayName("A proxy without a port, and a port without a proxy, are both reported")
  public void anIncompleteProxyIsReported() {

    assertTrue(
        defectsOf(
            ConfigurationFixture
                .aConfiguredApplication()
                .with("rest.proxy.host", "proxy.internal"),
            false).contains("rest.proxy.port"),
        "a proxy without a port");
    assertTrue(
        defectsOf(
            ConfigurationFixture.aConfiguredApplication().with("rest.proxy.port", "3128"),
            false).contains("rest.proxy.host"),
        "a port without a proxy");

  }

  @Test
  @DisplayName("A truststore which cannot be read ends the boot rather than the first report")
  public void anUnreadableTruststoreIsReported() {

    final var defects = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.ssl-truststore-filename", "/nowhere/cockpit.p12")
            .with("rest.ssl-truststore-password", "changeit"),
        false);

    assertTrue(defects.contains("/nowhere/cockpit.p12"), defects);
    assertTrue(defects.contains("running container"), defects);

  }

  @Test
  @DisplayName("A client-credentials flow missing a half, and one next to a user name, are refused")
  public void anIncompleteOauthFlowIsReported() {

    final var halfConfigured = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.authentication.oauth.base-url", "http://localhost:9000/token")
            .with("rest.authentication.oauth.client-id", "taxi-ride"),
        false);
    assertTrue(halfConfigured.contains("rest.authentication.oauth.client-secret"), halfConfigured);

    final var withoutTheServer = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.authentication.oauth.client-id", "taxi-ride"),
        false);
    assertTrue(withoutTheServer.contains("rest.authentication.oauth.base-url"), withoutTheServer);

    final var twoWays = defectsOf(
        ConfigurationFixture
            .aConfiguredApplication()
            .with("rest.authentication.basic", "true")
            .with("rest.authentication.username", "cockpit")
            .with("rest.authentication.oauth.base-url", "http://localhost:9000/token")
            .with("rest.authentication.oauth.client-id", "taxi-ride")
            .with("rest.authentication.oauth.client-secret", "s3cret"),
        false);
    assertTrue(twoWays.contains("bearer token"), twoWays);

  }

  @Test
  @DisplayName("Asking for a workflow module nobody configured names the ones which are")
  public void unknownWorkflowModuleNamesTheKnownOnes() {

    final var configuration = read(ConfigurationFixture.aConfiguredApplication(), false);

    final var message = assertThrows(
        IllegalStateException.class,
        () -> configuration.workflowModule("nowhere")).getMessage();
    assertTrue(message.contains(ConfigurationFixture.WORKFLOW_MODULE), message);

  }

}
