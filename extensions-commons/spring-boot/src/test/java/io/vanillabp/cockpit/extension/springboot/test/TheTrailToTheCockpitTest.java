package io.vanillabp.cockpit.extension.springboot.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import io.vanillabp.cockpit.extension.spi.BusinessCockpitEventPublisher;
import io.vanillabp.cockpit.extension.spi.EventTransaction;
import io.vanillabp.cockpit.extension.spi.UserTaskEventKind;
import io.vanillabp.cockpit.extension.test.support.CockpitServer;
import io.vanillabp.cockpit.extension.test.support.WhatVanillaBpLogged;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * With DEBUG on <code>io.vanillabp.trail</code> a reader follows a report from the event or the call
 * of the application to the answer of the cockpit, on Spring Boot. The lines of VanillaBP's core and
 * the ones of the extension read as one trail. Nothing louder than DEBUG is written meanwhile, and no
 * line holds a value of the workflow aggregate or a text of the report.
 */
@SpringBootTest(classes = TestApplication.class,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:cockpit-trail;DB_CLOSE_DELAY=-1"
    })
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
public class TheTrailToTheCockpitTest {

  private static final String CUSTOMER = "Philippa Gordon";

  @DynamicPropertySource
  static void cockpitServer(
      final DynamicPropertyRegistry registry) {

    registry.add("vanillabp.cockpit.rest.base-url", CockpitServer::baseUrl);

  }

  @Autowired
  private TestWorkflowService workflowService;

  @Autowired
  private TransactionTemplate transactions;

  @Autowired
  private BusinessCockpitEventPublisher publisher;

  @Autowired
  private RecordingBpmsBridge bridge;

  private WhatVanillaBpLogged log;

  private TestAggregate aggregate;

  private String aboutTheWorkflow;

  private boolean theCockpitWasAway;

  @BeforeEach
  public void aStartedWorkflow() {

    CockpitServer.forgetRequests();
    bridge.knowsTheTask(true);
    bridge.namesWorkflowsRightAway(true);
    bridge.writesTheWorkflowAfter(0);
    aggregate = transactions.execute(status -> {
      final var newAggregate = new TestAggregate();
      newAggregate.setCustomer(CUSTOMER);
      return workflowService.processes().startWorkflow(newAggregate);
    });
    aboutTheWorkflow = "workflow.aggregate.id=%s".formatted(aggregate.getId());
    log = WhatVanillaBpLogged.withLogback();

  }

  @AfterEach
  public void nothingIsLouderThanDebugAndNobodyIsNamed() {

    log.close();
    if (!theCockpitWasAway) {
      assertEquals(List.of(), louderThanDebug());
    }
    List
        .of(CUSTOMER, "Approve the order", "Credit check")
        .forEach(text -> assertFalse(log.everything().toString().contains(text), log.everything().toString()));

  }

  /**
   * The log belongs to the JVM. Spring keeps the applications of other test classes alive, and some of
   * them have a cockpit nobody can reach. They try to register their workflow module again and again,
   * and the outbox warns each time. This application registered while it started, so none of these
   * lines is about it.
   */
  private List<String> louderThanDebug() {

    return log
        .louderThanDebug()
        .stream()
        .filter(line -> !line.contains("businesscockpit:REGISTER_WORKFLOW_MODULE"))
        .toList();

  }

  private List<String> stepsOf(
      final String operation) {

    return log
        .trailAbout(aboutTheWorkflow)
        .stream()
        .filter(line -> line.contains("action=businesscockpit:%s".formatted(operation)))
        .map(line -> line.substring(0, line.indexOf(':')))
        .toList();

  }

  @Test
  @DisplayName("An event of the BPMS is followed to the cockpit")
  public void anEventOfTheBpms() {

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                RecordingBpmsBridge
                    .userTask("test-module", "TestProcess", aggregate.getId()
                        .toString(), RecordingBpmsBridge.USER_TASK_ID, "approve"),
                UserTaskEventKind.CREATED, "trail-event-1",
                OffsetDateTime.now(), EventTransaction.CURRENT));
    log.awaitStep("ACCEPTED_BY_COCKPIT", aboutTheWorkflow);

    assertEquals(
        List
            .of(
                "ASKING_DETAILS_PROVIDER", "DETAILS_PROVIDER_ANSWERED", "REPORT_BUILT", "PLANNED_IN_OUTBOX",
                "DISPATCHED_FROM_OUTBOX", "SENDING_TO_COCKPIT", "ACCEPTED_BY_COCKPIT"),
        stepsOf("PUBLISH_USER_TASK_EVENT"));
    // the core names the workflow of a dispatch, and the extension the task and what is sent
    final var sending = log.trailAbout("SENDING_TO_COCKPIT").getFirst();
    List
        .of(
            "CREATED, event 'trail-event-1'", "REST", "adapter=test", "workflow.module=test-module",
            "bpmn.process=TestProcess", "workflow.id=workflow-1", "task.id=task-1", "task.definition=approve")
        .forEach(value -> assertTrue(sending.contains(value), "'%s' is missing in: %s".formatted(value, sending)));

  }

  @Test
  @DisplayName("A call of 'aggregateChanged' is followed to the cockpit, also while the BPMS is behind")
  public void aCallOfTheApplication() {

    bridge.namesWorkflowsRightAway(false);
    bridge.writesTheWorkflowAfter(1);

    transactions.executeWithoutResult(status -> workflowService.businessCockpit().aggregateChanged(aggregate));
    log.awaitStep("ACCEPTED_BY_COCKPIT", aboutTheWorkflow);

    assertEquals(
        List
            .of(
                "CALLED_BY_APPLICATION", "REPORT_LEFT_TO_THE_DISPATCH", "PLANNED_IN_OUTBOX",
                "DISPATCHED_FROM_OUTBOX", "CHANGE_NOT_RESOLVED_YET", "DISPATCH_FAILED",
                "PLANNED_AGAIN_IN_OUTBOX",
                "DISPATCHED_FROM_OUTBOX", "CHANGE_RESOLVED", "ASKING_DETAILS_PROVIDER", "DETAILS_PROVIDER_ANSWERED",
                "REPORT_BUILT", "SENDING_TO_COCKPIT", "ACCEPTED_BY_COCKPIT"),
        stepsOf("PUBLISH_WORKFLOW_EVENT"));

  }

  @Test
  @DisplayName("An entry of the history is followed to the cockpit, also if the cockpit cannot take it at first")
  public void anEntryOfTheHistory() {

    final var text = "Credit check of %s".formatted(aggregate.getId());
    CockpitServer.refuseRequestsAbout(text, 1);

    transactions
        .executeWithoutResult(status -> workflowService
            .businessCockpit()
            .addToWorkflowHistory(aggregate, Map.of("en", text), CUSTOMER));
    log.awaitStep("ACCEPTED_BY_COCKPIT", aboutTheWorkflow);

    assertEquals(
        List
            .of(
                "CALLED_BY_APPLICATION", "PLANNED_IN_OUTBOX",
                "DISPATCHED_FROM_OUTBOX", "SENDING_TO_COCKPIT", "COCKPIT_NOT_READY", "DISPATCH_FAILED",
                "PLANNED_AGAIN_IN_OUTBOX",
                "DISPATCHED_FROM_OUTBOX", "SENDING_TO_COCKPIT", "ACCEPTED_BY_COCKPIT"),
        stepsOf("ADD_HISTORY_ENTRY"));
    // a dispatch which failed is a warning of the outbox, because somebody may have to look at the
    // cockpit
    assertEquals(1, louderThanDebug().size(), louderThanDebug().toString());
    assertTrue(louderThanDebug().getFirst().contains("ADD_HISTORY_ENTRY"), louderThanDebug().getFirst());
    theCockpitWasAway = true;

  }

  @Test
  @DisplayName("Reading a user task leaves a trail as well")
  public void aRead() {

    transactions
        .executeWithoutResult(status -> workflowService
            .businessCockpit()
            .getUserTask(aggregate, RecordingBpmsBridge.USER_TASK_ID));

    assertEquals(
        List.of("CALLED_BY_APPLICATION", "ASKING_DETAILS_PROVIDER", "DETAILS_PROVIDER_ANSWERED"),
        stepsOf("READ_USER_TASK"));

  }

}
