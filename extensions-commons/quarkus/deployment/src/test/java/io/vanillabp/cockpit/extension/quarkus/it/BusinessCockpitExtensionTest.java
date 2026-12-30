package io.vanillabp.cockpit.extension.quarkus.it;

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
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.cockpit.extension.BusinessCockpitExtension;
import io.vanillabp.cockpit.extension.spi.BusinessCockpitEventPublisher;
import io.vanillabp.cockpit.extension.spi.EventTransaction;
import io.vanillabp.cockpit.extension.spi.UserTaskEventKind;
import io.vanillabp.cockpit.extension.spi.WorkflowEventKind;
import io.vanillabp.cockpit.extension.spi.WorkflowReference;
import io.vanillabp.cockpit.extension.test.support.CockpitServer;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;
import jakarta.transaction.UserTransaction;

/**
 * The Business Cockpit extension inside a booted Quarkus application, from the event a BPMS
 * reported to the request the cockpit server receives.
 * <p>
 * It runs through the same steps as the Spring Boot test of this extension. It exists because a
 * correct core says nothing about whether the glue code of a platform ever calls it.
 */
@ExtendWith(SuppressOutputExtension.class)
public class BusinessCockpitExtensionTest {

  private static final String WORKFLOW_MODULE = "test-module";

  private static final String BPMN_PROCESS = "TestProcess";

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
              // the test class runs in the application's class loader, so the class it uses to
              // talk to the cockpit server has to be reachable from there as well. This leads to a
              // second copy of the class. The two copies agree on what arrived because both ask
              // the running server over HTTP.
              .addClass(CockpitServer.class))
      .overrideRuntimeConfigKey(
          "vanillabp.cockpit.rest.base-url", CockpitServer.baseUrl());

  @Inject
  TestWorkflowService workflowService;

  @Inject
  TestAggregatePersistence aggregates;

  @Inject
  TestBpmsBridge bridge;

  @Inject
  BusinessCockpitEventPublisher publisher;

  @Inject
  UserTransaction transaction;

  @Inject
  BusinessCockpitExtension extension;

  @Inject
  TestWorkflowAwareness awareness;

  @BeforeEach
  public void forgetWhatArrivedBefore() {

    CockpitServer.forgetRequests();
    bridge.namesWorkflowsRightAway(true);
    bridge.writesTheWorkflowAfter(0);
    bridge.reportsAChangedUserTaskRightAway(true);
    bridge.writesTheTaskAfter(0);
    bridge.forgetLookups();

  }

  private TestAggregate aStartedWorkflow() throws Exception {

    transaction.begin();
    try {
      final var aggregate = new TestAggregate();
      aggregate.setCustomer("Anna");
      final var started = workflowService.processes().startWorkflow(aggregate);
      transaction.commit();
      return started;
    } catch (final RuntimeException e) {
      transaction.rollback();
      throw e;
    }

  }

  /**
   * The workflow has no row of VanillaBP, like one which started before VanillaBP wrote such rows. Only
   * a BPMS knows it, and asking one may take time. So it is asked, and the report is sent, but never
   * inside a transaction.
   */
  @Test
  @DisplayName("A change of a workflow VanillaBP wrote nothing down about is reported, and its BPMS is asked outside any transaction")
  public void aChangeOfAWorkflowWithoutARowIsReported() throws Exception {

    final var startedLongAgo = new TestAggregate();
    startedLongAgo.setCustomer("Agatha");
    final var aggregateId = aggregates.save(startedLongAgo).getId().toString();

    transaction.begin();
    extension
        .publishWorkflowChangeResolvedWhenDispatched(
            null, WORKFLOW_MODULE, BPMN_PROCESS, aggregateId, null, null, OffsetDateTime
                .now(),
            TestAggregate.class);
    transaction.commit();

    CockpitServer.awaitRequestOf("/workflow/workflow-1/updated", "workflow of Agatha");
    assertEquals(Boolean.TRUE, awareness.askedWithARequestContextAndWithoutATransaction(aggregateId));

  }

  @Test
  @DisplayName("A user task the BPMS reported reaches the cockpit, enriched by the application")
  public void aReportedUserTaskReachesTheCockpit() throws Exception {

    final var aggregate = aStartedWorkflow();

    transaction.begin();
    publisher
        .publishUserTaskEvent(
            TestBpmsBridge
                .userTask(
                    WORKFLOW_MODULE, BPMN_PROCESS, aggregate.getId().toString(),
                    TestBpmsBridge.USER_TASK_ID),
            UserTaskEventKind.CREATED, "bpms-event-1", OffsetDateTime.now(),
            EventTransaction.CURRENT);
    transaction.commit();

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-1");
    assertTrue(request.body().contains("\"id\":\"bpms-event-1\""), request.body());
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertTrue(request.body().contains("\"event\":\"CREATED\""), request.body());
    assertTrue(request.body().contains("\"candidateGroups\":[\"approvers\"]"), request.body());
    assertTrue(request.body().contains("Approve the order"), request.body());

  }

  @Test
  @DisplayName("The platform saves nothing after a user-task details provider, and this store keeps the change regardless")
  public void aUserTaskProviderIsNotSavedForByThePlatform() throws Exception {

    final var aggregate = aStartedWorkflow();
    aggregates.forgetSaves();

    transaction.begin();
    publisher
        .publishUserTaskEvent(
            TestBpmsBridge
                .userTask(
                    WORKFLOW_MODULE, BPMN_PROCESS, aggregate.getId().toString(),
                    TestBpmsBridge.USER_TASK_ID),
            UserTaskEventKind.CREATED, "bpms-event-6", OffsetDateTime.now(),
            EventTransaction.CURRENT);
    transaction.commit();

    CockpitServer.awaitRequestOf("/usertask/created", "bpms-event-6");
    assertFalse(
        aggregates.sawSaveOf(aggregate.getId()),
        "the platform saved the aggregate a details provider was handed");
    // and the note the provider wrote can be read from the store anyway. This application keeps
    // its aggregates in a map and hands out the very object it holds, so a change to it is
    // stored the moment it is made. This is what the test found, not a promise anybody makes.
    // What happens to an unsaved change depends on the persistence, and every persistence
    // handles it differently.
    assertEquals(
        TestWorkflowService.APPROVE_NOTE, aggregates.byId(aggregate.getId()).getNote());

  }

  @Test
  @DisplayName("The platform saves nothing after a workflow details provider either")
  public void aWorkflowProviderIsNotSavedForByThePlatform() throws Exception {

    final var aggregate = aStartedWorkflow();
    aggregates.forgetSaves();

    transaction.begin();
    publisher
        .publishWorkflowEvent(
            new WorkflowReference(
                TestBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, TestBpmsBridge.PROCESS_VERSION, aggregate
                    .getId()
                    .toString(), TestBpmsBridge.WORKFLOW_ID),
            WorkflowEventKind.CREATED, "bpms-event-7", OffsetDateTime.now(),
            EventTransaction.CURRENT);
    transaction.commit();

    CockpitServer.awaitRequestOf("/workflow/created", "bpms-event-7");
    assertFalse(
        aggregates.sawSaveOf(aggregate.getId()),
        "the platform saved the aggregate a workflow details provider was handed");
    assertEquals(
        TestWorkflowService.WORKFLOW_NOTE, aggregates.byId(aggregate.getId()).getWorkflowNote());

  }

  /**
   * The first of the two entries is refused once, so it arrives after the second and with the time
   * and the id it had before. The cockpit sorts by the time, and ignores an id it has.
   */
  @Test
  @DisplayName("Two entries of the history written in one transaction both arrive, and their times say the order")
  public void everyEntryOfTheHistoryArrives() throws Exception {

    final var aggregate = aStartedWorkflow();
    final var first = "first entry about %s".formatted(aggregate.getId());
    final var second = "second entry about %s".formatted(aggregate.getId());
    CockpitServer.refuseRequestsAbout(first, 1);

    transaction.begin();
    workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", first), "anna");
    workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", second));
    transaction.commit();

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
  public void reportsAndEntriesShareOneOrder() throws Exception {

    final var aggregate = aStartedWorkflow();
    final var before = "before the change of %s".formatted(aggregate.getId());
    final var between = "after the change of %s".formatted(aggregate.getId());

    transaction.begin();
    workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", before));
    workflowService.businessCockpit().aggregateChanged(aggregate);
    workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", between));
    // an engine which tells its events in milliseconds, like the end of a case
    publisher
        .publishWorkflowEvent(
            new WorkflowReference(
                TestBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, "1", aggregate.getId()
                    .toString(), TestBpmsBridge.WORKFLOW_ID),
            WorkflowEventKind.COMPLETED, "end of "
                + aggregate.getId(),
            OffsetDateTime.now().truncatedTo(ChronoUnit.MILLIS), EventTransaction.CURRENT);
    transaction.commit();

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
  public void anEntryOfAUserTaskArrives() throws Exception {

    final var aggregate = aStartedWorkflow();
    final var text = "entry about a task of %s".formatted(aggregate.getId());
    bridge.namesWorkflowsRightAway(false);
    bridge.writesTheWorkflowAfter(1);

    transaction.begin();
    workflowService.businessCockpit().addToUserTaskHistory(aggregate, Map.of("en", text), "task-7");
    transaction.commit();

    final var arrived = CockpitServer.awaitRequest("/usertask/task-7/history", text);
    assertTrue(arrived.body().contains("\"userTaskId\":\"task-7\""), arrived.body());
    assertTrue(arrived.body().contains("\"workflowId\":\"workflow-1\""), arrived.body());

  }

  @Test
  @DisplayName("A rolled back transaction leaves no entry in the history")
  public void aRollbackLeavesNoEntry() throws Exception {

    final var aggregate = aStartedWorkflow();
    final var text = "never happened to %s".formatted(aggregate.getId());

    transaction.begin();
    workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", text));
    transaction.rollback();

    CockpitServer.awaitQuiet();
    assertTrue(CockpitServer.received().stream().noneMatch(request -> request.body().contains(text)));

  }

  @Test
  @DisplayName("An entry of the history without a transaction is refused")
  public void anEntryWithoutATransactionIsRefused() throws Exception {

    final var aggregate = aStartedWorkflow();

    final var refused = assertThrows(
        IllegalStateException.class,
        () -> workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", "outside")));

    assertTrue(refused.getMessage().contains("needs a transaction"), refused.getMessage());

  }

  /** A cockpit of version 1.0 has no path for the history and answers 404. */
  @Test
  @DisplayName("A cockpit without a history blocks nothing: the entry is dropped and the next report arrives")
  public void aCockpitWithoutAHistoryBlocksNothing() throws Exception {

    final var aggregate = aStartedWorkflow();
    CockpitServer.doesNotKnow("/history");

    transaction.begin();
    workflowService.businessCockpit().addToWorkflowHistory(aggregate, Map.of("en", "text nobody may log"));
    workflowService.businessCockpit().aggregateChanged(aggregate);
    transaction.commit();

    CockpitServer.awaitRequestOf("/workflow/workflow-1/updated", "\"businessId\"");
    // the server knows the path again, and an entry which was still waiting would arrive now
    CockpitServer.forgetRequests();
    CockpitServer.awaitQuiet();
    assertTrue(CockpitServer.matching("/history").isEmpty(), "the entry was sent again");

  }

  @Test
  @DisplayName("An event reported outside a transaction gets one of its own")
  public void anEventReportedWithoutATransactionGetsOne() throws Exception {

    final var aggregate = aStartedWorkflow();

    publisher
        .publishWorkflowEvent(
            new WorkflowReference(
                TestBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, TestBpmsBridge.PROCESS_VERSION, aggregate
                    .getId()
                    .toString(), TestBpmsBridge.WORKFLOW_ID),
            WorkflowEventKind.CREATED, "bpms-event-2", OffsetDateTime.now(),
            EventTransaction.NEW);

    final var request = CockpitServer.awaitRequest("/workflow/created", "bpms-event-2");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertTrue(request.body().contains("workflow of Anna"), request.body());

  }

  @Test
  @DisplayName("A report carries the state of its event and not the state of the moment it is sent")
  public void aReportCarriesTheStateOfItsEvent() throws Exception {

    final var aggregate = aStartedWorkflow();
    // the first attempt is refused, so the report leaves this application after the case below
    // was changed. Whenever the outbox gets to it, the report holds what was true at the event
    CockpitServer.refuseRequestsAbout("bpms-event-22", 1);

    transaction.begin();
    publisher
        .publishUserTaskEvent(
            TestBpmsBridge
                .userTask(
                    WORKFLOW_MODULE, BPMN_PROCESS, aggregate.getId().toString(),
                    TestBpmsBridge.USER_TASK_ID),
            UserTaskEventKind.CREATED, "bpms-event-22", OffsetDateTime.now(),
            EventTransaction.CURRENT);
    transaction.commit();

    transaction.begin();
    aggregates.byId(aggregate.getId()).setCustomer("Berta");
    transaction.commit();

    final var request = CockpitServer.awaitRequest("/usertask/created", "bpms-event-22");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertFalse(request.body().contains("Berta"), request.body());
    assertEquals("Berta", aggregates.byId(aggregate.getId()).getCustomer());

  }

  @Test
  @DisplayName("A completed task is reported with the business data it was completed with")
  public void aCompletedTaskCarriesItsBusinessData() throws Exception {

    final var aggregate = aStartedWorkflow();

    transaction.begin();
    publisher
        .publishUserTaskEvent(
            TestBpmsBridge
                .userTask(
                    WORKFLOW_MODULE, BPMN_PROCESS, aggregate.getId().toString(),
                    TestBpmsBridge.USER_TASK_ID),
            UserTaskEventKind.COMPLETED, "bpms-event-8", OffsetDateTime.now(),
            EventTransaction.CURRENT);
    transaction.commit();

    final var request = CockpitServer.awaitAnyRequest("/usertask/task-1/completed");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertTrue(request.body().contains("\"event\":\"COMPLETED\""), request.body());

  }

  @Test
  @DisplayName("A suspension and an activation of a task are reported with their identifiers alone")
  public void aSuspensionOfATaskCarriesNoBusinessData() throws Exception {

    final var aggregate = aStartedWorkflow();
    bridge.forgetLookups();
    final var userTask = TestBpmsBridge
        .userTask(
            WORKFLOW_MODULE, BPMN_PROCESS, aggregate.getId().toString(),
            TestBpmsBridge.USER_TASK_ID);

    transaction.begin();
    publisher
        .publishUserTaskEvent(
            userTask, UserTaskEventKind.SUSPENDED, "bpms-event-suspended", OffsetDateTime.now(),
            EventTransaction.CURRENT);
    transaction.commit();
    transaction.begin();
    publisher
        .publishUserTaskEvent(
            userTask, UserTaskEventKind.ACTIVATED, "bpms-event-activated", OffsetDateTime.now(),
            EventTransaction.CURRENT);
    transaction.commit();

    final var suspended = CockpitServer
        .awaitRequest("/usertask/task-1/suspended", "bpms-event-suspended");
    assertFalse(suspended.body().contains("\"customer\":\"Anna\""), suspended.body());
    CockpitServer.awaitRequest("/usertask/task-1/activated", "bpms-event-activated");
    // neither the BPMS half nor the details provider was asked
    assertEquals(0, bridge.taskReads());

  }

  @Test
  @DisplayName("A suspension of a workflow reaches the cockpit")
  public void aSuspensionOfAWorkflowReachesTheCockpit() throws Exception {

    final var aggregate = aStartedWorkflow();

    transaction.begin();
    publisher
        .publishWorkflowEvent(
            new WorkflowReference(
                TestBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, TestBpmsBridge.PROCESS_VERSION, aggregate
                    .getId()
                    .toString(), TestBpmsBridge.WORKFLOW_ID),
            WorkflowEventKind.SUSPENDED, "bpms-event-workflow-suspended", OffsetDateTime.now(),
            EventTransaction.CURRENT);
    transaction.commit();

    final var request = CockpitServer
        .awaitRequest("/workflow/workflow-1/suspended", "bpms-event-workflow-suspended");
    assertFalse(request.body().contains("workflow of Anna"), request.body());

  }

  @Test
  @DisplayName("A finished workflow is reported with the business data it ended with")
  public void aFinishedWorkflowCarriesItsBusinessData() throws Exception {

    final var aggregate = aStartedWorkflow();

    transaction.begin();
    publisher
        .publishWorkflowEvent(
            new WorkflowReference(
                TestBpmsBridge.ADAPTER_ID, WORKFLOW_MODULE, BPMN_PROCESS, TestBpmsBridge.PROCESS_VERSION, aggregate
                    .getId()
                    .toString(), TestBpmsBridge.WORKFLOW_ID),
            WorkflowEventKind.COMPLETED, "bpms-event-9", OffsetDateTime.now(),
            EventTransaction.CURRENT);
    transaction.commit();

    final var request = CockpitServer.awaitAnyRequest("/workflow/workflow-1/completed");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());
    assertTrue(request.body().contains("workflow of Anna"), request.body());

  }

  @Test
  @DisplayName("aggregateChanged reports the workflows of the aggregate")
  public void aggregateChangedReportsTheWorkflows() throws Exception {

    final var aggregate = aStartedWorkflow();

    transaction.begin();
    workflowService.businessCockpit().aggregateChanged(aggregate);
    transaction.commit();

    final var request = CockpitServer.awaitAnyRequest("/workflow/workflow-1/updated");
    assertTrue(request.body().contains("\"updated\":true"), request.body());

  }

  @Test
  @DisplayName("A change the BPMS half cannot name right away is reported once the BPMS wrote the workflow")
  public void aggregateChangedIsResolvedWhenItIsDispatched() throws Exception {

    final var aggregate = aStartedWorkflow();
    // a BPMS which writes a storage behind its engine: the workflow of the change cannot be
    // found in the application's transaction, and the first lookup at the dispatch still finds
    // nothing
    bridge.namesWorkflowsRightAway(false);
    bridge.writesTheWorkflowAfter(1);
    bridge.forgetLookups();

    transaction.begin();
    workflowService.businessCockpit().aggregateChanged(aggregate);
    // nothing was asked of the BPMS in the application's transaction
    assertEquals(0, bridge.workflowLookups());
    transaction.commit();

    // the empty first answer was tried again instead of being dropped. A report of an earlier
    // test lands on the same path, so the test waits for the second lookup before it reads the
    // path
    final var deadline = System.currentTimeMillis() + 15_000;
    while ((bridge.workflowLookups() < 2) && (System.currentTimeMillis() < deadline)) {
      Thread.sleep(50);
    }
    assertEquals(2, bridge.workflowLookups());
    final var request = CockpitServer.awaitAnyRequest("/workflow/workflow-1/updated");
    assertTrue(request.body().contains("workflow of Anna"), request.body());

  }

  @Test
  @DisplayName("aggregateChanged with task ids reports those tasks")
  public void aggregateChangedReportsTheNamedTasks() throws Exception {

    final var aggregate = aStartedWorkflow();

    transaction.begin();
    workflowService.businessCockpit().aggregateChanged(aggregate, TestBpmsBridge.USER_TASK_ID);
    transaction.commit();

    final var request = CockpitServer.awaitAnyRequest("/usertask/task-1/updated");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());

  }

  @Test
  @DisplayName("A changed user task the BPMS half cannot report right away is reported once the BPMS wrote the task")
  public void aggregateChangedOfATaskIsResolvedWhenItIsDispatched() throws Exception {

    final var aggregate = aStartedWorkflow();
    // a BPMS which writes a storage behind its engine: the report cannot be built in the
    // application's transaction, and the first read at the dispatch still finds nothing
    bridge.reportsAChangedUserTaskRightAway(false);
    bridge.writesTheTaskAfter(1);
    bridge.forgetLookups();

    transaction.begin();
    workflowService.businessCockpit().aggregateChanged(aggregate, TestBpmsBridge.USER_TASK_ID);
    // nothing was asked of the BPMS in the application's transaction
    assertEquals(0, bridge.taskReads());
    transaction.commit();

    // the empty first answer was tried again instead of being dropped. A report of an earlier
    // test lands on the same path, so the test waits for the second read before it reads the
    // path
    final var deadline = System.currentTimeMillis() + 15_000;
    while ((bridge.taskReads() < 2) && (System.currentTimeMillis() < deadline)) {
      Thread.sleep(50);
    }
    assertEquals(2, bridge.taskReads());
    final var request = CockpitServer.awaitAnyRequest("/usertask/task-1/updated");
    assertTrue(request.body().contains("\"customer\":\"Anna\""), request.body());

  }

  @Test
  @DisplayName("getUserTask answers what the cockpit would show, and reports nothing")
  public void getUserTaskAnswersWithoutReporting() throws Exception {

    final var aggregate = aStartedWorkflow();

    final var userTask = workflowService
        .businessCockpit()
        .getUserTask(aggregate, TestBpmsBridge.USER_TASK_ID);

    assertNotNull(userTask);
    assertTrue(userTask.isPresent());
    assertEquals("Anna", userTask.get().getDetails().get("customer"));
    assertEquals("Approve the order", userTask.get().getTitle().get("en"));
    CockpitServer.awaitQuiet();
    assertTrue(
        CockpitServer
            .received()
            .stream()
            .noneMatch(request -> request.path().contains("usertask")),
        "reading a user task reported something to the cockpit");

  }

  @Test
  @DisplayName("A read answers with what the caller changed and has not written yet")
  public void getUserTaskSeesWhatTheCallerHasNotWrittenYet() throws Exception {

    final var aggregate = aStartedWorkflow();
    aggregates.forgetSaves();

    transaction.begin();
    aggregates.byId(aggregate.getId()).setCustomer("Bea");
    final var userTask = workflowService
        .businessCockpit()
        .getUserTask(aggregate, TestBpmsBridge.USER_TASK_ID);
    transaction.commit();

    assertNotNull(userTask);
    assertTrue(userTask.isPresent());
    assertEquals("Bea", userTask.get().getDetails().get("customer"));
    assertEquals(List.of(Boolean.TRUE), bridge.tasksLookedUpInATransaction());
    assertFalse(
        aggregates.sawSaveOf(aggregate.getId()),
        "reading a user task saved the workflow aggregate");

  }

  @Test
  @DisplayName("A read from a caller without a transaction gets an answer")
  public void getUserTaskWithoutATransactionAnswers() throws Exception {

    final var aggregate = aStartedWorkflow();

    // this is what a REST endpoint does: it asks about a task without opening a transaction
    final var userTask = workflowService
        .businessCockpit()
        .getUserTask(aggregate, TestBpmsBridge.USER_TASK_ID);

    assertNotNull(userTask);
    assertTrue(userTask.isPresent());
    assertEquals("Anna", userTask.get().getDetails().get("customer"));
    // the read opened a transaction of its own, so the engine and the aggregate were asked in
    // one unit of work here as well
    assertEquals(List.of(Boolean.TRUE), bridge.tasksLookedUpInATransaction());

  }

  @Test
  @DisplayName("A report from a caller without a transaction says what to do about it")
  public void aggregateChangedWithoutATransactionSaysWhatToDo() throws Exception {

    final var aggregate = aStartedWorkflow();

    final var failure = assertThrows(
        IllegalStateException.class,
        () -> workflowService.businessCockpit().aggregateChanged(aggregate));

    assertTrue(failure.getMessage().contains("needs a transaction"), failure.getMessage());
    assertTrue(failure.getMessage().contains("@Transactional"), failure.getMessage());
    assertTrue(failure.getMessage().contains(BPMN_PROCESS), failure.getMessage());
    // the sentence about a BPMS half which reports from a worker thread is meant for an
    // adapter. It would send an application to look in the wrong place
    assertFalse(failure.getMessage().contains("EventTransaction"), failure.getMessage());

  }

  @Test
  @DisplayName("A report which was to ride the caller's transaction says so where there is none")
  public void aReportWithoutATransactionIsRefused() throws Exception {

    final var aggregate = aStartedWorkflow();

    // the writes of the workflow aggregate go through a runner which demands a transaction
    // instead of opening one behind the caller's back. The extension explains what that means
    // for a BPMS half, before the platform's own wording
    final var failure = assertThrows(
        IllegalStateException.class,
        () -> publisher
            .publishUserTaskEvent(
                TestBpmsBridge
                    .userTask(
                        WORKFLOW_MODULE, BPMN_PROCESS, aggregate.getId().toString(),
                        TestBpmsBridge.USER_TASK_ID),
                UserTaskEventKind.CREATED, "bpms-event-3", OffsetDateTime.now(),
                EventTransaction.CURRENT));

    assertTrue(failure.getMessage().contains("EventTransaction.CURRENT"), failure.getMessage());
    assertTrue(failure.getMessage().contains("EventTransaction.NEW"), failure.getMessage());
    assertTrue(failure.getMessage().contains(TestBpmsBridge.ADAPTER_ID), failure.getMessage());

  }

  @Test
  @DisplayName("The workflow module registers itself while the application starts")
  public void theWorkflowModuleRegistersItself() {

    final var request = CockpitServer.awaitRegistration();

    assertEquals("/bpms/api/v1_1/workflow-module/test-module", request.path());
    assertTrue(request.body().contains("http://localhost:8081/test-module"), request.body());
    assertTrue(request.body().contains("\"clerks\""), request.body());

  }

}
