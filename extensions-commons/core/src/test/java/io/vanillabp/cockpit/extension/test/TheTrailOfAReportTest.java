package io.vanillabp.cockpit.extension.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.sun.net.httpserver.HttpServer;

import io.vanillabp.cockpit.extension.BusinessCockpitAssembly;
import io.vanillabp.cockpit.extension.BusinessCockpitExtension;
import io.vanillabp.cockpit.extension.config.BusinessCockpitConfiguration;
import io.vanillabp.cockpit.extension.config.ConfigurationKeys;
import io.vanillabp.cockpit.extension.config.KafkaTransportConfiguration;
import io.vanillabp.cockpit.extension.config.RestTransportConfiguration;
import io.vanillabp.cockpit.extension.event.HistoryEntryEvent;
import io.vanillabp.cockpit.extension.event.RegisterWorkflowModuleEvent;
import io.vanillabp.cockpit.extension.event.UserTaskEvent;
import io.vanillabp.cockpit.extension.event.WorkflowEvent;
import io.vanillabp.cockpit.extension.outbox.BusinessCockpitOutbox;
import io.vanillabp.cockpit.extension.spi.BusinessCockpitBpmsBridge;
import io.vanillabp.cockpit.extension.spi.EventTransaction;
import io.vanillabp.cockpit.extension.spi.UserTaskDetailsPrefill;
import io.vanillabp.cockpit.extension.spi.UserTaskEventKind;
import io.vanillabp.cockpit.extension.spi.UserTaskReference;
import io.vanillabp.cockpit.extension.spi.WorkflowDetailsPrefill;
import io.vanillabp.cockpit.extension.spi.WorkflowEventKind;
import io.vanillabp.cockpit.extension.spi.WorkflowReference;
import io.vanillabp.cockpit.extension.templating.Templating;
import io.vanillabp.cockpit.extension.test.support.WhatVanillaBpLogged;
import io.vanillabp.cockpit.extension.transport.BusinessCockpitTransport;
import io.vanillabp.cockpit.extension.transport.KafkaTransport;
import io.vanillabp.cockpit.extension.transport.RestTransport;
import io.vanillabp.integration.extension.spi.election.WorkflowElection;
import io.vanillabp.integration.extension.spi.handler.ExtensionHandlers;
import io.vanillabp.integration.extension.spi.resolver.TransactionRunnerResolver;
import io.vanillabp.integration.spi.PhaseOperationRegistry;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.PhaseTwoOutbox;
import io.vanillabp.integration.spi.PhaseTwoPermanentFailure;
import io.vanillabp.integration.spi.PhaseTwoRetryLater;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.spi.observability.LogContext;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * With DEBUG on <code>io.vanillabp.trail</code> a reader follows a report to the answer of the
 * cockpit. The two platform modules follow a report which arrives. This test looks at the ways a
 * report can end otherwise, and at what no line may say.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TheTrailOfAReportTest {

  private static final String MODULE = ConfigurationFixture.WORKFLOW_MODULE;

  private static final String PROCESS = "Process";

  private static final String AGGREGATE = "workflow.aggregate.id=4711";

  /** Stands for everything a person wrote: a name, a title, a note, the text of an exception. */
  private static final String PERSONAL = "Jane Doe";

  private static final UserTaskReference USER_TASK = new UserTaskReference(
      "c8", MODULE, PROCESS, "1", "4711", "workflow-1", "task-1", "approve", "Activity_1");

  private static final WorkflowReference WORKFLOW = new WorkflowReference(
      "c8", MODULE, PROCESS, "1", "4711", "workflow-1");

  private final BusinessCockpitBpmsBridge bridge = mock(BusinessCockpitBpmsBridge.class);

  private final ExtensionHandlers handlers = mock(ExtensionHandlers.class);

  private final PhaseTwoOutbox store = mock(PhaseTwoOutbox.class);

  private final WorkflowElection election = mock(WorkflowElection.class);

  private PhaseOperationRegistry operations;

  private final List<PhaseTwoCall> planned = new ArrayList<>();

  private final WhatVanillaBpLogged log = WhatVanillaBpLogged.withLogback();

  private HttpServer cockpit;

  private int status = 200;

  private String retryAfter;

  private String tokenAnswer;

  @BeforeEach
  public void aHalfAndAStore() throws Exception {

    when(bridge.adapterId()).thenReturn("c8");
    when(bridge.prefilledUserTaskDetails(any()))
        .thenReturn(
            Optional
                .of(UserTaskDetailsPrefill.builder().assignee(PERSONAL).bpmnTaskName(PERSONAL).comment(PERSONAL)
                    .initiator(
                        PERSONAL)
                    .build()));
    when(bridge.prefilledWorkflowDetails(any()))
        .thenReturn(Optional.of(new WorkflowDetailsPrefill("1", "4711", PERSONAL, PERSONAL)));
    when(handlers.workflowAggregateOf(anyString(), anyString())).thenReturn(Optional.empty());
    when(handlers.invoke(any())).thenReturn(Optional.empty());
    when(store.schedule(any())).thenAnswer(call -> planned.add(call.getArgument(0)));
    when(store.scheduleReplacingWhatIsStillWaiting(any())).thenAnswer(call -> planned.add(call.getArgument(0)));

    cockpit = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    cockpit.createContext("/", exchange -> {
      if (exchange.getRequestURI().getPath().equals("/token")) {
        final var answer = tokenAnswer.getBytes();
        exchange.sendResponseHeaders(200, answer.length);
        exchange.getResponseBody().write(answer);
      } else {
        if (retryAfter != null) {
          exchange.getResponseHeaders().add("Retry-After", retryAfter);
        }
        exchange.sendResponseHeaders(status, -1);
      }
      exchange.close();
    });
    cockpit.start();

  }

  @AfterEach
  public void stop() {

    // whatever a test did: nobody may find a person in the log
    assertFalse(log.everything().toString().contains(PERSONAL), () -> log.everything().toString());
    log.close();
    cockpit.stop(0);

  }

  private String cockpitUrl() {

    return "http://localhost:%d".formatted(cockpit.getAddress().getPort());

  }

  private BusinessCockpitTransport overRest() {

    return new RestTransport(RestTransportTest.aCockpitServerAt(cockpit.getAddress().getPort()));

  }

  private BusinessCockpitExtension reportingThrough(
      final BusinessCockpitTransport transport) {

    return reportingThrough(transport, ConfigurationFixture.aConfiguredApplication());

  }

  private BusinessCockpitExtension reportingThrough(
      final BusinessCockpitTransport transport,
      final ConfigurationFixture fixture) {

    final var transactions = mock(TransactionRunner.class);
    when(transactions.requireTransaction(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
    when(transactions.requireNew(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
    when(transactions.inCurrent(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
    final var transactionRunners = mock(TransactionRunnerResolver.class);
    when(transactionRunners.resolveFor(any())).thenReturn(transactions);
    final var extension = new BusinessCockpitExtension(
        BusinessCockpitConfiguration
            .readAndValidate(fixture.properties(), fixture.settings(), false, false, List.of()), transport, List
                .of(bridge), List.of(), handlers, Templating.none(), new BusinessCockpitOutbox(
                    ignored -> store, () -> List.of(store), ""), transactionRunners, () -> election);
    operations = new PhaseOperationRegistry();
    extension.registerOperations(operations);
    log.forget();
    return extension;

  }

  /** Dispatches what was planned, in the logging context VanillaBP opens for a dispatch. */
  private void dispatch() {

    final var call = planned.removeFirst();
    try (var ignored = LogContext
        .open(call.operation(), call.workflowModuleId(), call.bpmnProcessId(), call.workflowAggregateId())
        .with(LogContext.ADAPTER, call.adapterId())) {
      operations.dispatchFor(call.operation()).orElseThrow().dispatch(call, false);
    }

  }

  private void reportTheUserTask(
      final BusinessCockpitExtension extension) {

    extension
        .publishUserTaskEvent(
            USER_TASK, UserTaskEventKind.CREATED, "event-1", OffsetDateTime.now(), EventTransaction.NEW);

  }

  private void nothingIsLouderThanDebug() {

    assertEquals(List.of(), log.louderThanDebug());

  }

  @Test
  @DisplayName("A report is followed from the event to the cockpit, and each line names the task and the workflow")
  public void aReportWhichArrives() {

    reportTheUserTask(reportingThrough(overRest()));

    assertEquals(
        List.of("ASKING_DETAILS_PROVIDER", "DETAILS_PROVIDER_ANSWERED", "REPORT_BUILT"),
        log.stepsAbout(AGGREGATE));

    dispatch();

    assertEquals(
        List.of("SENDING_TO_COCKPIT", "ACCEPTED_BY_COCKPIT"),
        log.stepsAbout(AGGREGATE).subList(3, 5));
    log
        .trailAbout("")
        .forEach(
            line -> List
                .of(
                    AGGREGATE, "adapter=c8", "workflow.module="
                        + MODULE,
                    "bpmn.process="
                        + PROCESS,
                    "workflow.id=workflow-1", "task.id=task-1", "task.definition=approve",
                    "action=businesscockpit:PUBLISH_USER_TASK_EVENT")
                .forEach(value -> assertTrue(line.contains(value), "'%s' is missing in: %s".formatted(value, line))));
    assertTrue(log.trailAbout("REPORT_BUILT").getFirst().contains("CREATED, event 'event-1'"));
    assertTrue(log.trailAbout("SENDING_TO_COCKPIT").getFirst().contains("CREATED, event 'event-1'"));
    nothingIsLouderThanDebug();

  }

  @Test
  @DisplayName("What the cockpit answered is a line, and the outbox says what it means for the entry")
  public void aReportWhichDoesNotArrive() throws Exception {

    final var extension = reportingThrough(overRest());

    // the outbox waits as long as the cockpit asked it to
    status = 503;
    retryAfter = "7";
    reportTheUserTask(extension);
    assertEquals(Duration.ofSeconds(7), assertThrows(PhaseTwoRetryLater.class, this::dispatch).getRetryAfter());
    theSendingEndsWith("COCKPIT_NOT_READY", "status 503");

    // where the cockpit names no time, the outbox counts an attempt and waits as after any failure
    retryAfter = null;
    reportTheUserTask(extension);
    assertThrows(PhaseTwoRetryLater.class, this::dispatch);
    theSendingEndsWith("COCKPIT_NOT_READY", "status 503");

    status = 500;
    reportTheUserTask(extension);
    assertThrows(IllegalStateException.class, this::dispatch);
    theSendingEndsWith("COCKPIT_NOT_READY", "status 500");

    status = 400;
    reportTheUserTask(extension);
    assertThrows(PhaseTwoPermanentFailure.class, this::dispatch);
    theSendingEndsWith("REFUSED_BY_COCKPIT", "status 400");

    cockpit.stop(0);
    reportTheUserTask(extension);
    assertThrows(IllegalStateException.class, this::dispatch);
    theSendingEndsWith("COCKPIT_NOT_REACHED", "Exception");
    nothingIsLouderThanDebug();

  }

  private void theSendingEndsWith(
      final String answer,
      final String why) {

    final var steps = log.stepsAbout(AGGREGATE);
    assertEquals(
        List.of("SENDING_TO_COCKPIT", answer), steps.subList(steps.size() - 2, steps.size()));
    assertTrue(log.trailAbout(answer).getLast().contains(why), log.trailAbout(answer).getLast());
    log.forget();

  }

  @Test
  @DisplayName("Over Kafka the trail ends at the broker, which takes the report, is away or refuses it")
  public void overKafka() throws Exception {

    final var producer = new MockProducer<String, byte[]>(
        true, null, new StringSerializer(), new ByteArraySerializer());
    final var extension = reportingThrough(
        new KafkaTransport(
            new KafkaTransportConfiguration("broker:9092", "user-task", "workflow", "workflow-module", Map
                .of()), BusinessCockpitAssembly.objectMapper(), producer));

    reportTheUserTask(extension);
    dispatch();
    final var steps = log.stepsAbout(AGGREGATE);
    assertEquals(List.of("SENDING_TO_COCKPIT", "ACCEPTED_BY_BROKER"), steps.subList(3, 5));
    assertTrue(log.trailAbout("ACCEPTED_BY_BROKER").getFirst().contains("over Kafka in topic 'user-task'"));
    log.forget();

    producer.sendException = new TimeoutException(PERSONAL);
    reportTheUserTask(extension);
    assertThrows(IllegalStateException.class, this::dispatch);
    theSendingEndsWith("COCKPIT_NOT_REACHED", "TimeoutException");

    producer.sendException = new RecordTooLargeException(PERSONAL);
    reportTheUserTask(extension);
    assertThrows(PhaseTwoPermanentFailure.class, this::dispatch);
    theSendingEndsWith("REFUSED_BY_BROKER", "RecordTooLargeException");

    nothingIsLouderThanDebug();

  }

  @Test
  @DisplayName("A token is asked for once, and neither the token nor the secret is in the log")
  public void theToken() {

    final var extension = reportingThrough(
        new RestTransport(
            new RestTransportConfiguration(cockpitUrl(), null, null, null, null, null, true, null, null, new RestTransportConfiguration.OAuth(
                cockpitUrl()
                    + "/token", "loan-approval", "a-secret", false, null, null, null, true, null, null))));

    tokenAnswer = "{}";
    reportTheUserTask(extension);
    assertThrows(PhaseTwoRetryLater.class, this::dispatch);
    assertEquals(
        List.of("SENDING_TO_COCKPIT", "ASKING_FOR_TOKEN", "TOKEN_NOT_RECEIVED"),
        log.stepsAbout(AGGREGATE).subList(3, 6));
    log.forget();

    tokenAnswer = "{\"access_token\":\"a-token\",\"expires_in\":600}";
    reportTheUserTask(extension);
    dispatch();
    reportTheUserTask(extension);
    dispatch();
    assertEquals(1, log.trailAbout("ASKING_FOR_TOKEN").size());
    assertEquals(1, log.trailAbout("TOKEN_RECEIVED").size());
    assertEquals(2, log.trailAbout("ACCEPTED_BY_COCKPIT").size());
    assertFalse(log.everything().toString().contains("a-token"));
    assertFalse(log.everything().toString().contains("a-secret"));

  }

  @Test
  @DisplayName("A change its BPMS does not know yet is told at DEBUG, on every attempt")
  public void aChangeWhichHasToWait() {

    when(bridge.workflowsOfAggregate(anyString(), anyString(), anyString())).thenReturn(List.of());
    final var extension = reportingThrough(overRest());
    extension
        .publishWorkflowChangeResolvedWhenDispatched(
            "c8", MODULE, PROCESS, "4711", null, null, OffsetDateTime.now(), null);
    assertEquals(List.of("REPORT_LEFT_TO_THE_DISPATCH"), log.stepsAbout(AGGREGATE));
    final var entry = planned.getFirst();

    for (var attempt = 0; attempt < 3; ++attempt) {
      log.forget();
      planned.add(entry);
      assertThrows(PhaseTwoRetryLater.class, this::dispatch);
      assertEquals(List.of("CHANGE_NOT_RESOLVED_YET"), log.stepsAbout(AGGREGATE));
      nothingIsLouderThanDebug();
    }

    log.forget();
    planned.add(entry);
    when(bridge.workflowsOfAggregate(anyString(), anyString(), anyString())).thenReturn(List.of(WORKFLOW));
    dispatch();
    assertEquals(
        List
            .of(
                "CHANGE_RESOLVED", "ASKING_DETAILS_PROVIDER", "DETAILS_PROVIDER_ANSWERED", "REPORT_BUILT",
                "SENDING_TO_COCKPIT", "ACCEPTED_BY_COCKPIT"),
        log.stepsAbout(AGGREGATE));
    assertTrue(log.trailAbout("SENDING_TO_COCKPIT").getFirst().contains("workflow.id=workflow-1"));
    nothingIsLouderThanDebug();

  }

  @Test
  @DisplayName("A changed user task and a change without an open one are followed the same way")
  public void aChangedUserTask() {

    final var extension = reportingThrough(overRest());
    extension.publishUserTaskChangeResolvedWhenDispatched(USER_TASK, OffsetDateTime.now(), null);
    dispatch();
    assertEquals(
        List
            .of(
                "REPORT_LEFT_TO_THE_DISPATCH", "CHANGE_RESOLVED", "ASKING_DETAILS_PROVIDER",
                "DETAILS_PROVIDER_ANSWERED",
                "REPORT_BUILT", "SENDING_TO_COCKPIT", "ACCEPTED_BY_COCKPIT"),
        log.stepsAbout(AGGREGATE));

    log.forget();
    extension
        .publishUserTaskChangeResolvedWhenDispatched(
            new UserTaskReference("c8", MODULE, PROCESS, null, "4711", null, null, null, null), OffsetDateTime
                .now(),
            null);
    dispatch();
    assertEquals(
        List.of("REPORT_LEFT_TO_THE_DISPATCH", "CHANGE_RESOLVED", "REPORT_SKIPPED"), log.stepsAbout(AGGREGATE));
    nothingIsLouderThanDebug();

  }

  @Test
  @DisplayName("A details provider which throws is named by the class of its exception only")
  public void aDetailsProviderWhichThrows() {

    when(handlers.invoke(any())).thenThrow(new IllegalArgumentException(PERSONAL));
    final var extension = reportingThrough(overRest());

    assertThrows(IllegalArgumentException.class, () -> reportTheUserTask(extension));

    assertEquals(
        List.of("ASKING_DETAILS_PROVIDER", "DETAILS_PROVIDER_THREW", "REPORT_FAILED"), log.stepsAbout(AGGREGATE));
    assertTrue(log.trailAbout("REPORT_FAILED").getFirst().contains("java.lang.IllegalArgumentException"));

  }

  @Test
  @DisplayName("An entry of the history is followed, and its text is in no line")
  public void anEntryOfTheHistory() {

    final var extension = reportingThrough(overRest());
    extension.addHistoryEntry("c8", PROCESS, "4711", anEntry("workflow-1"), null);
    dispatch();
    assertEquals(
        List.of("SENDING_TO_COCKPIT", "ACCEPTED_BY_COCKPIT"), log.stepsAbout(AGGREGATE));

    // several workflows, and the BPMS half does not know the task any more
    log.forget();
    when(bridge.workflowsOfAggregate(anyString(), anyString(), anyString()))
        .thenReturn(
            List.of(WORKFLOW, new WorkflowReference("c8", MODULE, PROCESS, "1", "4711", "workflow-2")));
    when(bridge.userTaskOfAggregate(anyString(), anyString(), anyString(), anyString())).thenReturn(Optional.empty());
    extension.addHistoryEntry("c8", PROCESS, "4711", anEntry(null), null);
    dispatch();
    assertEquals(
        List.of("CHANGE_RESOLVED", "CHANGE_RESOLVED", "SENDING_TO_COCKPIT",
            "ACCEPTED_BY_COCKPIT"),
        log.stepsAbout(AGGREGATE));
    nothingIsLouderThanDebug();

    // a cockpit of version 1.0. Somebody has to update it, so this stays a warning
    log.forget();
    status = 404;
    extension.addHistoryEntry("c8", PROCESS, "4711", anEntry("workflow-1"), null);
    dispatch();
    assertEquals(
        List.of("SENDING_TO_COCKPIT", "REPORT_DROPPED"), log.stepsAbout(AGGREGATE));
    assertEquals(1, log.louderThanDebug().size());

  }

  private static HistoryEntryEvent anEntry(
      final String workflowId) {

    return new HistoryEntryEvent(
        "entry-1", MODULE, workflowId, "task-1", OffsetDateTime.now(), Map.of("en", PERSONAL), PERSONAL, "host");

  }

  @Test
  @DisplayName("A transport of the application which sends no entries of the history says that it dropped one")
  public void aTransportWithoutHistory() {

    final var extension = reportingThrough(new BusinessCockpitTransport() {

      @Override
      public String describe() {
        return "a transport of the test";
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

    });

    extension.addHistoryEntry("c8", PROCESS, "4711", anEntry("workflow-1"), null);
    dispatch();

    assertEquals(
        List.of("SENDING_TO_COCKPIT", "REPORT_DROPPED"), log.stepsAbout(AGGREGATE));

  }

  @Test
  @DisplayName("The registration of a workflow module is followed as well, and so is a changed group hierarchy")
  public void theRegistration() {

    final var extension = reportingThrough(overRest());
    extension.registerWorkflowModuleAgain(MODULE);
    assertEquals(List.of("CALLED_BY_APPLICATION", "REPORT_SKIPPED"), log.stepsAbout(MODULE));

    log.forget();
    extension.workflowModuleStarted(MODULE);
    extension.registerStartedWorkflowModules();
    dispatch();
    extension.registerWorkflowModuleAgain(MODULE);
    assertEquals(
        List
            .of(
                "SENDING_TO_COCKPIT", "ACCEPTED_BY_COCKPIT", "CALLED_BY_APPLICATION"),
        log.stepsAbout("action=businesscockpit:REGISTER_WORKFLOW_MODULE"));
    nothingIsLouderThanDebug();

  }

  @Test
  @DisplayName("What is not reported says why")
  public void whatIsNotReported() {

    final var nothingIsReported = reportingThrough(
        overRest(), ConfigurationFixture
            .aConfiguredApplication()
            .with(ConfigurationKeys.USER_TASKS_ENABLED, "false")
            .with(ConfigurationKeys.WORKFLOW_LIST_ENABLED, "false"));
    reportTheUserTask(nothingIsReported);
    nothingIsReported.publishUserTaskChangeResolvedWhenDispatched(USER_TASK, OffsetDateTime.now(), null);
    nothingIsReported.addHistoryEntry("c8", PROCESS, "4711", anEntry("workflow-1"), null);
    nothingIsReported
        .publishWorkflowChangeResolvedWhenDispatched(
            "c8", MODULE, PROCESS, "4711", null, null, OffsetDateTime.now(), null);
    assertEquals(
        List.of("REPORT_SKIPPED", "REPORT_SKIPPED", "REPORT_SKIPPED", "REPORT_SKIPPED"), log.stepsAbout(AGGREGATE));
    assertTrue(log.trailAbout("REPORT_SKIPPED").getFirst().contains("'vanillabp.cockpit.user-tasks-enabled' is false"));
    nothingIsLouderThanDebug();

    final var extension = reportingThrough(overRest());
    // the half says nothing about its own event. The cockpit misses something, so this is a warning
    log.forget();
    when(bridge.prefilledUserTaskDetails(any())).thenReturn(Optional.empty());
    reportTheUserTask(extension);
    assertEquals(List.of("REPORT_DROPPED"), log.stepsAbout(AGGREGATE));
    assertEquals(1, log.louderThanDebug().size());

  }

  @Test
  @DisplayName("VanillaBP is told each end of a workflow the BPMS half hears of, also where no workflow is reported")
  public void theEndOfAWorkflowIsToldToVanillaBp() {

    final var endedAt = OffsetDateTime.now().minusSeconds(5);
    final var extension = reportingThrough(overRest());

    extension.publishWorkflowEvent(WORKFLOW, WorkflowEventKind.UPDATED, "e-1", endedAt, EventTransaction.NEW);
    verify(election, never()).reportWorkflowEnd(any(), any(), any(), any(), any());

    extension.publishWorkflowEvent(WORKFLOW, WorkflowEventKind.COMPLETED, "e-2", endedAt, EventTransaction.NEW);
    verify(election).reportWorkflowEnd(MODULE, PROCESS, "4711", "workflow-1", endedAt.toInstant());
    assertEquals("WORKFLOW_END_TOLD", log.stepsAbout(AGGREGATE).getLast());

    final var withoutAList = reportingThrough(
        overRest(), ConfigurationFixture
            .aConfiguredApplication()
            .with(ConfigurationKeys.WORKFLOW_LIST_ENABLED, "false"));
    final var cancelled = new WorkflowReference("c8", MODULE, PROCESS, "1", "4712", "workflow-2");
    assertFalse(
        withoutAList
            .publishWorkflowEvent(cancelled, WorkflowEventKind.CANCELLED, "e-3", null, EventTransaction.NEW));
    verify(election)
        .reportWorkflowEnd(
            eq(MODULE), eq(PROCESS),
            eq("4712"), eq("workflow-2"), any());
    assertEquals(
        List.of("REPORT_SKIPPED", "WORKFLOW_END_TOLD"), log.stepsAbout("workflow.aggregate.id=4712"));
    nothingIsLouderThanDebug();

  }

  @Test
  @DisplayName("VanillaBP is not told an end which the engine may still roll back, and the cockpit still is")
  public void anEndWhichMayBeRolledBack() {

    when(bridge.aReportedEndMayBeRolledBack()).thenReturn(true);
    final var extension = reportingThrough(overRest());

    assertTrue(
        extension
            .publishWorkflowEvent(
                WORKFLOW, WorkflowEventKind.COMPLETED, "e-1", OffsetDateTime.now(), EventTransaction.NEW));

    verify(election, never()).reportWorkflowEnd(any(), any(), any(), any(), any());
    assertEquals("WORKFLOW_END_NOT_TOLD", log.stepsAbout(AGGREGATE).getLast());
    nothingIsLouderThanDebug();

  }

  @Test
  @DisplayName("An end the BPMS half knows nothing more about is reported without details, and at DEBUG")
  public void anEndWithoutDetails() {

    when(bridge.prefilledUserTaskDetails(any())).thenReturn(Optional.empty());
    final var extension = reportingThrough(overRest());

    extension
        .publishUserTaskEvent(
            USER_TASK, UserTaskEventKind.COMPLETED, "e-1", OffsetDateTime.now(), EventTransaction.NEW);

    assertEquals(List.of("REPORT_BUILT"), log.stepsAbout(AGGREGATE));
    assertTrue(log.trailAbout("REPORT_BUILT").getFirst().contains("without details"));
    nothingIsLouderThanDebug();

  }

}
