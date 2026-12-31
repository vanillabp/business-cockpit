package io.vanillabp.cockpit.extension.quarkus.it;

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
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.cockpit.extension.spi.BusinessCockpitEventPublisher;
import io.vanillabp.cockpit.extension.spi.EventTransaction;
import io.vanillabp.cockpit.extension.spi.UserTaskEventKind;
import io.vanillabp.cockpit.extension.test.support.CockpitServer;
import io.vanillabp.cockpit.extension.test.support.WhatVanillaBpLogged;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;
import jakarta.transaction.UserTransaction;

/**
 * With DEBUG on <code>io.vanillabp.trail</code> a reader follows a report from the event or the call
 * of the application to the answer of the cockpit, on Quarkus. The lines of VanillaBP's core and the
 * ones of the extension read as one trail. Nothing louder than DEBUG is written meanwhile, and no line
 * holds a value of the workflow aggregate or a text of the report.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
public class TheTrailToTheCockpitTest {

  private static final String CUSTOMER = "Philippa Gordon";

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(
          jar -> jar
              .addAsResource("business-cockpit.yaml", "application.yaml")
              .addAsResource("test-module/processes/dummy/TestProcess.bpmn")
              .addAsResource(
                  "workflow-module-descriptor/workflow-module", "META-INF/workflow-module")
              .addClass(TestAggregate.class)
              .addClass(TestAggregatePersistence.class)
              .addClass(TestWorkflowService.class)
              .addClass(TestBpmsBridge.class)
              .addClass(TestWorkflowAwareness.class)
              .addClass(TestWorkflowModuleDetails.class)
              .addClass(CockpitServer.class))
      .overrideConfigKey("quarkus.log.category.\"io.vanillabp\".level", "DEBUG")
      .overrideRuntimeConfigKey("vanillabp.cockpit.rest.base-url", CockpitServer.baseUrl());

  @Inject
  TestWorkflowService workflowService;

  @Inject
  TestBpmsBridge bridge;

  @Inject
  BusinessCockpitEventPublisher publisher;

  @Inject
  UserTransaction transaction;

  private WhatVanillaBpLogged log;

  private TestAggregate aggregate;

  private String aboutTheWorkflow;

  @BeforeEach
  public void aStartedWorkflow() throws Exception {

    CockpitServer.forgetRequests();
    bridge.namesWorkflowsRightAway(true);
    bridge.writesTheWorkflowAfter(0);
    transaction.begin();
    final var newAggregate = new TestAggregate();
    newAggregate.setCustomer(CUSTOMER);
    aggregate = workflowService.processes().startWorkflow(newAggregate);
    transaction.commit();
    aboutTheWorkflow = "workflow.aggregate.id=%s".formatted(aggregate.getId());
    log = WhatVanillaBpLogged.onQuarkus();

  }

  @AfterEach
  public void nothingIsLouderThanDebugAndNobodyIsNamed() {

    log.close();
    assertEquals(List.of(), log.louderThanDebug());
    List
        .of(CUSTOMER, "Approve the order", "Credit check")
        .forEach(text -> assertFalse(log.everything().toString().contains(text), log.everything().toString()));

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
  public void anEventOfTheBpms() throws Exception {

    transaction.begin();
    publisher
        .publishUserTaskEvent(
            TestBpmsBridge
                .userTask("test-module", "TestProcess", aggregate.getId().toString(), TestBpmsBridge.USER_TASK_ID),
            UserTaskEventKind.CREATED, "trail-event-1", OffsetDateTime.now(), EventTransaction.CURRENT);
    transaction.commit();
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
  public void aCallOfTheApplication() throws Exception {

    bridge.namesWorkflowsRightAway(false);
    bridge.writesTheWorkflowAfter(1);

    transaction.begin();
    workflowService.businessCockpit().aggregateChanged(aggregate);
    transaction.commit();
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
  @DisplayName("An entry of the history is followed to the cockpit")
  public void anEntryOfTheHistory() throws Exception {

    transaction.begin();
    workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", "Credit check"), CUSTOMER);
    transaction.commit();
    log.awaitStep("ACCEPTED_BY_COCKPIT", aboutTheWorkflow);

    assertEquals(
        List
            .of(
                "CALLED_BY_APPLICATION", "PLANNED_IN_OUTBOX", "DISPATCHED_FROM_OUTBOX", "SENDING_TO_COCKPIT",
                "ACCEPTED_BY_COCKPIT"),
        stepsOf("ADD_HISTORY_ENTRY"));

  }

}
