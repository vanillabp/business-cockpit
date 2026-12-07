package io.vanillabp.cockpit.extension.quarkus.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * An empty timeout ends the start. MicroProfile Config treats an empty value as missing, so the
 * extension reads the raw value as well, and only a timeout which is not set keeps the default.
 * This is the twin of the Spring Boot boot which writes the same values.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TimeoutWhichIsEmptyRefusedTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(
          jar -> jar
              .addAsResource("timeout-empty.yaml", "application.yaml")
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
        for (final var key : new String[]{
            "vanillabp.cockpit.rest.connect-timeout", "vanillabp.cockpit.rest.authentication.oauth.connect-timeout"
        }) {
          assertTrue(message.contains("'"
              + key
              + "' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT1.5S'."),
              message);
        }
        assertTrue(message.contains("'vanillabp.cockpit.rest.read-timeout' is empty. Write an ISO-8601 duration "
            + "such as 'PT5S', or remove the key to keep the default 'PT10S'."), message);
      });

  @Test
  @DisplayName("An empty timeout ends the start and does not keep the default")
  public void theApplicationDoesNotStart() {

    // the assertion is the one the extension above makes. This application never runs

  }

}
