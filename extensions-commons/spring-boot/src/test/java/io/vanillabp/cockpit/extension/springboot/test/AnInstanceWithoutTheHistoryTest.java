package io.vanillabp.cockpit.extension.springboot.test;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import io.vanillabp.cockpit.extension.outbox.BusinessCockpitOperations;
import io.vanillabp.cockpit.extension.test.support.CockpitServer;
import io.vanillabp.integration.spi.PhaseOperationRegistry;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * An instance of the application whose extension is of version 1.0 dispatches an entry of the history
 * which an instance of a newer version wrote. That happens during a rolling update, and after going
 * back to the old version. The old extension registers no operation of that name, so the test takes
 * it out of VanillaBP's registry. The outbox is the real one of VanillaBP.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
public class AnInstanceWithoutTheHistoryTest {

  private static final String ENTRY = "OPERATION = '%s'".formatted(BusinessCockpitOperations.ADD_HISTORY_ENTRY);

  private static ConfigurableApplicationContext startedOn(
      final String database,
      final int blockAfterAttempts) {

    return new SpringApplicationBuilder(TestApplication.class)
        .web(WebApplicationType.NONE)
        .run(
            "--spring.datasource.url=jdbc:h2:mem:%s;DB_CLOSE_DELAY=-1".formatted(database),
            "--vanillabp.outbox.block-after-attempts="
                + blockAfterAttempts,
            "--vanillabp.cockpit.rest.base-url="
                + CockpitServer.baseUrl());

  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> operationsOf(
      final ConfigurableApplicationContext application) {

    return (Map<String, Object>) ReflectionTestUtils
        .getField(application.getBean(PhaseOperationRegistry.class), "registrations");

  }

  /** Adds an entry and reports a change behind it, both in one transaction. */
  private static void anEntryAndAReport(
      final ConfigurableApplicationContext application,
      final String text) {

    final var workflowService = application.getBean(TestWorkflowService.class);
    final var transactions = application.getBean(TransactionTemplate.class);
    final var aggregate = transactions.execute(status -> {
      final var started = new TestAggregate();
      started.setCustomer("Anna");
      return workflowService.processes().startWorkflow(started);
    });
    transactions.executeWithoutResult(status -> {
      workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", text));
      workflowService.businessCockpit().aggregateChanged(aggregate);
    });

  }

  private static Map<String, Object> theEntry(
      final JdbcTemplate outbox) {

    return outbox
        .queryForMap("SELECT STATUS, ATTEMPTS, LAST_FAILURE FROM VANILLABP_PHASE_TWO_OUTBOX WHERE "
            + ENTRY);

  }

  @Test
  @DisplayName("During a rolling update an entry waits in the outbox until an instance which knows it takes it")
  public void anEntryWaitsForANewInstance() {

    try (var application = startedOn("cockpit-rolling-update", 50)) {
      CockpitServer.forgetRequests();
      final var outbox = application.getBean(JdbcTemplate.class);
      final var operations = operationsOf(application);
      final var ofTheNewVersion = operations.remove(BusinessCockpitOperations.ADD_HISTORY_ENTRY);

      anEntryAndAReport(application, "written by a new instance");

      CockpitServer.awaitRequestOf("/workflow/workflow-1/updated", "\"Anna\"");
      await()
          .atMost(Duration.ofSeconds(20))
          .until(() -> ((Number) theEntry(outbox).get("ATTEMPTS")).intValue() >= 2);
      assertTrue(CockpitServer.matching("/history").isEmpty());

      operations.put(BusinessCockpitOperations.ADD_HISTORY_ENTRY, ofTheNewVersion);

      CockpitServer.awaitRequestOf("/workflow/workflow-1/history", "written by a new instance");
    }

  }

  @Test
  @DisplayName("After going back to version 1.0 an entry is blocked in the end, and everything else is still reported")
  public void anEntryIsBlockedWhereNoNewInstanceComes() {

    try (var application = startedOn("cockpit-back-to-the-old-version", 3)) {
      CockpitServer.forgetRequests();
      final var outbox = application.getBean(JdbcTemplate.class);
      operationsOf(application).remove(BusinessCockpitOperations.ADD_HISTORY_ENTRY);

      anEntryAndAReport(application, "nobody knows it any more");

      await()
          .atMost(Duration.ofSeconds(20))
          .until(() -> "BLOCKED".equals(theEntry(outbox).get("STATUS")));
      final var blocked = theEntry(outbox);
      assertEquals(3, ((Number) blocked.get("ATTEMPTS")).intValue());
      assertTrue(
          String.valueOf(blocked.get("LAST_FAILURE")).contains(BusinessCockpitOperations.ADD_HISTORY_ENTRY),
          blocked.toString());
      CockpitServer.awaitRequestOf("/workflow/workflow-1/updated", "\"Anna\"");
    }

  }

}
