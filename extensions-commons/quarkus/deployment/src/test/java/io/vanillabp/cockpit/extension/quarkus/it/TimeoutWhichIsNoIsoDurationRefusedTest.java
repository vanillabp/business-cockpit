package io.vanillabp.cockpit.extension.quarkus.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A timeout without a unit, or in the short form of a platform, ends the start. Quarkus would read
 * <code>1500</code> as seconds and Spring Boot as milliseconds, so the extension reads neither
 * and shows the ISO-8601 form instead. This is the twin of the Spring Boot boot which writes the
 * same values.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TimeoutWhichIsNoIsoDurationRefusedTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(
          jar -> jar
              .addAsResource("timeout-no-iso-duration.yaml", "application.yaml")
              .addAsResource("test-module/processes/dummy/TestProcess.bpmn")
              .addAsResource(
                  "workflow-module-descriptor/workflow-module", "META-INF/workflow-module")
              .addClass(TestAggregate.class)
              .addClass(TestAggregatePersistence.class)
              .addClass(TestWorkflowService.class)
              .addClass(TestBpmsBridge.class)
              .addClass(TestWorkflowAwareness.class)
              .addClass(TestWorkflowModuleDetails.class))
      .assertException(failure -> {
        final var messages = new StringBuilder();
        for (var cause = failure; cause != null; cause = cause.getCause()) {
          messages.append(cause.getMessage()).append('\n');
        }
        final var message = messages.toString();
        assertTrue(message.contains(
            "'vanillabp.cockpit.rest.connect-timeout' is 1500, a number without a unit."), message);
        assertTrue(message.contains(
            "Write an ISO-8601 duration: 'PT1.5S' if you meant 1500 milliseconds, or 'PT25M' if you meant 1500 seconds."),
            message);
        assertTrue(message.contains(
            "'vanillabp.cockpit.rest.read-timeout' is '10s'. Write it as an ISO-8601 duration: 'PT10S'."), message);
      });

  @Test
  @DisplayName("A timeout without a unit or in a short form ends the start and shows the ISO form")
  public void theApplicationDoesNotStart() {

    // the assertion is the one the extension above makes. This application never runs

  }

}
