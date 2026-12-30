package io.vanillabp.cockpit.extension.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.cockpit.extension.BusinessCockpitExtension;
import io.vanillabp.cockpit.extension.event.HistoryEntryEvent;
import io.vanillabp.cockpit.extension.event.RegisterWorkflowModuleEvent;
import io.vanillabp.cockpit.extension.event.ReportPayload;
import io.vanillabp.cockpit.extension.event.UserTaskEvent;
import io.vanillabp.cockpit.extension.event.WorkflowEvent;
import io.vanillabp.cockpit.extension.outbox.BusinessCockpitOperations;
import io.vanillabp.cockpit.extension.spi.BusinessCockpitBpmsBridge;
import io.vanillabp.cockpit.extension.spi.EventTransaction;
import io.vanillabp.cockpit.extension.spi.UserTaskDetailsPrefill;
import io.vanillabp.cockpit.extension.spi.UserTaskEventKind;
import io.vanillabp.cockpit.extension.spi.UserTaskReference;
import io.vanillabp.cockpit.extension.spi.WorkflowDetailsPrefill;
import io.vanillabp.cockpit.extension.spi.WorkflowEventKind;
import io.vanillabp.cockpit.extension.spi.WorkflowReference;
import io.vanillabp.cockpit.extension.test.support.WhatVanillaBpLogged;
import io.vanillabp.cockpit.extension.transport.BusinessCockpitTransport;
import io.vanillabp.integration.extension.spi.election.OpenUserTask;
import io.vanillabp.integration.extension.spi.election.WorkflowElection;
import io.vanillabp.integration.extension.spi.election.WorkflowStart;
import io.vanillabp.integration.extension.spi.handler.ExtensionHandlers;
import io.vanillabp.integration.extension.spi.service.AggregateServiceContext;
import io.vanillabp.integration.spi.PhaseOperationRegistry;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.PhaseTwoRetryLater;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.cockpit.BusinessCockpitService;

/**
 * An application adds an entry to the history of a workflow or of a user task. What it planned is
 * recorded here instead of being written into an outbox, and a dispatch is played by hand.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AddingToTheHistoryTest {

  private static final String MODULE_ID = "module";

  private static final String PROCESS_ID = "Main";

  private static final String AGGREGATE_ID = "aggregate-1";

  private static final Map<String, String> CHECK_DONE = Map.of("en", "Credit check done", "de", "Prüfung erledigt");

  private final Election election = new Election();

  private final Half half = new Half();

  private final Transport transport = new Transport();

  private final Extension extension = new Extension(half, transport, election);

  @SuppressWarnings("unchecked")
  private BusinessCockpitService<Object> service() {

    return new BusinessCockpitServiceFactory(extension).createService(new Context());

  }

  private HistoryEntryEvent theOnlyEntry() {

    assertEquals(1, extension.planned.size(), extension.planned.toString());
    return extension.planned.getFirst();

  }

  @Test
  @DisplayName("An entry carries the texts, the user and the workflow the BPMS half names right away")
  public void anEntryOfAWorkflow() {

    half.workflows = List.of("workflow-1");

    service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE, "anna");

    final var entry = theOnlyEntry();
    assertEquals(CHECK_DONE, entry.texts());
    assertEquals("anna", entry.userId());
    assertEquals("workflow-1", entry.workflowId());
    assertEquals(MODULE_ID, entry.workflowModuleId());
    assertNull(entry.userTaskId());

  }

  @Test
  @DisplayName("An entry without a user names none")
  public void anEntryWithoutAUser() {

    half.workflows = List.of("workflow-1");

    service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE);
    service().addToUserTaskHistory(AGGREGATE_ID, CHECK_DONE, "11");

    assertEquals(2, extension.planned.size());
    extension.planned.forEach(entry -> assertNull(entry.userId()));
    assertEquals("11", extension.planned.getLast().userTaskId());

  }

  /** The cockpit sorts by the time alone, so a report and an entry must never share one. */
  @Test
  @DisplayName("Reports of a change and entries get times which grow in the order of the calls")
  public void everyCallGetsALaterTime() {

    half.workflows = List.of("workflow-1");

    for (var call = 0; call < 200; call++) {
      service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE);
      service().aggregateChanged(AGGREGATE_ID);
      service().addToUserTaskHistory(AGGREGATE_ID, CHECK_DONE, "11");
      service().aggregateChanged(AGGREGATE_ID, "11");
    }

    assertEquals(800, extension.times.size());
    for (var call = 1; call < extension.times.size(); call++) {
      assertTrue(
          extension.times.get(call - 1).isBefore(extension.times.get(call)),
          extension.times.get(call - 1)
              + " and "
              + extension.times.get(call));
    }

  }

  @Test
  @DisplayName("A blank text is left out, and an entry without any text is refused with a message")
  public void anEntryNeedsAText() {

    half.workflows = List.of("workflow-1");
    final var oneBlank = new HashMap<String, String>();
    oneBlank.put("en", "Credit check done");
    oneBlank.put("de", " ");
    oneBlank.put("fr", null);

    service().addToWorkflowHistory(AGGREGATE_ID, oneBlank);
    assertEquals(Map.of("en", "Credit check done"), theOnlyEntry().texts());

    for (final var nothing : new Map[]{
        null, Map.of(), Map.of("en", "  ")
    }) {
      @SuppressWarnings("unchecked")
      final var texts = (Map<String, String>) nothing;
      final var refused = assertThrows(
          IllegalArgumentException.class, () -> service().addToWorkflowHistory(AGGREGATE_ID, texts));
      assertTrue(refused.getMessage().contains("Map.of(\"en\""), refused.getMessage());
    }
    assertEquals(1, extension.planned.size());

  }

  @Test
  @DisplayName("An entry of a user task without the id of the task is refused with a message")
  public void anEntryOfAUserTaskNeedsItsId() {

    final var refused = assertThrows(
        IllegalArgumentException.class, () -> service().addToUserTaskHistory(AGGREGATE_ID, CHECK_DONE, " "));

    assertTrue(refused.getMessage().contains("@TaskId"), refused.getMessage());
    assertTrue(refused.getMessage().contains("addToWorkflowHistory"), refused.getMessage());

  }

  @Test
  @DisplayName("Without a transaction an entry is refused, like a report of a change")
  public void anEntryNeedsATransaction() {

    extension.runsATransaction = false;

    final var refused = assertThrows(
        IllegalStateException.class, () -> service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE));

    assertTrue(refused.getMessage().contains("'@Transactional'"), refused.getMessage());
    assertTrue(refused.getMessage().contains("history of workflow aggregate"), refused.getMessage());
    assertFalse(refused.getMessage().contains("Credit check"), "the text of an entry went into a message");

  }

  @Test
  @DisplayName("A workflow module which does not report to the cockpit adds nothing and needs no transaction")
  public void aModuleWithoutACockpitAddsNothing() {

    extension.reports = false;
    extension.runsATransaction = false;

    service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE);

    assertTrue(extension.planned.isEmpty());

  }

  @Test
  @DisplayName("An aggregate without an id is refused, because nobody could tell its case")
  public void anAggregateWithoutAnId() {

    final var refused = assertThrows(
        IllegalStateException.class, () -> service().addToWorkflowHistory(new Unsaved(), CHECK_DONE));

    assertTrue(refused.getMessage().contains("no id yet"), refused.getMessage());

  }

  @Test
  @DisplayName("Each of several workflows gets the entry, with an id of its own")
  public void severalWorkflowsOfOneAggregate() {

    half.workflows = List.of("workflow-1", "workflow-2");

    service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE);

    assertEquals(
        List.of("workflow-1", "workflow-2"), extension.planned.stream().map(HistoryEntryEvent::workflowId).toList());
    assertNotEquals(extension.planned.get(0).eventId(), extension.planned.get(1).eventId());

  }

  @Test
  @DisplayName("The workflow of an open user task comes from what VanillaBP wrote down, and no BPMS is asked")
  public void theWorkflowOfAnOpenUserTask() {

    election.openTasks = List
        .of(new OpenUserTask("c8", "workflow-of-the-task", null, PROCESS_ID, "11", "approve", "Activity_1", "1"));

    service().addToUserTaskHistory(AGGREGATE_ID, CHECK_DONE, "11");

    assertEquals("workflow-of-the-task", theOnlyEntry().workflowId());
    assertEquals(0, half.asked);

  }

  @Test
  @DisplayName("A task VanillaBP wrote down without its case, but in the process of the aggregate, runs in the case")
  public void theInstanceOfAnOpenUserTaskIsItsCase() {

    half.workflows = List.of("workflow-1", "workflow-2");
    election.openTasks = List
        .of(new OpenUserTask("c8", null, "workflow-2", PROCESS_ID, "11", "approve", "Activity_1", "1"));

    service().addToUserTaskHistory(AGGREGATE_ID, CHECK_DONE, "11");

    assertEquals("workflow-2", theOnlyEntry().workflowId());

  }

  @Test
  @DisplayName("An entry of a workflow the BPMS removed for good is dropped with a warning instead of being blocked")
  public void theWorkflowIsGone(
      final CapturedOutput output) {

    half.gone = "its history was cleaned up";
    final var threeSecondsOld = new HistoryEntryEvent(
        "entry-1", MODULE_ID, null, null, OffsetDateTime.now().minusSeconds(3), CHECK_DONE, null, "host-1");

    extension.dispatch(threeSecondsOld);

    assertTrue(transport.sent.isEmpty());
    assertTrue(
        output.getAllOfThisTest().contains("Dropping an entry of the history of aggregate 'aggregate-1'"),
        output.getAllOfThisTest());
    assertTrue(output.getAllOfThisTest().contains("its history was cleaned up"));

  }

  @Test
  @DisplayName("Where the BPMS half cannot answer right away, the note of the start names the workflow")
  public void theNoteOfTheStart() {

    half.answersRightAway = false;
    election.start = Optional.of(new WorkflowStart("c8", "workflow-of-the-start", "1", true));

    service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE);
    service().addToUserTaskHistory(AGGREGATE_ID, CHECK_DONE, "11");

    assertEquals(
        List.of("workflow-of-the-start", "workflow-of-the-start"),
        extension.planned.stream().map(HistoryEntryEvent::workflowId).toList());

  }

  @Test
  @DisplayName("An entry whose workflow nobody can name yet waits in the outbox until the BPMS has written it")
  public void theWorkflowIsFoundWhenTheEntryIsDispatched() {

    half.answersRightAway = false;
    service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE);
    final var planned = theOnlyEntry();
    assertNull(planned.workflowId());

    assertThrows(PhaseTwoRetryLater.class, () -> extension.dispatch(planned));
    assertTrue(transport.sent.isEmpty());

    half.workflows = List.of("workflow-1");
    extension.dispatch(planned);

    assertEquals("workflow-1", transport.sent.getFirst().workflowId());
    assertEquals(planned.eventId(), transport.sent.getFirst().eventId());
    assertEquals(CHECK_DONE, transport.sent.getFirst().texts());

  }

  @Test
  @DisplayName("Several workflows found at the dispatch get ids which stay the same when the entry comes again")
  public void severalWorkflowsFoundAtTheDispatch() {

    half.answersRightAway = false;
    service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE);
    half.workflows = List.of("workflow-1", "workflow-2");

    extension.dispatch(theOnlyEntry());
    extension.dispatch(theOnlyEntry());

    final var ids = transport.sent.stream().map(HistoryEntryEvent::eventId).toList();
    assertEquals(4, ids.size());
    assertEquals(ids.subList(0, 2), ids.subList(2, 4));
    assertNotEquals(ids.get(0), ids.get(1));

  }

  @Test
  @DisplayName("Of several workflows, an entry of a user task goes to the one the task runs in")
  public void theTaskPicksOneOfSeveralWorkflows() {

    half.workflows = List.of("workflow-1", "workflow-2");
    half.workflowOfTheTask = "workflow-2";

    service().addToUserTaskHistory(AGGREGATE_ID, CHECK_DONE, "11");
    extension.dispatch(theOnlyEntry());
    half.workflowOfTheTask = null;
    try (var log = WhatVanillaBpLogged.withLogback()) {
      extension.dispatch(theOnlyEntry());
      assertEquals(
          1, log.trailAbout("does not know the user task any more, so the entry is sent with the first one").size(),
          "one line says that the workflow is a guess");
    }

    assertEquals(
        List.of("workflow-2", "workflow-1"), transport.sent.stream().map(HistoryEntryEvent::workflowId).toList(),
        "a task the BPMS has forgotten falls back to the first workflow");

  }

  @Test
  @DisplayName("An outbox entry which lost its texts is dropped with a warning")
  public void anEntryWithoutItsTexts(
      final CapturedOutput output) {

    extension
        .dispatch(
            PhaseTwoCall
                .of(
                    BusinessCockpitOperations.addHistoryEntry(), MODULE_ID, PROCESS_ID, AGGREGATE_ID, "c8",
                    Map.of(BusinessCockpitOperations.ARG_EVENT_ID, "entry-1")));

    assertTrue(transport.sent.isEmpty());
    assertTrue(output.getAllOfThisTest().contains("it has lost its texts"), output.getAllOfThisTest());

  }

  /** A log line about an entry must not give the text away. */
  @Test
  @DisplayName("An entry prints its id and what it is about, and no text")
  public void anEntryPrintsNoText() {

    half.workflows = List.of("workflow-1");
    service().addToWorkflowHistory(AGGREGATE_ID, CHECK_DONE);

    assertTrue(theOnlyEntry().toString().contains("workflow-1"));
    assertFalse(theOnlyEntry().toString().contains("Credit"));

  }

  /** An aggregate its application has not saved yet. */
  private static final class Unsaved {
  }

  private static final class Election implements WorkflowElection {

    private Optional<WorkflowStart> start = Optional.empty();

    private List<OpenUserTask> openTasks = List.of();

    @Override
    public String adapterIdOfWorkflow(
        final String workflowModuleId,
        final String bpmnProcessId,
        final Object workflowAggregateId) {

      throw new AssertionError("the election was asked, and it may wait for a BPMS");

    }

    @Override
    public Optional<WorkflowStart> workflowStartOf(
        final String workflowModuleId,
        final String bpmnProcessId,
        final Object workflowAggregateId) {

      return start;

    }

    @Override
    public List<OpenUserTask> openUserTasksOf(
        final String workflowModuleId,
        final String bpmnProcessId,
        final Object workflowAggregateId) {

      return openTasks;

    }

  }

  private final class Context implements AggregateServiceContext {

    @Override
    public Class<?> getWorkflowAggregateClass() {
      return String.class;
    }

    @Override
    public String getWorkflowModuleId() {
      return MODULE_ID;
    }

    @Override
    public String getBpmnProcessId() {
      return PROCESS_ID;
    }

    @Override
    public Object getWorkflowAggregateId(
        final Object workflowAggregate) {
      return workflowAggregate instanceof Unsaved ? null : workflowAggregate;
    }

    @Override
    public Object loadWorkflowAggregate(
        final Object workflowAggregateId) {
      return workflowAggregateId;
    }

    @Override
    public Object saveWorkflowAggregate(
        final Object workflowAggregate) {
      return workflowAggregate;
    }

    @Override
    public ExtensionHandlers getHandlers() {
      return null;
    }

    @Override
    public WorkflowElection getElection() {
      return election;
    }

  }

  /** Records what would be written into the outbox, and dispatches it when a test says so. */
  private static final class Extension extends BusinessCockpitExtension {

    private final BusinessCockpitBpmsBridge half;

    private final List<HistoryEntryEvent> planned = new ArrayList<>();

    /** The times of everything which was planned, in the order of the calls. */
    private final List<OffsetDateTime> times = new ArrayList<>();

    private boolean reports = true;

    private boolean runsATransaction = true;

    private Extension(
        final BusinessCockpitBpmsBridge half,
        final BusinessCockpitTransport transport,
        final WorkflowElection election) {

      super(null, transport, List.of(half), List.of(), noAggregateClasses(), null, null, null, () -> election);
      this.half = half;

    }

    @Override
    public Optional<BusinessCockpitBpmsBridge> theOnlyBridge() {
      return Optional.of(half);
    }

    private static ExtensionHandlers noAggregateClasses() {

      return (ExtensionHandlers) Proxy
          .newProxyInstance(
              ExtensionHandlers.class.getClassLoader(),
              new Class<?>[]{
                  ExtensionHandlers.class
              },
              (
                  proxy,
                  method,
                  args) -> Optional.empty());

    }

    private void dispatch(
        final HistoryEntryEvent entry) {

      dispatch(
          PhaseTwoCall
              .of(
                  BusinessCockpitOperations.addHistoryEntry(), MODULE_ID, PROCESS_ID, AGGREGATE_ID, "c8",
                  Map.of(BusinessCockpitOperations.ARG_EVENT_ID, entry.eventId()),
                  ReportPayload.of(entry)));

    }

    private void dispatch(
        final PhaseTwoCall call) {

      final var registry = new PhaseOperationRegistry();
      registerOperations(registry);
      registry.dispatchFor(call.operation()).orElseThrow().dispatch(call, false);

    }

    @Override
    public boolean reportsWorkflows() {
      return reports;
    }

    @Override
    public boolean reportsUserTasks() {
      return reports;
    }

    @Override
    public boolean reportsAnythingOf(
        final String workflowModuleId) {
      return reports;
    }

    @Override
    public boolean aTransactionIsOpenFor(
        final Class<?> workflowAggregateClass) {
      return runsATransaction;
    }

    @Override
    public boolean addHistoryEntry(
        final String adapterId,
        final String bpmnProcessId,
        final String workflowAggregateId,
        final HistoryEntryEvent entry,
        final Class<?> workflowAggregateClass) {

      planned.add(entry);
      times.add(entry.timestamp());
      return true;

    }

    @Override
    public boolean publishWorkflowEvent(
        final WorkflowReference workflow,
        final WorkflowEventKind kind,
        final String bpmsEventId,
        final OffsetDateTime timestamp,
        final EventTransaction transaction,
        final Class<?> workflowAggregateClass) {

      return times.add(timestamp);

    }

    @Override
    public boolean publishUserTaskEvent(
        final UserTaskReference userTask,
        final UserTaskEventKind kind,
        final String bpmsEventId,
        final OffsetDateTime timestamp,
        final EventTransaction transaction,
        final Class<?> workflowAggregateClass) {

      return times.add(timestamp);

    }

    @Override
    public <T> T readInOneTransaction(
        final Class<?> workflowAggregateClass,
        final Supplier<T> question) {

      return question.get();

    }

  }

  private static final class Transport implements BusinessCockpitTransport {

    private final List<HistoryEntryEvent> sent = new ArrayList<>();

    @Override
    public String describe() {
      return "the transport of the test";
    }

    @Override
    public void publishUserTaskEvent(
        final UserTaskEvent event) {
    }

    @Override
    public void publishWorkflowEvent(
        final WorkflowEvent event) {
    }

    @Override
    public void registerWorkflowModule(
        final RegisterWorkflowModuleEvent event) {
    }

    @Override
    public void addHistoryEntry(
        final HistoryEntryEvent event) {
      sent.add(event);
    }

  }

  /** A BPMS half which knows the workflows a test gives it. */
  private static final class Half implements BusinessCockpitBpmsBridge {

    private List<String> workflows = List.of();

    private String workflowOfTheTask;

    private boolean answersRightAway = true;

    private int asked;

    private String gone;

    @Override
    public Optional<String> whyTheWorkflowIsGone(
        final String workflowModuleId,
        final String bpmnProcessId,
        final String workflowAggregateId,
        final boolean theWaitIsOver) {
      return Optional.ofNullable(gone);
    }

    @Override
    public String adapterId() {
      return "c8";
    }

    @Override
    public String adapterType() {
      return "test";
    }

    @Override
    public Optional<UserTaskDetailsPrefill> prefilledUserTaskDetails(
        final UserTaskReference userTask) {
      return Optional.empty();
    }

    @Override
    public Optional<WorkflowDetailsPrefill> prefilledWorkflowDetails(
        final WorkflowReference workflow) {
      return Optional.empty();
    }

    @Override
    public Optional<List<WorkflowReference>> workflowsOfAggregateRightAway(
        final String workflowModuleId,
        final String bpmnProcessId,
        final String workflowAggregateId) {

      return answersRightAway
          ? Optional.of(workflowsOfAggregate(workflowModuleId, bpmnProcessId, workflowAggregateId))
          : Optional.empty();

    }

    @Override
    public List<WorkflowReference> workflowsOfAggregate(
        final String workflowModuleId,
        final String bpmnProcessId,
        final String workflowAggregateId) {

      asked++;
      return workflows
          .stream()
          .map(
              workflowId -> new WorkflowReference(
                  "c8", workflowModuleId, bpmnProcessId, "1", workflowAggregateId, workflowId))
          .toList();

    }

    @Override
    public List<UserTaskReference> userTasksOfAggregate(
        final String workflowModuleId,
        final String bpmnProcessId,
        final String workflowAggregateId,
        final List<String> userTaskIds) {

      return userTaskIds
          .stream()
          .map(
              userTaskId -> new UserTaskReference(
                  "c8", workflowModuleId, bpmnProcessId, "1", workflowAggregateId, "workflow-1", userTaskId, null, null))
          .toList();

    }

    @Override
    public Optional<UserTaskReference> userTaskOfAggregate(
        final String workflowModuleId,
        final String bpmnProcessId,
        final String workflowAggregateId,
        final String userTaskId) {

      return Optional
          .ofNullable(workflowOfTheTask)
          .map(
              workflowId -> new UserTaskReference(
                  "c8", workflowModuleId, bpmnProcessId, "1", workflowAggregateId, workflowId, userTaskId, null, null));

    }

  }

}
