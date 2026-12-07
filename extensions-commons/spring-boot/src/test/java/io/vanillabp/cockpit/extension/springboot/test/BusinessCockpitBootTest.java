package io.vanillabp.cockpit.extension.springboot.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

import io.vanillabp.cockpit.extension.BusinessCockpitExtension;
import io.vanillabp.cockpit.extension.config.ConfigurationKeys;
import io.vanillabp.cockpit.extension.springboot.bridges.BridgesOfASecondBpms;
import io.vanillabp.cockpit.extension.springboot.broken.BrokenApplication;
import io.vanillabp.cockpit.extension.springboot.brokenparts.OverlappingVersionsProviderService;
import io.vanillabp.cockpit.extension.springboot.brokenparts.ProxiedOverlappingVersionsService;
import io.vanillabp.cockpit.extension.springboot.brokenparts.TwiceServingProviderService;
import io.vanillabp.cockpit.extension.springboot.brokenparts.TwoMethodsForEveryUserTaskService;
import io.vanillabp.cockpit.extension.springboot.hierarchy.ChangingGroupHierarchy;
import io.vanillabp.cockpit.extension.springboot.writinghandler.ExtensionWithAWritingHandler;
import io.vanillabp.cockpit.extension.transport.BusinessCockpitTransport;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the application is told while it starts.
 * <p>
 * Most of these boots are meant to fail. A defect the extension can see at startup is refused
 * there and not when the first event arrives, and the message names the method to change. The
 * last boot is meant to succeed although the cockpit server is unreachable. A workflow module
 * which cannot start because a reporting server is down would be the worse failure of the two.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
public class BusinessCockpitBootTest {

  private static String failureOfBooting(
      final String databaseName,
      final Class<?>... sources) {

    return failureOfBooting(databaseName, new String[0], sources);

  }

  private static String failureOfBooting(
      final String databaseName,
      final String[] properties,
      final Class<?>... sources) {

    final var failure = assertThrows(
        Exception.class,
        () -> new SpringApplicationBuilder(sources)
            .web(WebApplicationType.NONE)
            .properties(
                "spring.datasource.url=jdbc:h2:mem:%s;DB_CLOSE_DELAY=-1".formatted(databaseName),
                "vanillabp.cockpit.rest.base-url=http://localhost:1")
            .properties(properties)
            .run()
            .close());
    // every message of the chain. VanillaBP's own scan refuses what an extension refuses. It
    // names the annotation, the class and the method before what the extension said. So the two
    // parts of the answer are in two exceptions
    final var messages = new StringBuilder();
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      messages.append(cause.getMessage()).append('\n');
    }
    return messages.toString();

  }

  /**
   * How deep a line is indented.
   *
   * @param line A line of the output
   * @return The number of whitespace characters the line starts with
   */
  private static int indentationOf(
      final String line) {

    return line.length() - line.stripLeading().length();

  }

  /**
   * What the boot said, cut into blocks.
   * <p>
   * VanillaBP writes a startup finding as a subject line with an indented body below it. So the
   * extension and the aggregate the finding names are not on the same line. A block here is a
   * line plus every line below it which is indented deeper, joined into one string. That is
   * enough to read a finding as a whole. The platform may still indent the body differently, add
   * lines to it or write the finding on a single line again.
   *
   * @param reported Everything the boot wrote
   * @return One block per line of the output, the first line of each block included
   */
  private static Stream<String> blocksOf(
      final String reported) {

    final var lines = reported.lines().toList();
    final var blocks = new ArrayList<String>(lines.size());
    for (int first = 0; first < lines.size(); first++) {
      final var block = new StringBuilder(lines.get(first).strip());
      final var depth = indentationOf(lines.get(first));
      for (int below = first + 1; below < lines.size(); below++) {
        if (indentationOf(lines.get(below)) <= depth) {
          break;
        }
        block.append(' ').append(lines.get(below).strip());
      }
      blocks.add(block.toString());
    }
    return blocks.stream();

  }

  /**
   * The blocks of the boot's output which name all of the given texts.
   *
   * @param reported Everything the boot wrote
   * @param names The texts a block has to carry to be one the caller looks for
   * @return The matching blocks
   */
  private static List<String> blocksNaming(
      final String reported,
      final String... names) {

    return blocksOf(reported)
        .filter(block -> Stream.of(names).allMatch(block::contains))
        .toList();

  }

  @Test
  @DisplayName("Two providers of one task whose versions overlap are refused, naming both")
  public void overlappingVersionsAreRefusedNamingBothMethods() {

    final var message = failureOfBooting(
        "cockpit-broken-version", BrokenApplication.class,
        OverlappingVersionsProviderService.class);

    assertTrue(message.contains("approveUpToTheThird"), message);
    assertTrue(message.contains("approveFromTheThird"), message);
    // the ranges belong in the message: which of the two to narrow is what the developer has
    // to decide, and they cannot decide it without reading both
    assertTrue(message.contains("1-3"), message);
    assertTrue(message.contains(">2"), message);

  }

  @Test
  @DisplayName("A details provider is found behind a JDK proxy, too")
  public void aProxiedServiceIsScannedAsWell() {

    final var message = failureOfBooting(
        "cockpit-broken-proxied",
        new String[]{
            // the usual way to get a JDK proxy is an interface plus @Transactional. The TYPE of
            // the bean then says nothing about the class the application wrote
            "spring.aop.proxy-target-class=false"
        },
        BrokenApplication.class, ProxiedOverlappingVersionsService.class);

    assertTrue(message.contains("approveUpToTheThird"), message);
    assertTrue(message.contains("approveFromTheThird"), message);

  }

  @Test
  @DisplayName("A details provider which is not public is named while booting")
  public void aDetailsProviderNobodySeesIsReported(
      final CapturedOutput output) {

    try (var ignored = new SpringApplicationBuilder(TestApplication.class)
        .web(WebApplicationType.NONE)
        .properties(
            "spring.datasource.url=jdbc:h2:mem:cockpit-nobody-sees;DB_CLOSE_DELAY=-1",
            "vanillabp.cockpit.rest.base-url=http://localhost:1")
        .run()) {

      final var reported = output.getAll();

      assertTrue(reported.contains("which VanillaBP does not see"), reported);
      assertTrue(reported.contains(TestWorkflowService.class.getName()), reported);
      assertTrue(reported.contains("@UserTaskDetailsProvider"), reported);
      assertTrue(reported.contains("unseenByTheScan"), reported);
      assertTrue(reported.contains("Make the method public"), reported);

    }

  }

  @Test
  @DisplayName("A boot with details providers says nothing about a second writer")
  public void theDetailsProvidersBringNoSecondWriter(
      final CapturedOutput output) {

    try (var ignored = new SpringApplicationBuilder(TestApplication.class)
        .web(WebApplicationType.NONE)
        .properties(
            "spring.datasource.url=jdbc:h2:mem:cockpit-reading-providers;DB_CLOSE_DELAY=-1",
            "vanillabp.cockpit.rest.base-url=http://localhost:1")
        .run()) {

      final var aboutTheCase = blocksNaming(
          output.getAll(),
          ConfigurationKeys.EXTENSION_ID,
          TestAggregate.class.getName());

      assertTrue(
          aboutTheCase.isEmpty(),
          "the boot warned about the aggregate of a details provider: "
              + aboutTheCase);

    }

  }

  @Test
  @DisplayName("A handler which may write is still named while booting")
  public void aHandlerWhichMayWriteIsStillReported(
      final CapturedOutput output) {

    try (var ignored = new SpringApplicationBuilder(
        TestApplication.class, ExtensionWithAWritingHandler.class)
        .web(WebApplicationType.NONE)
        .properties(
            "spring.datasource.url=jdbc:h2:mem:cockpit-second-writer;DB_CLOSE_DELAY=-1",
            "vanillabp.cockpit.rest.base-url=http://localhost:1")
        .run()) {

      final var reported = blocksNaming(
          output.getAll(),
          ExtensionWithAWritingHandler.EXTENSION_ID,
          TestAggregate.class.getName())
          .stream()
          .findFirst()
          .orElseThrow(
              () -> new AssertionError(
                  "nothing was said about the second writer that extension brings: "
                      + output.getAll()));

      // a developer needs the way out from the finding, and the way out is a version attribute
      // on the case. See decision 20 in the repository's DECISIONS.md for why this warning comes
      // from VanillaBP and not from this extension
      assertTrue(reported.contains("version attribute"), reported);

    }

  }

  @Test
  @DisplayName("Two details providers claiming one user task are refused")
  public void twoProvidersOfOneUserTaskAreRefused() {

    final var message = failureOfBooting(
        "cockpit-broken-keys", BrokenApplication.class, TwiceServingProviderService.class);

    assertTrue(message.contains("approve"), message);
    assertTrue(message.contains(TwiceServingProviderService.class.getSimpleName()), message);

  }

  @Test
  @DisplayName("Two details providers claiming every user task are refused, naming both")
  public void twoProvidersOfEveryUserTaskAreRefused() {

    final var message = failureOfBooting(
        "cockpit-broken-every-task", BrokenApplication.class,
        TwoMethodsForEveryUserTaskService.class);

    assertTrue(message.contains("everyTaskByItsTaskDefinition"), message);
    assertTrue(message.contains("everyTaskByItsElementId"), message);
    assertTrue(message.contains(TwoMethodsForEveryUserTaskService.class.getSimpleName()), message);

  }

  @Test
  @DisplayName("A BPMS half registered as one list of bridges serves its adapter")
  public void bridgesRegisteredAsAListAreCollected() {

    try (var application = new SpringApplicationBuilder(
        TestApplication.class, BridgesOfASecondBpms.class)
        .web(WebApplicationType.NONE)
        .properties(
            "spring.datasource.url=jdbc:h2:mem:cockpit-bridge-list;DB_CLOSE_DELAY=-1",
            "vanillabp.cockpit.rest.base-url=http://localhost:1")
        .run()) {

      final var extension = application.getBean(BusinessCockpitExtension.class);

      assertEquals(
          BridgesOfASecondBpms.ADAPTER_ID,
          extension.bridgeOf(BridgesOfASecondBpms.ADAPTER_ID).adapterId(),
          "the bridge of the list serves its adapter");
      assertEquals(
          RecordingBpmsBridge.ADAPTER_ID,
          extension.bridgeOf(RecordingBpmsBridge.ADAPTER_ID).adapterId(),
          "and the bridge registered as a bean of its own still does");

    }

  }

  @Test
  @DisplayName("Without a transport the boot names both keys and the way of bringing one")
  public void withoutATransportBothKeysAndTheOwnWayAreNamed() {

    final var message = failureOfBooting(
        "cockpit-without-a-transport",
        new String[]{
            // the properties of the builder are default properties, and the module's own
            // application.yaml wins over them. So an extra file empties the key this yaml sets
            "spring.config.additional-location=classpath:/without-a-transport/"
        },
        TestApplication.class);

    assertTrue(message.contains("vanillabp.cockpit.rest.base-url"), message);
    assertTrue(message.contains("vanillabp.cockpit.kafka.bootstrap-servers"), message);
    assertTrue(message.contains(BusinessCockpitTransport.class.getName()), message);

  }

  @Test
  @DisplayName("With both transports and no own one the boot still says to remove one")
  public void withBothTransportsOneIsToBeRemoved() {

    final var message = failureOfBooting(
        "cockpit-with-both-transports",
        new String[]{
            "vanillabp.cockpit.kafka.bootstrap-servers=broker:9092", "vanillabp.cockpit.kafka.topics.user-task=user-task", "vanillabp.cockpit.kafka.topics.workflow=workflow", "vanillabp.cockpit.kafka.topics.workflow-module=workflow-module"
        },
        TestApplication.class);

    assertTrue(message.contains("reported twice"), message);
    assertTrue(message.contains("vanillabp.cockpit.rest.base-url"), message);

  }

  @Test
  @DisplayName("Without an initiator-source the boot names the module, both keys and both answers")
  public void withoutAnInitiatorSourceTheModuleAndBothKeysAreNamed() {

    final var message = failureOfBooting(
        "cockpit-without-an-initiator-source",
        new String[]{
            // the properties of the builder are default properties, and the module's own
            // application.yaml wins over them. So an extra file empties the key this yaml sets
            "spring.config.additional-location=classpath:/without-an-initiator-source/"
        },
        TestApplication.class);

    assertTrue(
        message.contains("vanillabp.workflow-modules.test-module.cockpit.initiator-source"),
        message);
    assertTrue(message.contains("vanillabp.cockpit.initiator-source"), message);
    assertTrue(message.contains("by-application"), message);
    assertTrue(message.contains("system"), message);
    // why it is worth ending a boot over: the value cannot be added to a case afterwards
    assertTrue(message.contains("for good"), message);

  }

  @Test
  @DisplayName("A group hierarchy from a bean and from the key ends the boot, and both are named")
  public void aGroupHierarchyFromABeanAndTheKeyIsRefused() {

    // the test application configures group-hierarchy, and the extra class brings the bean
    final var message = failureOfBooting(
        "cockpit-two-group-hierarchies", TestApplication.class, ChangingGroupHierarchy.class);

    assertTrue(
        message.contains("vanillabp.workflow-modules.test-module.cockpit.group-hierarchy"),
        message);
    assertTrue(message.contains(ChangingGroupHierarchy.class.getName()), message);

  }

  // the boots below which are meant to fail use the application without a workflow service. A
  // failed boot of the test application names its aggregate, and the test above reads every
  // line the class wrote, so it would take that line for a warning about a second writer

  @Test
  @DisplayName("A neutral key at the place per adapter ends the start and names its place")
  public void aNeutralKeyAtTheAdapterEndsTheStart() {

    final var message = failureOfBooting(
        "cockpit-neutral-key-at-the-adapter",
        new String[]{
            "vanillabp.adapters.test.cockpit.template-loader-path=classpath:/templates"
        },
        BrokenApplication.class);

    assertTrue(message.contains("vanillabp.adapters.test.cockpit.template-loader-path"), message);
    assertTrue(message.contains("'vanillabp.cockpit.template-loader-path'"), message);

  }

  @Test
  @DisplayName("A key of a user task below 'tasks' ends the start and names its place, as on Quarkus")
  public void aKeyOfAUserTaskBelowTasksEndsTheStart() {

    final var message = failureOfBooting(
        "cockpit-user-task-below-tasks",
        new String[]{
            "vanillabp.workflow-modules.test-module.workflows.TestWorkflow.tasks.approve.cockpit.template-path=approve"
        },
        BrokenApplication.class);

    assertTrue(
        message.contains(
            "vanillabp.workflow-modules.test-module.workflows.TestWorkflow.tasks.approve.cockpit.template-path"),
        message);
    assertTrue(
        message
            .contains(
                "'vanillabp.workflow-modules.test-module.workflows.TestWorkflow.user-tasks.approve.cockpit.template-path'"),
        message);

  }

  @Test
  @DisplayName("A key of a BPMS half below the level it is read at ends the start in the words of the core")
  public void aKeyOfABpmsHalfAtTheWrongLevelEndsTheStart() {

    final var message = failureOfBooting(
        "cockpit-key-at-the-wrong-level",
        new String[]{
            "vanillabp.workflow-modules.test-module.adapters.test.cockpit.%s=PT1M"
                .formatted(DummyAdapterCockpitKeys.KEY)
        },
        BrokenApplication.class);

    assertTrue(
        message.contains("The Business Cockpit adapter for 'dummy' reads '%s' at the adapter, but it is configured at:"
            .formatted(DummyAdapterCockpitKeys.KEY)),
        message);
    assertTrue(
        message.contains("vanillabp.adapters.<adapter-id>.cockpit.%s: PT1M".formatted(DummyAdapterCockpitKeys.KEY)),
        message);

  }

  @Test
  @DisplayName("A key of a BPMS half at the level it is read at lets the application start")
  public void aKeyOfABpmsHalfAtItsLevelLetsTheApplicationStart() {

    try (var application = new SpringApplicationBuilder(TestApplication.class)
        .web(WebApplicationType.NONE)
        .properties(
            "spring.datasource.url=jdbc:h2:mem:cockpit-key-at-its-level;DB_CLOSE_DELAY=-1",
            "vanillabp.cockpit.rest.base-url=http://localhost:1",
            "vanillabp.adapters.test.cockpit.%s=PT1M".formatted(DummyAdapterCockpitKeys.KEY))
        .run()) {

      assertNotNull(application.getBean(BusinessCockpitExtension.class));

    }

  }

  @Test
  @DisplayName("A key of version 1 ends the boot and says what became of it, as on Quarkus")
  public void aKeyOfVersionOneIsRefused() {

    final var message = failureOfBooting(
        "cockpit-key-of-version-one",
        new String[]{
            "vanillabp.workflow-modules.test-module.cockpit.group-hierarchy-bean-name=teamHierarchy"
        },
        TestApplication.class);

    assertTrue(
        message.contains("vanillabp.workflow-modules.test-module.cockpit.group-hierarchy-bean-name"),
        message);
    assertTrue(message.contains("key of version 1"), message);
    assertTrue(message.contains("WorkflowModuleGroupHierarchy"), message);

  }

  @Test
  @DisplayName("A misspelled key ends the boot and names the key which was meant")
  public void aMisspelledKeyIsRefused() {

    final var message = failureOfBooting(
        "cockpit-misspelled-key",
        new String[]{
            "vanillabp.cockpit.rest.base-rul=http://localhost:1"
        },
        TestApplication.class);

    assertTrue(message.contains("vanillabp.cockpit.rest.base-rul"), message);
    assertTrue(message.contains("Did you mean 'vanillabp.cockpit.rest.base-url'?"), message);

  }

  @Test
  @DisplayName("A timeout without a unit or in Spring Boot's short form ends the boot, as on Quarkus")
  public void aTimeoutWhichIsNoIsoDurationIsRefused() {

    final var message = failureOfBooting(
        "cockpit-timeout-no-iso-duration",
        new String[]{
            "vanillabp.cockpit.rest.connect-timeout=1500", "vanillabp.cockpit.rest.read-timeout=10s"
        },
        TestApplication.class);

    assertTrue(message.contains(
        "'vanillabp.cockpit.rest.connect-timeout' is 1500, a number without a unit."), message);
    assertTrue(message.contains(
        "Write an ISO-8601 duration: 'PT1.5S' if you meant 1500 milliseconds, or 'PT25M' if you meant 1500 seconds."),
        message);
    assertTrue(message.contains(
        "'vanillabp.cockpit.rest.read-timeout' is '10s'. Write it as an ISO-8601 duration: 'PT10S'."), message);

  }

  @Test
  @DisplayName("An empty timeout ends the boot, as on Quarkus, and does not keep the default")
  public void anEmptyTimeoutIsRefused() {

    final var message = failureOfBooting(
        "cockpit-timeout-empty",
        new String[]{
            "vanillabp.cockpit.rest.connect-timeout=", "vanillabp.cockpit.rest.read-timeout=   "
        },
        TestApplication.class);

    assertTrue(message.contains(
        "'vanillabp.cockpit.rest.connect-timeout' is empty. Write an ISO-8601 duration such as 'PT5S', "
            + "or remove the key to keep the default 'PT1.5S'."),
        message);
    assertTrue(message.contains(
        "'vanillabp.cockpit.rest.read-timeout' is empty. Write an ISO-8601 duration such as 'PT5S', "
            + "or remove the key to keep the default 'PT10S'."),
        message);

  }

  @Test
  @DisplayName("A cockpit server which is down does not keep the application from starting")
  public void anUnreachableCockpitServerStillLetsTheApplicationStart() {

    try (var application = new SpringApplicationBuilder(TestApplication.class)
        .web(WebApplicationType.NONE)
        .properties(
            "spring.datasource.url=jdbc:h2:mem:cockpit-without-a-server;DB_CLOSE_DELAY=-1",
            "vanillabp.cockpit.rest.base-url=http://localhost:1")
        .run()) {

      assertNotNull(
          application.getBean(BusinessCockpitExtension.class));

    }

  }

}
