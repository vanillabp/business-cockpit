package io.vanillabp.cockpit.extension.springboot.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import io.vanillabp.cockpit.extension.BusinessCockpitExtension;
import io.vanillabp.cockpit.extension.spi.BusinessCockpitEventPublisher;
import io.vanillabp.cockpit.extension.spi.EventTransaction;
import io.vanillabp.cockpit.extension.spi.UserTaskEventKind;
import io.vanillabp.cockpit.extension.spi.UserTaskReference;
import io.vanillabp.cockpit.extension.spi.WorkflowEventKind;
import io.vanillabp.cockpit.extension.spi.WorkflowReference;
import io.vanillabp.cockpit.extension.test.support.CockpitServer;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The Business Cockpit extension inside a booted application, from the event a BPMS reported to
 * the request the cockpit server receives.
 * <p>
 * Nothing here mocks the way between the two. The workflow aggregate is persisted, the outbox
 * entry is written in the application's transaction, and the dispatch happens after the commit
 * on the outbox's own thread. The application's details provider runs, and a cockpit server of
 * the test reads what arrives.
 */
@SpringBootTest(classes = TestApplication.class,
    properties = {
        // an outbox store of its own. Each test class of this module boots a context with its
        // own properties. Spring keeps all these contexts cached, and all of them keep polling.
        // On a shared store, the poller of another context could take the entry this test
        // waits for
        "spring.datasource.url=jdbc:h2:mem:cockpit-reported-events;DB_CLOSE_DELAY=-1"
    })
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
public class BusinessCockpitExtensionTest {

  private static final String WORKFLOW_MODULE = "test-module";

  private static final String BPMN_PROCESS = "TestProcess";

  @DynamicPropertySource
  static void cockpitServer(
      final DynamicPropertyRegistry registry) {

    registry
        .add("vanillabp.cockpit.rest.base-url", CockpitServer::baseUrl);

  }

  @Autowired
  private TestWorkflowService workflowService;

  @Autowired
  private TestAggregateRepository aggregates;

  @Autowired
  private TransactionTemplate transactions;

  @Autowired
  private BusinessCockpitEventPublisher publisher;

  @Autowired
  private RecordingBpmsBridge bridge;

  @Autowired
  private BusinessCockpitExtension extension;

  @Autowired
  private TestWorkflowAwareness awareness;

  @BeforeEach
  public void forgetWhatArrivedBefore() {

    CockpitServer.forgetRequests();
    bridge.knowsTheTask(true);
    bridge.namesWorkflowsRightAway(true);
    bridge.writesTheWorkflowAfter(0);
    bridge.reportsAChangedUserTaskRightAway(true);
    bridge.writesTheTaskAfter(0);
    bridge.prefillsAComment(null);
    bridge.forgetLookups();

  }

  private TestAggregate aStartedWorkflow() {

    return transactions.execute(status -> {
      final var aggregate = new TestAggregate();
      aggregate.setCustomer("Anna");
      return workflowService.processes().startWorkflow(aggregate);
    });

  }

  private UserTaskReference userTaskOf(
      final TestAggregate aggregate,
      final String taskDefinition) {

    return RecordingBpmsBridge
        .userTask(
            WORKFLOW_MODULE, BPMN_PROCESS, aggregate.getId().toString(),
            RecordingBpmsBridge.USER_TASK_ID, taskDefinition);

  }

  /**
   * The workflow has no row of VanillaBP, like one which started before VanillaBP wrote such rows. Only
   * a BPMS knows it, and asking one may take time. So it is asked, and the report is sent, but never
   * inside a transaction.
   */
  @Test
  @DisplayName("A change of a workflow VanillaBP wrote nothing down about is reported, and its BPMS is asked outside any transaction")
  public void aChangeOfAWorkflowWithoutARowIsReported() {

    final var aggregate = transactions.execute(status -> {
      final var startedLongAgo = new TestAggregate();
      startedLongAgo.setCustomer("Agatha");
      return aggregates.save(startedLongAgo);
    });
    final var aggregateId = aggregate.getId().toString();

    transactions.executeWithoutResult(status -> extension
        .publishWorkflowChangeResolvedWhenDispatched(
            null, WORKFLOW_MODULE, BPMN_PROCESS, aggregateId, null, null, OffsetDateTime
                .now(),
            TestAggregate.class));

    CockpitServer.awaitRequestOf("/workflow/workflow-1/updated", "workflow of Agatha");
    assertEquals(Boolean.FALSE, awareness.askedInATransaction(aggregateId));

  }

  @Test
  @DisplayName("A user task the BPMS reported reaches the cockpit, enriched by the application")
  public void aReportedUserTaskReachesTheCockpit() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.CREATED, "bpms-event-1",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-1");
    assertTrue(request.body().contains("\"id\":\"bpms-event-1\""), request.body());
    assertTrue(request.body().contains("\"taskDefinition\":\"approve\""), request.body());
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertTrue(request.body().contains("\"event\":\"CREATED\""), request.body());
    assertTrue(request.body().contains("\"candidateGroups\":[\"approvers\"]"), request.body());
    assertTrue(request.body().contains("Approve the order"), request.body());
    assertTrue(request.body().contains("\"assignee\":\"anna\""), request.body());
    assertTrue(request.body().contains("\"workflowModuleId\":\"test-module\""), request.body());

  }

  @Test
  @DisplayName("The address a details provider sets is what the cockpit is told about the task")
  public void aProviderSaysWhereTheTaskIsShown() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "handle-ticket"), UserTaskEventKind.CREATED,
                "bpms-event-20", OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-20");
    assertTrue(
        request.body().contains("\"uiUriPath\":\""
            + TestWorkflowService.TASK_ADDRESS
            + "\""),
        request.body());

  }

  @Test
  @DisplayName("The address a details provider sets is what the cockpit is told about the case")
  public void aProviderSaysWhereTheCaseIsShown() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishWorkflowEvent(
                new WorkflowReference(
                    RecordingBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, "1", aggregate
                        .getId()
                        .toString(), RecordingBpmsBridge.WORKFLOW_ID),
                WorkflowEventKind.CREATED, "bpms-event-21", OffsetDateTime.now(),
                EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/workflow/created", "bpms-event-21");
    assertTrue(
        request.body().contains("\"uiUriPath\":\""
            + TestWorkflowService.CASE_ADDRESS
            + "\""),
        request.body());

  }

  @Test
  @DisplayName("The platform saves nothing after a user-task details provider, and JPA writes the change anyway")
  public void aUserTaskProviderIsNotSavedForByThePlatform() {

    final var aggregate = aStartedWorkflow();
    PlatformSaves.forget();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.CREATED, "bpms-event-2",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    CockpitServer.awaitRequestOf("/usertask/created", "bpms-event-2");
    assertFalse(
        PlatformSaves.sawSaveOf(aggregate.getToken()),
        "the platform saved the aggregate a details provider was handed");
    // but the note the provider wrote is in the database anyway. The aggregate is a managed JPA
    // object inside the transaction of the dispatch, so Hibernate writes its changes when that
    // transaction commits, whether anybody asked for it or not. The test found this, nobody
    // promises it. With this persistence, a change made in a provider is still saved.
    assertEquals(
        TestWorkflowService.APPROVE_NOTE,
        aggregates.findById(aggregate.getId()).orElseThrow().getNote());

  }

  @Test
  @DisplayName("The platform saves nothing after a workflow details provider either")
  public void aWorkflowProviderIsNotSavedForByThePlatform() {

    final var aggregate = aStartedWorkflow();
    PlatformSaves.forget();

    transactions
        .executeWithoutResult(status -> publisher
            .publishWorkflowEvent(
                new WorkflowReference(
                    RecordingBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, "1", aggregate
                        .getId()
                        .toString(), RecordingBpmsBridge.WORKFLOW_ID),
                WorkflowEventKind.CREATED, "bpms-event-16", OffsetDateTime.now(),
                EventTransaction.CURRENT));

    CockpitServer.awaitRequestOf("/workflow/created", "bpms-event-16");
    assertFalse(
        PlatformSaves.sawSaveOf(aggregate.getToken()),
        "the platform saved the aggregate a workflow details provider was handed");
    // same result as for a user task. The write happens, and it happens because of JPA
    assertEquals(
        TestWorkflowService.WORKFLOW_NOTE,
        aggregates.findById(aggregate.getId()).orElseThrow().getWorkflowNote());

  }

  @Test
  @DisplayName("A rolled back transaction reports nothing")
  public void aRollbackReportsNothing() {

    final var aggregate = aStartedWorkflow();

    assertThrows(
        IllegalStateException.class,
        () -> transactions.executeWithoutResult(status -> {
          publisher
              .publishUserTaskEvent(
                  userTaskOf(aggregate, "approve"), UserTaskEventKind.CREATED, "bpms-event-3",
                  OffsetDateTime.now(), EventTransaction.CURRENT);
          throw new IllegalStateException("the business transaction failed");
        }));

    CockpitServer.awaitQuiet();
    assertTrue(
        CockpitServer
            .received()
            .stream()
            .noneMatch(request -> request.body().contains("bpms-event-3")),
        "an event of a rolled back transaction was reported");

  }

  /**
   * The first of the two entries is refused once, so it arrives after the second and with the time
   * and the id it had before. The cockpit sorts by the time, and ignores an id it has.
   */
  @Test
  @DisplayName("Two entries of the history written in one transaction both arrive, and their times say the order")
  public void everyEntryOfTheHistoryArrives() {

    final var aggregate = aStartedWorkflow();
    final var first = "first entry about %s".formatted(aggregate.getId());
    final var second = "second entry about %s".formatted(aggregate.getId());
    CockpitServer.refuseRequestsAbout(first, 1);

    transactions.executeWithoutResult(status -> {
      workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", first), "anna");
      workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", second));
    });

    final var arrivedFirst = CockpitServer.awaitRequest("/workflow/workflow-1/history", first);
    final var arrivedSecond = CockpitServer.awaitRequest("/workflow/workflow-1/history", second);
    assertTrue(arrivedFirst.body().contains("\"initiator\":\"anna\""), arrivedFirst.body());
    assertTrue(arrivedFirst.body().contains("\"workflowModuleId\":\"test-module\""), arrivedFirst.body());
    assertTrue(
        timeOf(arrivedFirst).isBefore(timeOf(arrivedSecond)),
        timeOf(arrivedFirst)
            + " comes before "
            + timeOf(arrivedSecond));
    CockpitServer.awaitQuiet();
    assertEquals(
        2,
        CockpitServer
            .matching("/history")
            .stream()
            .filter(request -> request.body().contains("entry about %s\"".formatted(aggregate.getId())))
            .count());

  }

  private static OffsetDateTime timeOf(
      final CockpitServer.Request report) {

    return OffsetDateTime.parse(report.body().replaceFirst("(?s).*\"timestamp\":\"([^\"]+)\".*", "$1"));

  }

  /** All of it happens within a millisecond or two, and the cockpit sorts the history by the times. */
  @Test
  @DisplayName("Entries, a report of a change and an event of the engine in one transaction have the order of the calls")
  public void reportsAndEntriesShareOneOrder() {

    final var aggregate = aStartedWorkflow();
    final var before = "before the change of %s".formatted(aggregate.getId());
    final var between = "after the change of %s".formatted(aggregate.getId());

    transactions.executeWithoutResult(status -> {
      workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", before));
      workflowService.businessCockpit().aggregateChanged(aggregate);
      workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", between));
      // an engine which tells its events in milliseconds, like the end of a case
      publisher
          .publishWorkflowEvent(
              new WorkflowReference(
                  RecordingBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, "1", aggregate.getId()
                      .toString(), RecordingBpmsBridge.WORKFLOW_ID),
              WorkflowEventKind.COMPLETED, "end of "
                  + aggregate.getId(),
              OffsetDateTime.now().truncatedTo(ChronoUnit.MILLIS), EventTransaction.CURRENT);
    });

    final var times = List
        .of(
            timeOf(CockpitServer.awaitRequest("/workflow/workflow-1/history", before)),
            timeOf(CockpitServer.awaitRequest("/workflow/workflow-1/updated", "\"%s\"".formatted("Anna"))),
            timeOf(CockpitServer.awaitRequest("/workflow/workflow-1/history", between)),
            timeOf(CockpitServer.awaitRequest("/workflow/workflow-1/completed", "end of "
                + aggregate.getId())));
    for (var call = 1; call < times.size(); call++) {
      assertTrue(times.get(call - 1).isBefore(times.get(call)), times.toString());
    }

  }

  @Test
  @DisplayName("An entry of the history of a user task arrives at its task, also while the BPMS is behind")
  public void anEntryOfAUserTaskArrives() {

    final var aggregate = aStartedWorkflow();
    final var text = "entry about a task of %s".formatted(aggregate.getId());
    bridge.namesWorkflowsRightAway(false);
    bridge.writesTheWorkflowAfter(1);

    transactions.executeWithoutResult(status -> {
      workflowService.businessCockpit().addToUserTaskHistory(aggregate, Map.of("en", text), "task-7");
    });

    final var arrived = CockpitServer.awaitRequest("/usertask/task-7/history", text);
    assertTrue(arrived.body().contains("\"userTaskId\":\"task-7\""), arrived.body());
    assertTrue(arrived.body().contains("\"workflowId\":\"workflow-1\""), arrived.body());

  }

  @Test
  @DisplayName("A rolled back transaction leaves no entry in the history")
  public void aRollbackLeavesNoEntry() {

    final var aggregate = aStartedWorkflow();
    final var text = "never happened to %s".formatted(aggregate.getId());

    transactions.executeWithoutResult(status -> {
      workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", text));
      status.setRollbackOnly();
    });

    CockpitServer.awaitQuiet();
    assertTrue(CockpitServer.received().stream().noneMatch(request -> request.body().contains(text)));

  }

  @Test
  @DisplayName("An entry of the history without a transaction is refused")
  public void anEntryWithoutATransactionIsRefused() {

    final var aggregate = aStartedWorkflow();

    final var refused = assertThrows(
        IllegalStateException.class,
        () -> workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", "outside")));

    assertTrue(refused.getMessage().contains("needs a transaction"), refused.getMessage());

  }

  /** A cockpit of version 1.0 has no path for the history and answers 404. */
  @Test
  @DisplayName("A cockpit without a history blocks nothing: the entry is dropped and the next report arrives")
  public void aCockpitWithoutAHistoryBlocksNothing(
      final CapturedOutput output) {

    final var aggregate = aStartedWorkflow();
    CockpitServer.doesNotKnow("/history");

    transactions.executeWithoutResult(status -> {
      workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", "text nobody may log"));
      workflowService.businessCockpit().aggregateChanged(aggregate);
    });

    output.awaitInAllOfThisTest("Dropping an entry of the history of workflow 'workflow-1'");
    CockpitServer.awaitRequestOf("/workflow/workflow-1/updated", "\"businessId\"");
    CockpitServer.awaitQuiet();
    assertEquals(
        1,
        output.getAllOfThisTest().lines().filter(line -> line.contains("Dropping an entry of the history")).count(),
        "the entry was sent again");
    assertFalse(output.getAll().contains("text nobody may log"), "the text of an entry went into the log");

  }

  @Test
  @DisplayName("Pending updates of one task collapse into one report, and it is the youngest")
  public void pendingUpdatesCollapseIntoTheYoungest() {

    final var aggregate = aStartedWorkflow();
    final var userTask = userTaskOf(aggregate, "approve");

    final var scheduled = transactions.execute(status -> {
      final var first = publisher
          .publishUserTaskEvent(
              userTask, UserTaskEventKind.UPDATED, "bpms-event-4", OffsetDateTime.now(),
              EventTransaction.CURRENT);
      final var second = publisher
          .publishUserTaskEvent(
              userTask, UserTaskEventKind.UPDATED, "bpms-event-5", OffsetDateTime.now(),
              EventTransaction.CURRENT);
      return List.of(first, second);
    });

    assertTrue(scheduled.get(0), "the first update was not scheduled");
    assertTrue(scheduled.get(1), "the second update did not take the place of the first");

    final var request = CockpitServer
        .awaitRequest(
            "/usertask/"
                + RecordingBpmsBridge.USER_TASK_ID
                + "/updated",
            "bpms-event-5");
    assertTrue(request.body().contains("bpms-event-5"), request.body());
    CockpitServer.awaitQuiet();
    assertTrue(
        CockpitServer
            .received()
            .stream()
            .noneMatch(reported -> reported.body().contains("bpms-event-4")),
        "the first update was reported as well, so the two entries did not collapse");

  }

  @Test
  @DisplayName("A report carries the state of its event and not the state of the moment it is sent")
  public void aReportCarriesTheStateOfItsEvent() {

    final var aggregate = aStartedWorkflow();
    // the first attempt is refused, so the report leaves this application only after the case
    // below was changed. No matter when the outbox sends it, the report was written at the event
    CockpitServer.refuseRequestsAbout("bpms-event-22", 1);

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.CREATED, "bpms-event-22",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    transactions.executeWithoutResult(status -> {
      final var changed = aggregates.findById(aggregate.getId()).orElseThrow();
      changed.setCustomer("Berta");
      aggregates.save(changed);
    });

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-22");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertFalse(request.body().contains("Berta"), request.body());
    assertEquals(
        "Berta", aggregates.findById(aggregate.getId()).orElseThrow().getCustomer());

  }

  @Test
  @DisplayName("A cockpit server which refuses the report is tried again")
  public void aRefusedReportIsRetried() {

    final var aggregate = aStartedWorkflow();
    CockpitServer.refuseRequestsAbout("bpms-event-6", 1);

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.CREATED, "bpms-event-6",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-6");
    assertTrue(request.body().contains("bpms-event-6"), request.body());

  }

  @Test
  @DisplayName("A task the BPMS has forgotten is not reported")
  public void aForgottenTaskIsNotReported() {

    final var aggregate = aStartedWorkflow();
    bridge.knowsTheTask(false);

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.CREATED, "bpms-event-7",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    CockpitServer.awaitQuiet();
    assertTrue(
        CockpitServer
            .received()
            .stream()
            .noneMatch(request -> request.path().endsWith("/usertask/created")),
        "a task the BPMS no longer knows was reported");

  }

  @Test
  @DisplayName("A completed task is reported with the business data it was completed with")
  public void aCompletedTaskCarriesItsBusinessData() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.COMPLETED, "bpms-event-8",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/usertask/task-1/completed", "bpms-event-8");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    // the details provider ran, and it was told which event it is running for
    assertTrue(request.body().contains("\"event\":\"COMPLETED\""), request.body());
    assertTrue(request.body().contains("Approve the order"), request.body());
    // the end report says when the task was created, in case the end reaches the cockpit first
    assertTrue(request.body().contains("\"createdAt\":\"2026-10-01T08:00"), request.body());

  }

  @Test
  @DisplayName("A cancelled task is reported with the business data it was withdrawn at")
  public void aCancelledTaskCarriesItsBusinessData() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.CANCELED, "bpms-event-17",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/usertask/task-1/cancelled", "bpms-event-17");
    assertTrue(request.body().contains("\"event\":\"CANCELED\""), request.body());
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertTrue(request.body().contains("\"createdAt\":\"2026-10-01T08:00"), request.body());

  }

  @Test
  @DisplayName("A suspension of a task is reported with its identifiers alone")
  public void aSuspensionOfATaskCarriesNoBusinessData() {

    final var aggregate = aStartedWorkflow();
    bridge.forgetLookups();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskSuspension(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.SUSPENDED, "bpms-event-suspended",
                OffsetDateTime.now(), "olivia", EventTransaction.CURRENT));

    final var request = CockpitServer
        .awaitRequest("/usertask/task-1/suspended", "bpms-event-suspended");
    assertFalse(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertTrue(request.body().contains("\"initiator\":\"olivia\""), request.body());
    // neither the BPMS half nor the details provider was asked
    assertEquals(0, bridge.taskReads());

  }

  @Test
  @DisplayName("A suspension is reported only with the kinds of a suspension")
  public void aSuspensionNeedsTheKindOfASuspension() {

    final var aggregate = aStartedWorkflow();

    final var refused = assertThrows(
        IllegalArgumentException.class,
        () -> transactions
            .executeWithoutResult(status -> publisher
                .publishUserTaskSuspension(
                    userTaskOf(aggregate, "approve"), UserTaskEventKind.UPDATED, "bpms-event-updated",
                    OffsetDateTime.now(), "olivia", EventTransaction.CURRENT)));
    assertTrue(refused.getMessage().contains("publishUserTaskEvent"), refused.getMessage());

  }

  @Test
  @DisplayName("An activation of a task is reported with its identifiers alone")
  public void anActivationOfATaskCarriesNoBusinessData() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.ACTIVATED, "bpms-event-activated",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer
        .awaitRequest("/usertask/task-1/activated", "bpms-event-activated");
    assertFalse(request.body().contains("\"customer\":\"Anna\""), request.body());

  }

  @Test
  @DisplayName("A suspension and an activation of a workflow reach the cockpit")
  public void aSuspensionOfAWorkflowReachesTheCockpit() {

    final var aggregate = aStartedWorkflow();
    final var workflow = new WorkflowReference(
        RecordingBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, "1", aggregate
            .getId()
            .toString(), RecordingBpmsBridge.WORKFLOW_ID);

    transactions
        .executeWithoutResult(status -> publisher
            .publishWorkflowSuspension(
                workflow, WorkflowEventKind.SUSPENDED, "bpms-event-workflow-suspended",
                OffsetDateTime.now(), "olivia", EventTransaction.CURRENT));
    transactions
        .executeWithoutResult(status -> publisher
            .publishWorkflowEvent(
                workflow, WorkflowEventKind.ACTIVATED, "bpms-event-workflow-activated",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    final var suspended = CockpitServer
        .awaitRequest("/workflow/workflow-1/suspended", "bpms-event-workflow-suspended");
    assertFalse(suspended.body().contains("workflow of Anna"), suspended.body());
    assertTrue(suspended.body().contains("\"initiator\":\"olivia\""), suspended.body());
    CockpitServer.awaitRequest("/workflow/workflow-1/activated", "bpms-event-workflow-activated");

  }

  @Test
  @DisplayName("A completed task the BPMS has forgotten is reported without details")
  public void aForgottenCompletionIsStillReported() {

    final var aggregate = aStartedWorkflow();
    bridge.knowsTheTask(false);

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.COMPLETED, "bpms-event-18",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    // if a completion never arrives, the cockpit shows the task as open forever. So the end is
    // sent with what the entry itself carried
    final var request = CockpitServer.awaitRequest("/usertask/task-1/completed", "bpms-event-18");
    assertFalse(request.body().contains("\"customer\":\"Anna\""), request.body());

  }

  @Test
  @DisplayName("A cancelled task carries the comment the BPMS prefilled where its provider sets none")
  public void aCancelledTaskCarriesThePrefilledComment() {

    final var aggregate = aStartedWorkflow();
    bridge.prefillsAComment("the customer withdrew");

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.CANCELED, "bpms-event-1847-1",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/usertask/task-1/cancelled", "bpms-event-1847-1");
    assertTrue(request.body().contains("\"comment\":\"the customer withdrew\""), request.body());

  }

  @Test
  @DisplayName("A comment the workflow's provider sets replaces the comment the BPMS prefilled")
  public void theCommentOfTheModuleWins() {

    final var aggregate = aStartedWorkflow();
    bridge.prefillsAComment("the customer withdrew");

    transactions
        .executeWithoutResult(status -> publisher
            .publishWorkflowEvent(
                new WorkflowReference(
                    RecordingBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, "1", aggregate
                        .getId()
                        .toString(), RecordingBpmsBridge.WORKFLOW_ID),
                WorkflowEventKind.CANCELLED, "bpms-event-1847-2", OffsetDateTime.now(),
                EventTransaction.CURRENT));

    final var request = CockpitServer
        .awaitRequest("/workflow/workflow-1/cancelled", "bpms-event-1847-2");
    // the provider of this test always writes "workflow of" and the customer into the comment
    assertTrue(request.body().contains("\"comment\":\"workflow of Anna\""), request.body());
    assertFalse(request.body().contains("the customer withdrew"), request.body());

  }

  @Test
  @DisplayName("A finished workflow is reported with the business data it ended with")
  public void aFinishedWorkflowCarriesItsBusinessData() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishWorkflowEvent(
                new WorkflowReference(
                    RecordingBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, "1", aggregate
                        .getId()
                        .toString(), RecordingBpmsBridge.WORKFLOW_ID),
                WorkflowEventKind.COMPLETED, "bpms-event-19", OffsetDateTime.now(),
                EventTransaction.CURRENT));

    final var request = CockpitServer
        .awaitRequest("/workflow/workflow-1/completed", "bpms-event-19");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertTrue(request.body().contains("workflow of Anna"), request.body());
    assertTrue(request.body().contains("\"createdAt\":\"2026-10-01T08:00"), request.body());

  }

  @Test
  @DisplayName("A workflow the BPMS reported reaches the cockpit, enriched by the application")
  public void aReportedWorkflowReachesTheCockpit() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishWorkflowEvent(
                new WorkflowReference(
                    RecordingBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, "1", aggregate
                        .getId()
                        .toString(), RecordingBpmsBridge.WORKFLOW_ID),
                WorkflowEventKind.CREATED, "bpms-event-9", OffsetDateTime.now(),
                EventTransaction.NEW));

    final var request = CockpitServer.awaitRequest("/workflow/created", "bpms-event-9");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertTrue(request.body().contains("workflow of Anna"), request.body());
    assertTrue(request.body().contains("Order handling"), request.body());
    assertTrue(request.body().contains("\"businessId\":\"4711\""), request.body());

  }

  @Test
  @DisplayName("aggregateChanged reports the workflows of the aggregate")
  public void aggregateChangedReportsTheWorkflows() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> workflowService.businessCockpit()
            .aggregateChanged(aggregates.findById(aggregate.getId()).orElseThrow()));

    final var request = CockpitServer.awaitAnyRequest("/workflow/workflow-1/updated");
    assertTrue(request.body().contains("\"updated\":true"), request.body());

  }

  @Test
  @DisplayName("A change the BPMS half cannot name right away is reported once the BPMS wrote the workflow")
  public void aggregateChangedIsResolvedWhenItIsDispatched() {

    final var aggregate = aStartedWorkflow();
    // a BPMS whose searchable storage is written after the engine: the change cannot be named in
    // the application's transaction, and the first lookup at the dispatch still finds nothing
    bridge.namesWorkflowsRightAway(false);
    bridge.writesTheWorkflowAfter(1);
    bridge.forgetLookups();

    transactions
        .executeWithoutResult(status -> {
          final var attached = aggregates.findById(aggregate.getId()).orElseThrow();
          attached.setCustomer("Berta");
          workflowService.businessCockpit().aggregateChanged(attached);
          // nothing was asked of the BPMS in the application's transaction
          assertEquals(0, bridge.workflowLookups());
        });

    // the report is built at the dispatch. The details provider reads the aggregate as it was
    // committed, and the empty first answer was tried again instead of being dropped
    final var request = CockpitServer
        .awaitRequest("/workflow/workflow-1/updated", "workflow of Berta");
    assertTrue(request.body().contains("\"customer\":\"Berta\""), request.body());
    assertTrue(request.body().contains("\"bpmnProcessVersion\":\"1\""), request.body());
    assertEquals(2, bridge.workflowLookups());

  }

  @Test
  @DisplayName("aggregateChanged with task ids reports those tasks")
  public void aggregateChangedReportsTheNamedTasks() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> workflowService.businessCockpit()
            .aggregateChanged(
                aggregates.findById(aggregate.getId()).orElseThrow(),
                RecordingBpmsBridge.USER_TASK_ID));

    final var request = CockpitServer.awaitAnyRequest("/usertask/task-1/updated");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());

  }

  @Test
  @DisplayName("A changed user task the BPMS half cannot report right away is reported once the BPMS wrote the task")
  public void aggregateChangedOfATaskIsResolvedWhenItIsDispatched() {

    final var aggregate = aStartedWorkflow();
    // a BPMS whose searchable storage is written after the engine: the report cannot be built in
    // the application's transaction, and the first read at the dispatch still finds nothing
    bridge.reportsAChangedUserTaskRightAway(false);
    bridge.writesTheTaskAfter(1);
    bridge.forgetLookups();

    transactions
        .executeWithoutResult(status -> {
          final var attached = aggregates.findById(aggregate.getId()).orElseThrow();
          attached.setCustomer("Berta");
          workflowService.businessCockpit().aggregateChanged(attached, RecordingBpmsBridge.USER_TASK_ID);
          // nothing was asked of the BPMS in the application's transaction
          assertEquals(0, bridge.taskReads());
          assertTrue(bridge.tasksLookedUpInATransaction().isEmpty());
        });

    // the report is built at the dispatch. The details provider reads the aggregate as it was
    // committed, and the empty first answer was tried again instead of being dropped
    final var request = CockpitServer
        .awaitRequest("/usertask/%s/updated".formatted(RecordingBpmsBridge.USER_TASK_ID), "\"customer\":\"Berta\"");
    assertTrue(request.body().contains("\"assignee\":\"anna\""), request.body());
    assertEquals(2, bridge.taskReads());

  }

  @Test
  @DisplayName("aggregateChanged reports nothing about a task the BPMS is silent about, and ends nothing")
  public void aggregateChangedOfASilentBpmsEndsNothing() {

    final var aggregate = aStartedWorkflow();
    // the search of this engine names no task. A storage which lags behind the engine answers
    // the same way for a task it does not have yet
    bridge.knowsTheTask(false);

    transactions
        .executeWithoutResult(status -> workflowService.businessCockpit()
            .aggregateChanged(
                aggregates.findById(aggregate.getId()).orElseThrow(),
                RecordingBpmsBridge.USER_TASK_ID));

    CockpitServer.awaitQuiet();
    // nothing at all about that task. No update, and above all no end: a task leaves a cockpit
    // list when the BPMS reports an end, never because a search found nothing
    assertTrue(
        CockpitServer.received().stream().noneMatch(request -> request.path().contains("usertask")),
        "an empty answer of the BPMS was reported to the cockpit");

  }

  @Test
  @DisplayName("getUserTask answers empty for a task the BPMS is silent about, and reports nothing")
  public void getUserTaskOfASilentBpmsAnswersEmpty() {

    final var aggregate = aStartedWorkflow();
    bridge.knowsTheTask(false);

    final var userTask = transactions
        .execute(status -> workflowService.businessCockpit()
            .getUserTask(
                aggregates.findById(aggregate.getId()).orElseThrow(),
                RecordingBpmsBridge.USER_TASK_ID));

    // the empty answer goes on to the application. The Javadoc tells the application to read it
    // as "no details right now" and not as "there is no such task"
    assertNotNull(userTask);
    assertTrue(userTask.isEmpty());
    CockpitServer.awaitQuiet();
    assertTrue(
        CockpitServer.received().stream().noneMatch(request -> request.path().contains("usertask")),
        "reading a task the BPMS is silent about reported something to the cockpit");

  }

  @Test
  @DisplayName("getUserTask answers what the cockpit would show, and reports nothing")
  public void getUserTaskAnswersWithoutReporting() {

    final var aggregate = aStartedWorkflow();

    final var userTask = transactions
        .execute(status -> workflowService.businessCockpit()
            .getUserTask(
                aggregates.findById(aggregate.getId()).orElseThrow(),
                RecordingBpmsBridge.USER_TASK_ID));

    assertNotNull(userTask);
    assertTrue(userTask.isPresent());
    assertEquals(RecordingBpmsBridge.USER_TASK_ID, userTask.get().getId());
    assertEquals("Anna", userTask.get().getDetails().get("customer"));
    assertEquals("Approve the order", userTask.get().getTitle().get("en"));
    CockpitServer.awaitQuiet();
    assertTrue(
        CockpitServer.received().stream().noneMatch(request -> request.path().contains("usertask")),
        "reading a user task reported something to the cockpit");

  }

  @Test
  @DisplayName("A read answers with what the caller changed and has not written yet")
  public void getUserTaskSeesWhatTheCallerHasNotWrittenYet() {

    final var aggregate = aStartedWorkflow();

    // the change stays in the persistence context. Nothing is flushed and nothing is saved, so
    // only a read taking part in this very transaction can know about it
    final var userTask = transactions
        .execute(status -> {
          final var mine = aggregates.findById(aggregate.getId()).orElseThrow();
          mine.setCustomer("Bea");
          return workflowService
              .businessCockpit()
              .getUserTask(mine, RecordingBpmsBridge.USER_TASK_ID);
        });

    assertNotNull(userTask);
    assertTrue(userTask.isPresent());
    assertEquals("Bea", userTask.get().getDetails().get("customer"));
    assertEquals(List.of(Boolean.TRUE), bridge.tasksLookedUpInATransaction());

  }

  @Test
  @DisplayName("A read from a caller without a transaction gets an answer")
  public void getUserTaskWithoutATransactionAnswers() {

    final var aggregate = aStartedWorkflow();

    // this is what a REST controller does. It asks about a task and has opened nothing
    final var userTask = workflowService
        .businessCockpit()
        .getUserTask(aggregate, RecordingBpmsBridge.USER_TASK_ID);

    assertNotNull(userTask);
    assertTrue(userTask.isPresent());
    assertEquals("Anna", userTask.get().getDetails().get("customer"));
    // the read opened a transaction of its own, so the engine and the aggregate were asked in
    // one transaction here as well
    assertEquals(List.of(Boolean.TRUE), bridge.tasksLookedUpInATransaction());

  }

  @Test
  @DisplayName("A report from a caller without a transaction says what to do about it")
  public void aggregateChangedWithoutATransactionSaysWhatToDo() {

    final var aggregate = aStartedWorkflow();

    final var failure = assertThrows(
        IllegalStateException.class,
        () -> workflowService.businessCockpit().aggregateChanged(aggregate));

    assertTrue(failure.getMessage().contains("needs a transaction"), failure.getMessage());
    assertTrue(failure.getMessage().contains("@Transactional"), failure.getMessage());
    assertTrue(failure.getMessage().contains(BPMN_PROCESS), failure.getMessage());
    // the hint about a BPMS half which reports from a worker thread is meant for an adapter. It
    // would send the developer of an application looking in the wrong place
    assertFalse(failure.getMessage().contains("EventTransaction"), failure.getMessage());

  }

  @Test
  @DisplayName("The workflow module registers itself while the application starts")
  public void theWorkflowModuleRegistersItself() {

    final var request = CockpitServer.awaitRegistration();

    assertEquals("/bpms/api/v1_1/workflow-module/test-module", request.path());
    assertTrue(
        request.body().contains("http://localhost:8081/test-module"), request.body());
    assertTrue(request.body().contains("\"clerks\""), request.body());
    assertTrue(request.body().contains("\"group\":\"TEAM_LEAD\""), request.body());
    assertTrue(request.body().contains("/task-provider"), request.body());

  }

  @Test
  @DisplayName("A provider matched by its method name may answer with an object of its own")
  public void aProviderMayAnswerWithItsOwnObject() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "inspect"), UserTaskEventKind.CREATED, "bpms-event-11",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-11");
    assertTrue(request.body().contains(OwnUserTaskDetails.COMMENT), request.body());
    assertTrue(request.body().contains("\"assignee\":\"inspector\""), request.body());
    assertTrue(request.body().contains("\"inspected\":true"), request.body());
    assertTrue(request.body().contains("\"notificationDelivery\":\"SUPPRESS\""), request.body());
    assertTrue(request.body().contains("\"admittedUsers\":[\"quality-auditor\"]"), request.body());
    // what the provider left alone stays what the BPMS reported
    assertTrue(request.body().contains("\"bpmnProcessVersion\":\"1\""), request.body());

  }

  @Test
  @DisplayName("A task no method serves is reported with what the BPMS said about it")
  public void aTaskWithoutAProviderPassesThrough() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "somethingNobodyServes"), UserTaskEventKind.CREATED,
                "bpms-event-12", OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-12");
    assertTrue(request.body().contains("bpms-event-12"), request.body());
    assertTrue(request.body().contains("Approve the order"), request.body());
    assertTrue(request.body().contains("\"details\":{}"), request.body());

  }

  @Test
  @DisplayName("A provider matched by the BPMN element id runs for that element")
  public void aProviderMatchedByElementIdRuns() {

    final var aggregate = aStartedWorkflow();

    transactions
        .executeWithoutResult(status -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "decide"), UserTaskEventKind.CREATED, "bpms-event-13",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-13");
    assertTrue(request.body().contains("the BPMN element id"), request.body());

  }

  @Test
  @DisplayName("A report which was to ride the caller's transaction says so where there is none")
  public void aReportWithoutATransactionIsRefused() {

    final var aggregate = aStartedWorkflow();

    // the runner which writes the workflow aggregate requires a transaction. It does not open
    // one behind the caller's back. The extension explains what this means for a BPMS half,
    // before the message of the platform
    final var failure = assertThrows(
        IllegalStateException.class,
        () -> publisher
            .publishUserTaskEvent(
                userTaskOf(aggregate, "approve"), UserTaskEventKind.CREATED, "bpms-event-14",
                OffsetDateTime.now(), EventTransaction.CURRENT));

    assertTrue(failure.getMessage().contains("EventTransaction.CURRENT"), failure.getMessage());
    assertTrue(failure.getMessage().contains("EventTransaction.NEW"), failure.getMessage());
    assertTrue(
        failure.getMessage().contains(RecordingBpmsBridge.ADAPTER_ID), failure.getMessage());
    assertTrue(
        failure.getCause() instanceof IllegalTransactionStateException,
        String.valueOf(failure.getCause()));

  }

  @Test
  @DisplayName("A report naming another aggregate is written for the one VanillaBP serves the process with")
  public void aReportForAnotherAggregateIsServedWithVanillaBpsClass() {

    final var aggregate = aStartedWorkflow();

    // VanillaBP decides which class serves a BPMN process, even if a caller names another one.
    // The entry belongs in the store and the transaction which the workflow's own writes use
    extension
        .publishUserTaskEvent(
            userTaskOf(aggregate, "approve"), UserTaskEventKind.CREATED, "bpms-event-15",
            OffsetDateTime.now(), EventTransaction.NEW, OwnUserTaskDetails.class);

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-15");
    assertTrue(request.body().contains("\"id\":\"bpms-event-15\""), request.body());

  }

  @Test
  @DisplayName("An event of an unconfigured BPMS names the adapters which are configured")
  public void anUnknownAdapterIsNamed() {

    final var aggregate = aStartedWorkflow();
    final var elsewhere = new UserTaskReference(
        "another-bpms", WORKFLOW_MODULE, BPMN_PROCESS, "1", aggregate
            .getId()
            .toString(), RecordingBpmsBridge.WORKFLOW_ID, "task-9", "approve", "Activity_approve");

    // the report is built where the event is published. So the message reaches the code which
    // reported the event, and not a dispatcher thread which nobody watches
    final var refused = assertThrows(
        IllegalStateException.class,
        () -> transactions
            .executeWithoutResult(status -> publisher
                .publishUserTaskEvent(
                    elsewhere, UserTaskEventKind.CREATED, "bpms-event-10", OffsetDateTime.now(),
                    EventTransaction.CURRENT)));
    assertTrue(refused.getMessage().contains("another-bpms"), refused.getMessage());
    assertTrue(
        refused.getMessage().contains("Configured adapters are: test"), refused.getMessage());

    CockpitServer.awaitQuiet();
    assertTrue(
        CockpitServer
            .received()
            .stream()
            .noneMatch(request -> request.body().contains("bpms-event-10")),
        "an event of an unknown BPMS was reported");

  }

}
