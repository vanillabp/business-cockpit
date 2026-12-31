package io.vanillabp.cockpit.extension;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.vanillabp.cockpit.extension.config.BusinessCockpitConfiguration;
import io.vanillabp.cockpit.extension.config.ConfigurationKeys;
import io.vanillabp.cockpit.extension.config.InitiatorSource;
import io.vanillabp.cockpit.extension.config.TheClassOfABean;
import io.vanillabp.cockpit.extension.event.HistoryEntryEvent;
import io.vanillabp.cockpit.extension.event.RegisterWorkflowModuleEvent;
import io.vanillabp.cockpit.extension.event.ReportPayload;
import io.vanillabp.cockpit.extension.event.UserTaskEvent;
import io.vanillabp.cockpit.extension.event.WorkflowEvent;
import io.vanillabp.cockpit.extension.handler.BusinessCockpitHandlers;
import io.vanillabp.cockpit.extension.outbox.BusinessCockpitOperations;
import io.vanillabp.cockpit.extension.outbox.BusinessCockpitOutbox;
import io.vanillabp.cockpit.extension.spi.BusinessCockpitBpmsBridge;
import io.vanillabp.cockpit.extension.spi.BusinessCockpitEventPublisher;
import io.vanillabp.cockpit.extension.spi.EventTransaction;
import io.vanillabp.cockpit.extension.spi.UserTaskDetailsPrefill;
import io.vanillabp.cockpit.extension.spi.UserTaskEventKind;
import io.vanillabp.cockpit.extension.spi.UserTaskReference;
import io.vanillabp.cockpit.extension.spi.WorkflowDetailsPrefill;
import io.vanillabp.cockpit.extension.spi.WorkflowEventKind;
import io.vanillabp.cockpit.extension.spi.WorkflowReference;
import io.vanillabp.cockpit.extension.spi.observability.CockpitStep;
import io.vanillabp.cockpit.extension.spi.observability.ReportLogContext;
import io.vanillabp.cockpit.extension.templating.EventTitles;
import io.vanillabp.cockpit.extension.templating.Templating;
import io.vanillabp.cockpit.extension.transport.BusinessCockpitTransport;
import io.vanillabp.integration.extension.spi.election.WorkflowElection;
import io.vanillabp.integration.extension.spi.election.WorkflowLocation;
import io.vanillabp.integration.extension.spi.handler.ExtensionHandlers;
import io.vanillabp.integration.extension.spi.handler.HandlerCall;
import io.vanillabp.integration.extension.spi.resolver.TransactionRunnerResolver;
import io.vanillabp.integration.spi.PhaseOperationRegistry;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.PhaseTwoOutbox;
import io.vanillabp.integration.spi.PhaseTwoPermanentFailure;
import io.vanillabp.integration.spi.PhaseTwoRetryLater;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.spi.observability.DebugTrail;
import io.vanillabp.integration.spi.observability.LogContext;
import io.vanillabp.spi.cockpit.Initiator;
import io.vanillabp.spi.cockpit.usertask.UserTaskDetails;
import io.vanillabp.spi.cockpit.usertask.UserTaskDetailsProvider;
import io.vanillabp.spi.cockpit.workflow.WorkflowDetails;
import io.vanillabp.spi.cockpit.workflow.WorkflowDetailsProvider;
import io.vanillabp.spi.cockpit.workflowmodules.WorkflowModuleDetailsProvider;

/**
 * The Business Cockpit extension. No line of it knows a BPMS or a platform.
 * <p>
 * Everything an event goes through happens here. A BPMS half reports what its engine observed.
 * The report is put together right there, inside the transaction the BPMS is in: the half is
 * asked what the engine says about the task or the workflow, the application's details provider
 * is invoked to enrich it, and the titles are rendered. The finished report travels with the
 * outbox entry, and once the transaction has committed the dispatch sends what the entry
 * carries.
 * <p>
 * So a report says what was true when the event happened, and the dispatch asks nobody
 * anything. See decision 26 in the repository's DECISIONS.md.
 * <p>
 * There are two exceptions. A changed workflow aggregate which the BPMS half cannot name in the
 * application's transaction gets an entry without a report, and that entry is resolved when it
 * is dispatched ({@link #publishWorkflowChangeResolvedWhenDispatched}). A changed user task
 * whose report the BPMS half cannot build there is handled the same way
 * ({@link #publishUserTaskChangeResolvedWhenDispatched}).
 */
public class BusinessCockpitExtension implements BusinessCockpitEventPublisher {

  private static final Logger logger = LoggerFactory.getLogger(BusinessCockpitExtension.class);

  /**
   * How long a change which is resolved when its entry is dispatched is tried again, while its
   * BPMS has not written the workflow yet. See {@link #tryTheChangeAgainLater}.
   */
  static final Duration CHANGE_RESOLUTION_WINDOW = Duration.ofMinutes(10);

  /** The shortest distance between two attempts to resolve a change. */
  static final Duration FIRST_DISTANCE_OF_A_CHANGE = Duration.ofSeconds(2);

  private final BusinessCockpitConfiguration configuration;

  private final BusinessCockpitTransport transport;

  private final Map<String, BusinessCockpitBpmsBridge> bridges;

  private final Map<String, WorkflowModuleDetailsProvider> workflowModuleDetailsProviders;

  private final ExtensionHandlers handlers;

  private final Templating templating;

  private final BusinessCockpitOutbox outbox;

  private final TransactionRunnerResolver transactionRunners;

  /**
   * VanillaBP's election. Only the dispatch of an entry which names no adapter asks it. It is
   * looked up when it is needed, because the platform builds it from beans which are made after
   * this one.
   */
  private final Supplier<WorkflowElection> election;

  /** Asks the election where it may wait for a BPMS, outside of every dispatch. */
  private final ElectionInTheBackground electionInTheBackground;

  private final String source;

  /** One for reports and entries of the history, so they are in the order of the calls. */
  private final MomentsOfThisApplication moments = new MomentsOfThisApplication();

  private final Set<String> startedWorkflowModules = ConcurrentHashMap.newKeySet();

  /**
   * Whether the workflow modules were registered at startup. A change of a group hierarchy which
   * comes earlier is carried by that registration.
   */
  private final AtomicBoolean workflowModulesRegistered = new AtomicBoolean(false);

  /**
   * The BPMN processes each workflow module deployed, in the order VanillaBP wired them. They
   * tell the registration of a module which store to go to: one belonging to an aggregate of
   * that module, and not one of another module.
   */
  private final Map<String, Set<String>> bpmnProcessesPerWorkflowModule = new ConcurrentHashMap<>();

  private final java.util.concurrent.atomic.AtomicBoolean handlerContractsRegistered = new java.util.concurrent.atomic.AtomicBoolean();

  /**
   * The BPMN processes a class with a <code>&#64;WorkflowDetailsProvider</code> names as
   * secondary ones. They never get a workflow report of their own, so the version of their
   * model is not held against the provider. See decision 64 in the repository's DECISIONS.md.
   */
  private final Set<String> secondaryBpmnProcesses = ConcurrentHashMap.newKeySet();

  /**
   * Creates the extension. The platform module of Spring Boot or Quarkus calls it once and hands in
   * what it found.
   *
   * @param configuration What the application configured, already validated
   * @param transport Where the events go
   * @param bridges The BPMS halves, one per configured adapter id
   * @param workflowModuleDetailsProviders What the application says about its modules
   * @param handlers VanillaBP's invocation of the application's details providers
   * @param templating The renderer of the titles, {@link Templating#none()} without templates
   * @param outbox Which store an entry is written to
   * @param transactionRunners Which transaction an entry of a workflow aggregate is written in
   * @param election VanillaBP's election, which names the adapter of an entry written without one
   */
  public BusinessCockpitExtension(
      final BusinessCockpitConfiguration configuration,
      final BusinessCockpitTransport transport,
      final Collection<BusinessCockpitBpmsBridge> bridges,
      final Collection<WorkflowModuleDetailsProvider> workflowModuleDetailsProviders,
      final ExtensionHandlers handlers,
      final Templating templating,
      final BusinessCockpitOutbox outbox,
      final TransactionRunnerResolver transactionRunners,
      final Supplier<WorkflowElection> election) {

    this(configuration, transport, bridges, workflowModuleDetailsProviders, handlers, templating, outbox, transactionRunners, election, UnaryOperator
        .identity());

  }

  /**
   * Creates the extension on a platform which needs something around work on a thread of its own,
   * the request context on Quarkus for example.
   *
   * @param configuration What the application configured, already validated
   * @param transport Where the events go
   * @param bridges The BPMS halves, one per configured adapter id
   * @param workflowModuleDetailsProviders What the application says about its modules
   * @param handlers VanillaBP's invocation of the application's details providers
   * @param templating The renderer of the titles, {@link Templating#none()} without templates
   * @param outbox Which store an entry is written to
   * @param transactionRunners Which transaction an entry of a workflow aggregate is written in
   * @param election VanillaBP's election, which names the adapter of an entry written without one
   * @param asThePlatformRunsIt Puts around a piece of work what the platform needs on a thread
   *        which belongs to nobody. It must open no transaction, because the work may wait
   */
  public BusinessCockpitExtension(
      final BusinessCockpitConfiguration configuration,
      final BusinessCockpitTransport transport,
      final Collection<BusinessCockpitBpmsBridge> bridges,
      final Collection<WorkflowModuleDetailsProvider> workflowModuleDetailsProviders,
      final ExtensionHandlers handlers,
      final Templating templating,
      final BusinessCockpitOutbox outbox,
      final TransactionRunnerResolver transactionRunners,
      final Supplier<WorkflowElection> election,
      final UnaryOperator<Runnable> asThePlatformRunsIt) {

    this.electionInTheBackground = new ElectionInTheBackground(election, asThePlatformRunsIt);
    this.configuration = configuration;
    this.transport = transport;
    this.handlers = handlers;
    this.templating = templating;
    this.outbox = outbox;
    this.transactionRunners = transactionRunners;
    this.election = election;
    this.source = sourceOfThisInstance();
    this.bridges = bridgesByAdapterId(bridges);
    this.workflowModuleDetailsProviders = detailsProvidersByWorkflowModule(
        workflowModuleDetailsProviders);

  }

  /**
   * Registers the extension's operations, which is what makes the outbox accept and dispatch
   * them. Called once while the application starts.
   *
   * @param registry VanillaBP's registry of phase-two operations
   */
  public void registerOperations(
      final PhaseOperationRegistry registry) {

    registry
        .register(
            BusinessCockpitOperations.publishUserTaskEvent(),
            (
                call,
                previouslyAttempted) -> inTheTrail(call, () -> dispatchUserTaskEvent(call)));
    registry
        .register(
            BusinessCockpitOperations.publishWorkflowEvent(),
            (
                call,
                previouslyAttempted) -> inTheTrail(call, () -> dispatchWorkflowEvent(call)));
    registry
        .register(
            BusinessCockpitOperations.addHistoryEntry(),
            (
                call,
                previouslyAttempted) -> inTheTrail(call, () -> dispatchHistoryEntry(call)));
    registry
        .register(
            BusinessCockpitOperations.registerWorkflowModule(),
            (
                call,
                previouslyAttempted) -> inTheTrail(call, () -> dispatchWorkflowModuleRegistration(call)));

  }

  /**
   * Dispatches one entry. VanillaBP opened the logging context of the entry already. It does not know
   * the names of the extension's arguments, so the task and the workflow are added here. What a failure
   * means for the entry is said by the store of the outbox.
   */
  private static void inTheTrail(
      final PhaseTwoCall call,
      final Runnable dispatch) {

    final var args = call.args();
    LogContext.add(LogContext.WORKFLOW_ID, args.get(BusinessCockpitOperations.ARG_WORKFLOW_ID));
    LogContext.add(LogContext.TASK_ID, args.get(BusinessCockpitOperations.ARG_USER_TASK_ID));
    LogContext.add(LogContext.TASK_DEFINITION, args.get(BusinessCockpitOperations.ARG_TASK_DEFINITION));
    dispatch.run();

  }

  /**
   * Hands one report to the transport. The transport writes into the trail what came back.
   *
   * @param what What is sent, in the words of the trail
   * @param eventId The id of the report, which the cockpit gets as well
   * @param send Sends it
   */
  private void send(
      final Object what,
      final String eventId,
      final Runnable send) {

    if (DebugTrail.isOn()) {
      DebugTrail
          .step(
              CockpitStep.SENDING_TO_COCKPIT, "{}, event '{}', through {}", what, eventId, transport.describe());
    }
    send.run();

  }

  private void send(
      final UserTaskEvent event) {

    LogContext.add(LogContext.WORKFLOW_ID, event.getWorkflowId());
    LogContext.add(LogContext.TASK_ID, event.getUserTaskId());
    LogContext.add(LogContext.TASK_DEFINITION, event.getTaskDefinition());
    send(event.getEventKind(), event.getEventId(), () -> transport.publishUserTaskEvent(event));

  }

  private void send(
      final WorkflowEvent event) {

    LogContext.add(LogContext.WORKFLOW_ID, event.getWorkflowId());
    send(event.getEventKind(), event.getEventId(), () -> transport.publishWorkflowEvent(event));

  }

  private void send(
      final HistoryEntryEvent event) {

    LogContext.add(LogContext.WORKFLOW_ID, event.workflowId());
    send("an entry of the history", event.eventId(), () -> transport.addHistoryEntry(event));

  }

  /**
   * Tells VanillaBP how to find and invoke the application's details providers. Called once
   * while the application starts. It does not matter whether this happens before or after the
   * <code>&#64;WorkflowService</code> classes are scanned.
   */
  public void registerHandlerContracts() {

    // the platform and the wiring of the first model both ask for it, whichever comes first
    if (!handlerContractsRegistered.compareAndSet(false, true)) {
      return;
    }
    handlers.register(BusinessCockpitHandlers.userTaskContract());
    handlers.register(BusinessCockpitHandlers.workflowContract(secondaryBpmnProcesses::add));

  }

  /**
   * Resolves where an entry of this application is written and in which transaction. The boot
   * ends if one of the two cannot be answered for a workflow aggregate of this application.
   * <p>
   * This runs once the application is up, not while the extension's bean is created. Asking for
   * the store of an aggregate reaches into the application's persistence, and VanillaBP's own
   * startup validation waits for the same reason.
   * <p>
   * Which BPMN processes a workflow module holds, and which aggregate each of them works on,
   * comes from VanillaBP. The application's beans are not scanned a second time. VanillaBP read
   * the <code>&#64;WorkflowService</code> annotations while it built the process services,
   * through whatever proxies the platform put around them.
   *
   * @throws IllegalStateException If a store is missing, if it cannot be attributed to an
   *           aggregate, or if no transaction can be opened for one. See decisions 8 and 16 in
   *           the repository's DECISIONS.md
   */
  public void validateWhereEntriesAreWritten() {

    final var workflowAggregates = workflowAggregatesByBpmnProcess();
    outbox.validateAtStartup(workflowAggregates);
    workflowAggregates
        .values()
        .stream()
        .distinct()
        .forEach(this::requireTransactionFor);

  }

  /**
   * Asks VanillaBP which workflow aggregate serves each BPMN process of the reporting workflow
   * modules.
   * <p>
   * A workflow service declares two things: the aggregate it is written for, and the processes
   * it serves. The processes are its primary one and any it names as secondary, which is a
   * process called by a call activity or a process which was renamed. VanillaBP registered
   * every one of those pairs while it built the process services. So the BPMN process an event
   * names leads to the class whose transaction the entry has to use. Nobody reads the
   * annotations a second time.
   * <p>
   * The key is the pair, not the BPMN process alone. Two workflow modules of one application
   * may serve a process of the same name, and their aggregates may live in different
   * persistences.
   *
   * @return The aggregate of every BPMN process of every reporting workflow module
   */
  private Map<BusinessCockpitOutbox.WorkflowProcess, Class<?>> workflowAggregatesByBpmnProcess() {

    final var aggregates = new LinkedHashMap<BusinessCockpitOutbox.WorkflowProcess, Class<?>>();
    configuration
        .getWorkflowModuleIds()
        .forEach(
            workflowModuleId -> handlers
                .bpmnProcessesOf(workflowModuleId)
                .forEach(
                    bpmnProcessId -> handlers
                        .workflowAggregateOf(workflowModuleId, bpmnProcessId)
                        .ifPresent(
                            workflowAggregateClass -> aggregates
                                .put(
                                    new BusinessCockpitOutbox.WorkflowProcess(
                                        workflowModuleId, bpmnProcessId),
                                    workflowAggregateClass))));
    return aggregates;

  }

  /**
   * The transaction an entry about this workflow aggregate is written in.
   * <p>
   * It is the transaction the aggregate's own writes go through, and that may well be a runner
   * the application contributed. A transaction of the extension's own would commit the report
   * separately from the change it reports. It would also lose what the platform's runner knows
   * about the transaction it opened: whether it is marked rollback-only, its pre-commit
   * callbacks, and whether it sees an optimistic-locking failure.
   *
   * @param workflowAggregateClass The aggregate, or <code>null</code> for an entry belonging to
   *          none
   * @return The runner
   * @throws IllegalStateException If this application can open no transaction at all
   */
  private TransactionRunner requireTransactionFor(
      final Class<?> workflowAggregateClass) {

    // some entries belong to no workflow aggregate: the registration of a workflow module, and
    // an event about a BPMN process which no workflow service of this application declares.
    // They are written through the runner which serves every aggregate nobody claimed, and
    // asking for the root of the type hierarchy is how that runner is found
    final var runner = transactionRunners
        .resolveFor(
            workflowAggregateClass == null
                ? Object.class
                : workflowAggregateClass);
    if (runner != null) {
      return runner;
    }
    throw new IllegalStateException(
        """
            The Business Cockpit adapter cannot open a transaction for %s: it reports every \
            event after the transaction which caused it was committed, and an event a remote \
            engine reported arrives on a worker thread which brings no transaction of its own. \
            To get one either
            %s"""
            .formatted(
                workflowAggregateClass == null
                    ? "the registration of a workflow module"
                    : "workflow aggregate '%s'".formatted(workflowAggregateClass.getName()),
                transactionRunners.remediesDescription()));

  }

  /**
   * Releases what the transport holds and ends the threads of the election. Called when the
   * application shuts down.
   */
  public void stop() {

    electionInTheBackground.stop();
    transport.close();

  }

  @Override
  public boolean reportsUserTasks() {

    return configuration.isUserTasksEnabled();

  }

  @Override
  public boolean reportsWorkflows() {

    return configuration.isWorkflowListEnabled();

  }

  @Override
  public List<String> variablesTheDetailsProvidersRead(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String taskDefinition,
      final String bpmnTaskId) {

    if (!reportsUserTasks()) {
      // no user task is reported, so no provider of one is ever called
      return List.of();
    }
    return List
        .copyOf(
            handlers
                .taskParameterNames(
                    UserTaskDetailsProvider.class, workflowModuleId, bpmnProcessId,
                    BusinessCockpitHandlers.lookupKeysOf(taskDefinition, bpmnTaskId)));

  }

  @Override
  public boolean publishUserTaskEvent(
      final UserTaskReference userTask,
      final UserTaskEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final EventTransaction transaction) {

    return publishUserTaskEvent(userTask, kind, bpmsEventId, timestamp, transaction, null);

  }

  /**
   * Reports a user task, knowing which workflow aggregate class it belongs to.
   * <p>
   * A report through <code>BusinessCockpitService</code> knows that class, a BPMS half does
   * not. The class decides which of the application's outbox stores holds the entry, and that
   * store has to be the one the aggregate's own transaction reaches.
   *
   * @param userTask The task
   * @param kind What happened to it
   * @param bpmsEventId The BPMS' own id of the event, or <code>null</code> for one of ours
   * @param timestamp When it happened
   * @param transaction Whether the entry rides the caller's transaction or gets one of its own
   * @param workflowAggregateClass The aggregate's class, or <code>null</code> where the caller
   *          does not know it
   * @return Whether an entry was written, <code>false</code> where one of the same key is still
   *         waiting to be dispatched or where the application reports no user tasks at all
   */
  public boolean publishUserTaskEvent(
      final UserTaskReference userTask,
      final UserTaskEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final EventTransaction transaction,
      final Class<?> workflowAggregateClass) {

    return publishUserTaskEvent(userTask, kind, bpmsEventId, timestamp, null, transaction, workflowAggregateClass);

  }

  @Override
  public boolean publishUserTaskSuspension(
      final UserTaskReference userTask,
      final UserTaskEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final String suspendedBy,
      final EventTransaction transaction) {

    if (!changesTheSuspension(kind)) {
      throw new IllegalArgumentException(
          ("A suspension of a user task is reported with %s or %s, not with %s. Report every other "
              + "kind with publishUserTaskEvent, which asks the details provider.")
              .formatted(UserTaskEventKind.SUSPENDED, UserTaskEventKind.ACTIVATED, kind));
    }
    return publishUserTaskEvent(userTask, kind, bpmsEventId, timestamp, suspendedBy, transaction, null);

  }

  private boolean publishUserTaskEvent(
      final UserTaskReference userTask,
      final UserTaskEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final String suspendedBy,
      final EventTransaction transaction,
      final Class<?> workflowAggregateClass) {

    try (var ignored = ReportLogContext.of(userTask)) {
      return planUserTaskEvent(userTask, kind, bpmsEventId, timestamp, suspendedBy, transaction,
          workflowAggregateClass);
    }

  }

  private boolean planUserTaskEvent(
      final UserTaskReference userTask,
      final UserTaskEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final String suspendedBy,
      final EventTransaction transaction,
      final Class<?> workflowAggregateClass) {

    if (!configuration.isUserTasksEnabled()) {
      return skippedBecauseUserTasksAreOff();
    }

    final var eventId = eventIdOf(bpmsEventId);
    final var eventTimestamp = moments.of(timestamp);
    final var args = new LinkedHashMap<String, String>();
    put(args, BusinessCockpitOperations.ARG_EVENT_KIND, kind.name());
    put(args, BusinessCockpitOperations.ARG_USER_TASK_ID, userTask.userTaskId());
    put(args, BusinessCockpitOperations.ARG_WORKFLOW_ID, userTask.workflowId());
    put(args, BusinessCockpitOperations.ARG_TASK_DEFINITION, userTask.taskDefinition());
    put(args, BusinessCockpitOperations.ARG_BPMN_TASK_ID, userTask.bpmnTaskId());
    put(args, BusinessCockpitOperations.ARG_PROCESS_VERSION, userTask.processVersion());
    put(args, BusinessCockpitOperations.ARG_EVENT_ID, eventId);
    put(args, BusinessCockpitOperations.ARG_TIMESTAMP, eventTimestamp.toString());

    return schedule(
        new ReportBeingPlanned(
            BusinessCockpitOperations.PUBLISH_USER_TASK_EVENT, userTask.workflowModuleId(), userTask
                .bpmnProcessId(), userTask.adapterId(), workflowAggregateClass, () -> userTaskCall(userTask, kind, args,
                    eventId, eventTimestamp, suspendedBy)),
        transaction);

  }

  @Override
  public boolean publishWorkflowEvent(
      final WorkflowReference workflow,
      final WorkflowEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final EventTransaction transaction) {

    return publishWorkflowEvent(workflow, kind, bpmsEventId, timestamp, transaction, null);

  }

  /**
   * Reports a workflow, knowing which workflow aggregate class it belongs to. It is the
   * counterpart of {@link #publishUserTaskEvent(UserTaskReference, UserTaskEventKind, String,
   * OffsetDateTime, EventTransaction, Class)} for a workflow.
   *
   * @param workflow The workflow
   * @param kind What happened to it
   * @param bpmsEventId The BPMS' own id of the event, or <code>null</code> for one of ours
   * @param timestamp When it happened
   * @param transaction Whether the entry rides the caller's transaction or gets one of its own
   * @param workflowAggregateClass The aggregate's class, or <code>null</code> where the caller
   *          does not know it
   * @return Whether an entry was written, <code>false</code> where the application reports no
   *         workflows at all
   */
  public boolean publishWorkflowEvent(
      final WorkflowReference workflow,
      final WorkflowEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final EventTransaction transaction,
      final Class<?> workflowAggregateClass) {

    return publishWorkflowEvent(workflow, kind, bpmsEventId, timestamp, null, transaction, workflowAggregateClass);

  }

  @Override
  public boolean publishWorkflowSuspension(
      final WorkflowReference workflow,
      final WorkflowEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final String suspendedBy,
      final EventTransaction transaction) {

    if (!changesTheSuspension(kind)) {
      throw new IllegalArgumentException(
          ("A suspension of a workflow is reported with %s or %s, not with %s. Report every other "
              + "kind with publishWorkflowEvent, which asks the details provider.")
              .formatted(WorkflowEventKind.SUSPENDED, WorkflowEventKind.ACTIVATED, kind));
    }
    return publishWorkflowEvent(workflow, kind, bpmsEventId, timestamp, suspendedBy, transaction, null);

  }

  private boolean publishWorkflowEvent(
      final WorkflowReference workflow,
      final WorkflowEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final String suspendedBy,
      final EventTransaction transaction,
      final Class<?> workflowAggregateClass) {

    try (var ignored = ReportLogContext.of(workflow)) {
      final var written = planWorkflowEvent(
          workflow, kind, bpmsEventId, timestamp, suspendedBy, transaction, workflowAggregateClass);
      if (ends(kind)) {
        tellVanillaBpTheEnd(workflow, timestamp);
      }
      return written;
    }

  }

  /**
   * Tells VanillaBP that a workflow ended, because a BPMS half heard of it. VanillaBP keeps the row
   * about the start of a workflow for a while after its end. Without this it would have to ask the
   * BPMS one day whether the workflow still runs.
   * <p>
   * This also happens where the application reports no workflows to the cockpit: the half heard of the
   * end all the same. The end is written in the transaction which runs. On an embedded engine that is
   * the one which ends the workflow. Where none runs, VanillaBP opens one, after the entry of the
   * report was committed. An adapter which reports the same end changes nothing with it.
   * <p>
   * An end which the engine may still roll back is not told
   * ({@link BusinessCockpitBpmsBridge#aReportedEndMayBeRolledBack}). Otherwise the row of a workflow
   * which runs on would be deleted without a question.
   */
  private void tellVanillaBpTheEnd(
      final WorkflowReference workflow,
      final OffsetDateTime timestamp) {

    final var bridge = bridges.get(workflow.adapterId());
    if ((bridge != null) && bridge.aReportedEndMayBeRolledBack()) {
      DebugTrail
          .step(
              CockpitStep.WORKFLOW_END_NOT_TOLD,
              "the engine commits on its own and may still roll the end back, so VanillaBP asks it later");
      return;
    }
    election
        .get()
        .reportWorkflowEnd(
            workflow.workflowModuleId(), workflow.bpmnProcessId(), workflow.workflowAggregateId(), workflow
                .workflowId(),
            (timestamp == null ? OffsetDateTime.now() : timestamp).toInstant());
    DebugTrail.step(CockpitStep.WORKFLOW_END_TOLD, "VanillaBP does not have to ask the BPMS for the end");

  }

  private boolean planWorkflowEvent(
      final WorkflowReference workflow,
      final WorkflowEventKind kind,
      final String bpmsEventId,
      final OffsetDateTime timestamp,
      final String suspendedBy,
      final EventTransaction transaction,
      final Class<?> workflowAggregateClass) {

    if (!configuration.isWorkflowListEnabled()) {
      return skippedBecauseWorkflowsAreOff();
    }

    final var eventId = eventIdOf(bpmsEventId);
    final var eventTimestamp = moments.of(timestamp);
    final var args = new LinkedHashMap<String, String>();
    put(args, BusinessCockpitOperations.ARG_EVENT_KIND, kind.name());
    put(args, BusinessCockpitOperations.ARG_WORKFLOW_ID, workflow.workflowId());
    put(args, BusinessCockpitOperations.ARG_PROCESS_VERSION, workflow.processVersion());
    put(args, BusinessCockpitOperations.ARG_EVENT_ID, eventId);
    put(args, BusinessCockpitOperations.ARG_TIMESTAMP, eventTimestamp.toString());

    return schedule(
        new ReportBeingPlanned(
            BusinessCockpitOperations.PUBLISH_WORKFLOW_EVENT, workflow.workflowModuleId(), workflow
                .bpmnProcessId(), workflow.adapterId(), workflowAggregateClass, () -> workflowCall(workflow, kind, args,
                    eventId, eventTimestamp, suspendedBy)),
        transaction);

  }

  /**
   * Plans the report of a changed workflow aggregate which the BPMS half could not name in the
   * application's transaction.
   * <p>
   * The entry is written in the caller's transaction, like every report of
   * <code>BusinessCockpitService</code>, and it carries what is known without the BPMS: the
   * aggregate, its module and process, the adapter, the time of the change, and the workflow and
   * its version where VanillaBP wrote them down at the start. It carries no report. The report is
   * built when the entry is dispatched, and while the BPMS has not written the workflow yet the
   * entry is dispatched again a little later. See decision 26 in the repository's DECISIONS.md
   * for why this is the exception and not the rule.
   *
   * @param adapterId The adapter holding the workflows of the aggregate, or <code>null</code> where
   *          nothing VanillaBP wrote down names it. The dispatch finds it then, because the
   *          election may ask a BPMS and wait for it, and a report never waits in the
   *          application's transaction
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The primary BPMN process of the aggregate
   * @param workflowAggregateId The aggregate's id, serialized
   * @param workflowId The workflow VanillaBP wrote down at the start, or <code>null</code>
   * @param processVersion The version VanillaBP wrote down at the start, or <code>null</code>
   * @param timestamp When the change happened
   * @param workflowAggregateClass The aggregate's class
   * @return Whether an entry was written, <code>false</code> where the application reports no
   *         workflows at all
   */
  public boolean publishWorkflowChangeResolvedWhenDispatched(
      final String adapterId,
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId,
      final String workflowId,
      final String processVersion,
      final OffsetDateTime timestamp,
      final Class<?> workflowAggregateClass) {

    final var workflow = new WorkflowReference(
        adapterId, workflowModuleId, bpmnProcessId, processVersion, workflowAggregateId, workflowId);
    try (var ignored = ReportLogContext.of(workflow)) {
      return planWorkflowChange(workflow, timestamp, workflowAggregateClass);
    }

  }

  private boolean planWorkflowChange(
      final WorkflowReference workflow,
      final OffsetDateTime timestamp,
      final Class<?> workflowAggregateClass) {

    if (!configuration.isWorkflowListEnabled()) {
      return skippedBecauseWorkflowsAreOff();
    }

    final var args = new LinkedHashMap<String, String>();
    put(args, BusinessCockpitOperations.ARG_EVENT_KIND, WorkflowEventKind.UPDATED.name());
    put(args, BusinessCockpitOperations.ARG_WORKFLOW_ID, workflow.workflowId());
    put(args, BusinessCockpitOperations.ARG_PROCESS_VERSION, workflow.processVersion());
    put(args, BusinessCockpitOperations.ARG_EVENT_ID, eventIdOf(null));
    put(args, BusinessCockpitOperations.ARG_TIMESTAMP, moments.of(timestamp).toString());
    put(args, BusinessCockpitOperations.ARG_RESOLVED_WHEN_DISPATCHED, Boolean.TRUE.toString());
    DebugTrail
        .step(
            CockpitStep.REPORT_LEFT_TO_THE_DISPATCH, "{}, event '{}'",
            args.get(BusinessCockpitOperations.ARG_EVENT_KIND),
            args.get(BusinessCockpitOperations.ARG_EVENT_ID));

    return schedule(
        new ReportBeingPlanned(
            BusinessCockpitOperations.PUBLISH_WORKFLOW_EVENT, workflow.workflowModuleId(), workflow
                .bpmnProcessId(), workflow.adapterId(), workflowAggregateClass, () -> PhaseTwoCall
                    .of(
                        BusinessCockpitOperations.publishWorkflowEvent(),
                        workflow.workflowModuleId(),
                        workflow.bpmnProcessId(),
                        workflow.workflowAggregateId(),
                        workflow.adapterId(),
                        args)
                    .replacingWhatIsStillWaiting()),
        EventTransaction.CURRENT);

  }

  /**
   * Plans the report of a changed user task which the BPMS half cannot build in the application's
   * transaction.
   * <p>
   * It is the counterpart of {@link #publishWorkflowChangeResolvedWhenDispatched} for a user
   * task. The entry is written in the caller's transaction and carries no report, only what is
   * known without the BPMS. The report is built when the entry is dispatched, and while the BPMS
   * has not written the task yet the entry is dispatched again a little later.
   *
   * @param userTask The task as far as VanillaBP wrote it down when it delivered it. If VanillaBP
   *          wrote nothing down, the reference has the id the application named and no workflow,
   *          so the dispatch looks the task up first. If nothing names the adapter, the reference
   *          has no adapter either, and the dispatch elects it. If the application named no task
   *          either, the id is empty too, and the dispatch looks up every open task of the
   *          aggregate
   * @param timestamp When the change happened
   * @param workflowAggregateClass The aggregate's class
   * @return Whether an entry was written, <code>false</code> where the application reports no
   *         user tasks at all
   */
  public boolean publishUserTaskChangeResolvedWhenDispatched(
      final UserTaskReference userTask,
      final OffsetDateTime timestamp,
      final Class<?> workflowAggregateClass) {

    try (var ignored = ReportLogContext.of(userTask)) {
      return planUserTaskChange(userTask, timestamp, workflowAggregateClass);
    }

  }

  private boolean planUserTaskChange(
      final UserTaskReference userTask,
      final OffsetDateTime timestamp,
      final Class<?> workflowAggregateClass) {

    if (!configuration.isUserTasksEnabled()) {
      return skippedBecauseUserTasksAreOff();
    }

    final var args = new LinkedHashMap<String, String>();
    put(args, BusinessCockpitOperations.ARG_EVENT_KIND, UserTaskEventKind.UPDATED.name());
    put(args, BusinessCockpitOperations.ARG_USER_TASK_ID, userTask.userTaskId());
    put(args, BusinessCockpitOperations.ARG_WORKFLOW_ID, userTask.workflowId());
    put(args, BusinessCockpitOperations.ARG_TASK_DEFINITION, userTask.taskDefinition());
    put(args, BusinessCockpitOperations.ARG_BPMN_TASK_ID, userTask.bpmnTaskId());
    put(args, BusinessCockpitOperations.ARG_PROCESS_VERSION, userTask.processVersion());
    put(args, BusinessCockpitOperations.ARG_EVENT_ID, eventIdOf(null));
    put(args, BusinessCockpitOperations.ARG_TIMESTAMP, moments.of(timestamp).toString());
    put(args, BusinessCockpitOperations.ARG_RESOLVED_WHEN_DISPATCHED, Boolean.TRUE.toString());
    DebugTrail
        .step(
            CockpitStep.REPORT_LEFT_TO_THE_DISPATCH, "{}, event '{}'",
            args.get(BusinessCockpitOperations.ARG_EVENT_KIND),
            args.get(BusinessCockpitOperations.ARG_EVENT_ID));

    return schedule(
        new ReportBeingPlanned(
            BusinessCockpitOperations.PUBLISH_USER_TASK_EVENT, userTask.workflowModuleId(), userTask
                .bpmnProcessId(), userTask.adapterId(), workflowAggregateClass, () -> PhaseTwoCall
                    .of(
                        BusinessCockpitOperations.publishUserTaskEvent(),
                        userTask.workflowModuleId(),
                        userTask.bpmnProcessId(),
                        userTask.workflowAggregateId(),
                        userTask.adapterId(),
                        args)
                    .replacingWhatIsStillWaiting()),
        EventTransaction.CURRENT);

  }

  /**
   * Plans an entry the application adds to the history of a workflow or of a user task.
   * <p>
   * The outbox entry is written in the caller's transaction, like every report of
   * <code>BusinessCockpitService</code>, and carries the texts as its payload. Unlike a report of a
   * change it never replaces a waiting one, because its key holds the id of the entry.
   *
   * @param adapterId The adapter holding the workflow, or <code>null</code> where nothing VanillaBP
   *          wrote down names it. It is read only if the workflow is not known
   * @param bpmnProcessId The primary BPMN process of the aggregate
   * @param workflowAggregateId The aggregate's id, serialized
   * @param entry The entry. Where it names no workflow, the dispatch looks it up, because the BPMS
   *          may not have written it yet
   * @param workflowAggregateClass The aggregate's class
   * @return Whether an outbox entry was written, <code>false</code> where the application does not
   *         report what the history is about
   */
  public boolean addHistoryEntry(
      final String adapterId,
      final String bpmnProcessId,
      final String workflowAggregateId,
      final HistoryEntryEvent entry,
      final Class<?> workflowAggregateClass) {

    try (var ignored = LogContext
        .open(
            BusinessCockpitOperations.ADD_HISTORY_ENTRY, entry.workflowModuleId(), bpmnProcessId, workflowAggregateId)
        .with(LogContext.ADAPTER, adapterId)
        .with(LogContext.WORKFLOW_ID, entry.workflowId())
        .with(LogContext.TASK_ID, entry.userTaskId())) {
      return planHistoryEntry(adapterId, bpmnProcessId, workflowAggregateId, entry, workflowAggregateClass);
    }

  }

  private boolean planHistoryEntry(
      final String adapterId,
      final String bpmnProcessId,
      final String workflowAggregateId,
      final HistoryEntryEvent entry,
      final Class<?> workflowAggregateClass) {

    if ((entry.userTaskId() == null) && !configuration.isWorkflowListEnabled()) {
      return skippedBecauseWorkflowsAreOff();
    }
    if ((entry.userTaskId() != null) && !configuration.isUserTasksEnabled()) {
      return skippedBecauseUserTasksAreOff();
    }

    final var args = new LinkedHashMap<String, String>();
    put(args, BusinessCockpitOperations.ARG_USER_TASK_ID, entry.userTaskId());
    put(args, BusinessCockpitOperations.ARG_WORKFLOW_ID, entry.workflowId());
    put(args, BusinessCockpitOperations.ARG_EVENT_ID, entry.eventId());
    put(args, BusinessCockpitOperations.ARG_TIMESTAMP, entry.timestamp().toString());
    if (entry.workflowId() == null) {
      put(args, BusinessCockpitOperations.ARG_RESOLVED_WHEN_DISPATCHED, Boolean.TRUE.toString());
    }

    return schedule(
        new ReportBeingPlanned(
            BusinessCockpitOperations.ADD_HISTORY_ENTRY, entry
                .workflowModuleId(), bpmnProcessId, adapterId, workflowAggregateClass, () -> PhaseTwoCall
                    .of(
                        BusinessCockpitOperations.addHistoryEntry(),
                        entry.workflowModuleId(),
                        bpmnProcessId,
                        workflowAggregateId,
                        adapterId,
                        args,
                        ReportPayload.of(entry))),
        EventTransaction.CURRENT);

  }

  private static boolean skippedBecauseUserTasksAreOff() {

    DebugTrail
        .step(
            CockpitStep.REPORT_SKIPPED, "'{}' is false", ConfigurationKeys
                .globalKey(ConfigurationKeys.USER_TASKS_ENABLED));
    return false;

  }

  private static boolean skippedBecauseWorkflowsAreOff() {

    DebugTrail
        .step(
            CockpitStep.REPORT_SKIPPED, "'{}' is false", ConfigurationKeys
                .globalKey(ConfigurationKeys.WORKFLOW_LIST_ENABLED));
    return false;

  }

  /**
   * The time of a call of <code>BusinessCockpitService</code>. It is later than the time of every
   * report and of every entry of the history this application made before.
   *
   * @return The time, in microseconds
   */
  public OffsetDateTime nextMoment() {

    return moments.next();

  }

  /**
   * Which instance of the workflow module this is, as every report of it says.
   *
   * @return The name of the host
   */
  public String source() {

    return source;

  }

  /**
   * Whether a BPMS half serves this adapter id.
   *
   * @param adapterId The adapter id
   * @return Whether {@link #bridgeOf(String)} answers it
   */
  public boolean hasABridgeFor(
      final String adapterId) {

    return (adapterId != null) && bridges.containsKey(adapterId);

  }

  /**
   * The BPMS half of the one adapter this application configured.
   * <p>
   * With one adapter there is nothing to elect: every workflow of the application runs there.
   * <code>BusinessCockpitService</code> asks this before it asks the election, because an
   * election may ask the BPMS and wait for it inside the application's transaction. A report does
   * not ask the election at all. Its dispatch does.
   *
   * @return The half, or empty where the application configured more than one adapter
   */
  public Optional<BusinessCockpitBpmsBridge> theOnlyBridge() {

    final var adapterIds = configuration.getConfiguredAdapterIds();
    if (adapterIds.size() != 1) {
      return Optional.empty();
    }
    return Optional.of(bridgeOf(adapterIds.iterator().next()));

  }

  /**
   * Remembers that a workflow module started, so that it can be registered at the cockpit
   * server once the application is up.
   * <p>
   * VanillaBP says this once per module and per adapter the module was deployed to, and the
   * registration is the same either way.
   *
   * @param workflowModuleId The module which started
   */
  public void workflowModuleStarted(
      final String workflowModuleId) {

    startedWorkflowModules.add(workflowModuleId);

  }

  /**
   * Notes which workflow module a BPMN process was deployed by, which VanillaBP says once per
   * file while it wires them.
   * <p>
   * The registration of a workflow module belongs to no workflow aggregate, yet it is written
   * into the store of one of the module's own aggregates. So it has to be known which
   * aggregates the module holds.
   * <p>
   * The process is also named to VanillaBP as an element of the deployed model. Its
   * <code>&#64;WorkflowDetailsProvider</code> methods are then held against the version the BPMS
   * gives it, and the start ends where none covers it. A process some class names only as a
   * secondary one is left out, because it never gets a workflow report of its own. See decision
   * 64 in the repository's DECISIONS.md.
   *
   * @param workflowModuleId The module
   * @param bpmnProcessId One of its BPMN processes
   */
  public void workflowWired(
      final String workflowModuleId,
      final String bpmnProcessId) {

    bpmnProcessesPerWorkflowModule
        .computeIfAbsent(workflowModuleId, ignored -> ConcurrentHashMap.newKeySet())
        .add(bpmnProcessId);

    // VanillaBP holds the providers against the version the BPMS gives this model once it
    // is deployed. It reads the contracts then, so they have to be there by now
    registerHandlerContracts();
    if (!reportsWorkflows() || secondaryBpmnProcesses.contains(bpmnProcessId)) {
      // no workflow report is built for it, so no provider is ever asked about it
      return;
    }
    handlers.elementsOfTheDeployedModel(WorkflowDetailsProvider.class, workflowModuleId, bpmnProcessId, List.of(List
        .of()));

  }

  @Override
  public void userTaskWired(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String taskDefinition,
      final String bpmnTaskId) {

    if (!reportsUserTasks()) {
      // no user task is reported, so no provider of one is ever called
      return;
    }
    final var lookupKeys = BusinessCockpitHandlers.lookupKeysOf(taskDefinition, bpmnTaskId);
    if (lookupKeys.isEmpty()) {
      // an empty list would stand for the process itself
      return;
    }
    registerHandlerContracts();
    handlers.elementsOfTheDeployedModel(UserTaskDetailsProvider.class, workflowModuleId, bpmnProcessId, List.of(
        lookupKeys));

  }

  /**
   * Schedules the registration of every workflow module which started.
   * <p>
   * This happens when the application is up, not while its workflow modules are being deployed.
   * Only by then is the outbox store ready. On Quarkus the store creates its table in a startup
   * observer of its own, which runs after the deployment pipeline.
   * <p>
   * Nothing is sent here. One entry is written per module, and it reaches the cockpit server
   * later. So a cockpit server which is down does not stop the application from booting: the
   * outbox keeps trying until the server answers.
   * <p>
   * A module which configured nothing about the cockpit is left out, the way it is left out of
   * everything else the extension does.
   * <p>
   * A setting a module left to its workflows is checked first, because only now is it known
   * which workflows the module holds. A workflow which does not carry that setting either ends
   * the boot, and no module is registered. The application hears about it here, and not at the
   * first event of that one process.
   */
  public void registerStartedWorkflowModules() {

    startedWorkflowModules
        .stream()
        .filter(configuration::reportsToTheCockpit)
        .forEach(
            workflowModuleId -> configuration
                .validateWhatTheWorkflowsHaveToSay(
                    workflowModuleId,
                    bpmnProcessesPerWorkflowModule.getOrDefault(workflowModuleId, Set.of())));

    // set first: a change which comes while the modules are planned is planned once more, and
    // a second plan of one module is harmless, as scheduleRegistration says
    workflowModulesRegistered.set(true);
    startedWorkflowModules
        .stream()
        .filter(configuration::reportsToTheCockpit)
        .forEach(this::scheduleRegistration);

  }

  /**
   * Registers a workflow module at the cockpit server again, because its group hierarchy
   * changed. The registration reads the hierarchy from the module's
   * {@link io.vanillabp.spi.cockpit.workflowmodules.WorkflowModuleGroupHierarchy} bean when it is
   * sent, so the cockpit gets the new one.
   * <p>
   * A change which comes before the modules were registered at startup needs nothing. That
   * registration is still to come, and it reads the hierarchy as it is then.
   *
   * @param workflowModuleId The module whose hierarchy changed
   * @throws IllegalArgumentException If the module reports nothing to the cockpit. The message
   *           names the modules which do
   */
  public void registerWorkflowModuleAgain(
      final String workflowModuleId) {

    if (!configuration.reportsToTheCockpit(workflowModuleId)) {
      throw new IllegalArgumentException(
          """
              The group hierarchy of workflow module '%s' changed, but that module reports \
              nothing to the Business Cockpit, so there is nothing to tell the cockpit. Modules \
              which report are: %s. Check the id of the WorkflowModuleGroupHierarchyChangedEvent."""
              .formatted(
                  workflowModuleId, configuration.getWorkflowModuleIds().isEmpty()
                      ? "none"
                      : String.join(", ", configuration.getWorkflowModuleIds())));
    }
    try (var ignored = contextOfTheRegistration(workflowModuleId)) {
      DebugTrail.step(CockpitStep.CALLED_BY_APPLICATION, "the group hierarchy of the workflow module changed");
      if (!workflowModulesRegistered.get() || !startedWorkflowModules.contains(workflowModuleId)) {
        DebugTrail
            .step(
                CockpitStep.REPORT_SKIPPED,
                "the workflow module is not registered yet, and the registration at startup carries the change");
        return;
      }
      scheduleRegistration(workflowModuleId);
    }

  }

  /**
   * Plans the registration of one workflow module.
   * <p>
   * A registration says that a module exists, where it answers and which group hierarchy it
   * has. All of that is read when the entry is dispatched, not when it is planned. The entry
   * carries no report.
   * <p>
   * Still, the new entry replaces a waiting one and is not dropped in favour of it. A waiting
   * entry says the same as the new one only until a dispatch takes it. From then on it may have
   * read the hierarchy already, and a change after that read is not in it. The store never
   * replaces an entry which a dispatch has taken. The new entry is then written beside it, and a
   * second registration with the new hierarchy follows. Plain scheduling would drop the new
   * entry against the one on its way, and the cockpit would never hear of the change. An entry
   * which still waits is replaced by one which says the same, so a module still registers once
   * where nothing has been sent yet.
   */
  private void scheduleRegistration(
      final String workflowModuleId) {

    try (var ignored = contextOfTheRegistration(workflowModuleId)) {
      requireTransactionFor(null)
          .requireNew(() -> outbox
              .ofWorkflowModuleRegistration(
                  workflowModuleId,
                  bpmnProcessesPerWorkflowModule
                      .getOrDefault(workflowModuleId, Set.of()))
              .scheduleReplacingWhatIsStillWaiting(
                  PhaseTwoCall
                      .of(
                          BusinessCockpitOperations.registerWorkflowModule(),
                          workflowModuleId,
                          BusinessCockpitOperations.EVERY_BPMN_PROCESS,
                          null,
                          null,
                          Map.of())
                      .replacingWhatIsStillWaiting()));
    }

  }

  private static LogContext contextOfTheRegistration(
      final String workflowModuleId) {

    return LogContext
        .open(
            BusinessCockpitOperations.REGISTER_WORKFLOW_MODULE, workflowModuleId,
            BusinessCockpitOperations.EVERY_BPMN_PROCESS, null);

  }

  /**
   * Runs a question of <code>BusinessCockpitService</code> in one transaction only: the one
   * running on the calling thread, or one of VanillaBP's own if no transaction runs.
   * <p>
   * Joining the caller's transaction makes the answer match what the caller sees. A workflow
   * service which changed its aggregate and has not written it yet gets an answer built from
   * that state, because the details provider reads the aggregate in the caller's own unit of
   * work. A transaction of the extension's own would read what is committed. It would answer
   * about the case as it was before the caller touched it, in the same call which accepts a
   * report of that very change.
   * <p>
   * If no transaction runs, one is opened, so a caller outside a transaction still gets an
   * answer. A REST controller reading a user task has no transaction to join, and it gets an
   * answer all the same.
   * <p>
   * The runner is the one the aggregate's own writes go through, for the same reason a report
   * uses it. A workflow aggregate kept in a system the platform does not manage is read
   * through the unit of work of that system and no other. Which transaction a question works in
   * is decision 21 in the repository's DECISIONS.md.
   *
   * @param <T> What the question answers with
   * @param workflowAggregateClass The aggregate the question is about
   * @param question The read to run
   * @return What the question answered
   */
  public <T> T readInOneTransaction(
      final Class<?> workflowAggregateClass,
      final Supplier<T> question) {

    return requireTransactionFor(workflowAggregateClass)
        .requireTransaction(question);

  }

  /**
   * Whether the calling thread runs a transaction the given aggregate's writes would go through.
   * <p>
   * A report through <code>BusinessCockpitService</code> needs one. The service asks before it
   * writes. So a caller without a transaction gets a message about their own code, and not the
   * platform's general message about a missing transaction.
   * <p>
   * A runner the application added answers <code>true</code> if it cannot tell. The runner then
   * refuses on its own.
   *
   * @param workflowAggregateClass The aggregate a report would be written for
   * @return Whether a transaction is open
   */
  public boolean aTransactionIsOpenFor(
      final Class<?> workflowAggregateClass) {

    return requireTransactionFor(workflowAggregateClass)
        .isTransactionActive();

  }

  /**
   * Whether a workflow module takes part in the Business Cockpit at all.
   * <code>BusinessCockpitService</code> asks this before it demands a transaction. So a module
   * which configured nothing about the cockpit is not refused for a report that is never
   * written.
   *
   * @param workflowModuleId The module
   * @return Whether it configured the extension
   */
  public boolean reportsAnythingOf(
      final String workflowModuleId) {

    return configuration.reportsToTheCockpit(workflowModuleId);

  }

  /**
   * Reads the current state of a user task and runs the details provider on it, without
   * reporting anything to the cockpit. This is what
   * <code>BusinessCockpitService.getUserTask(aggregate, id)</code> answers with.
   *
   * @param bridge The BPMS holding the task
   * @param userTask The task
   * @return The task as the cockpit would show it, or empty where the BPMS does not know it
   */
  public Optional<UserTaskEvent> readUserTask(
      final BusinessCockpitBpmsBridge bridge,
      final UserTaskReference userTask) {

    final var prefill = bridge.prefilledUserTaskDetails(userTask);
    if (prefill.isEmpty()) {
      return Optional.empty();
    }
    final var event = buildUserTaskEvent(
        userTask, UserTaskEventKind.UPDATED, UUID.randomUUID().toString(), OffsetDateTime.now());
    applyPrefill(event, prefill.get());
    invokeUserTaskDetailsProvider(event, userTask, prefill.get());
    requireAnInitiator(
        event, userTask.workflowModuleId(), userTask.bpmnProcessId(),
        userTask.taskDefinition(), "a read of the task");
    fillTitles(event, prefill.get());
    return Optional.of(event);

  }

  /**
   * The BPMS half serving one adapter id.
   * <p>
   * The adapter id the entry carries decides which half serves a dispatch. The election
   * answered that id when the event was observed. See decision 5 in the repository's
   * DECISIONS.md.
   *
   * @param adapterId The adapter id an event came from
   * @return The bridge
   * @throws IllegalStateException If no BPMS half is registered for that adapter. The message
   *           names the adapters the application configured, the halves which are registered
   *           and the five artifacts which provide one
   */
  public BusinessCockpitBpmsBridge bridgeOf(
      final String adapterId) {

    final var bridge = bridges.get(adapterId);
    if (bridge != null) {
      return bridge;
    }
    throw new IllegalStateException(
        """
            The Business Cockpit has no BPMS half for the adapter '%s'. Configured \
            adapters are: %s, and a BPMS half is registered for: %s. Add the artifact belonging \
            to that adapter's BPMS to your workflow module - \
            'io.vanillabp.businesscockpit:businesscockpit-camunda7-adapter', \
            'io.vanillabp.businesscockpit:businesscockpit-camunda8-adapter', \
            'io.vanillabp.businesscockpit:businesscockpit-cibseven-adapter', \
            'io.vanillabp.businesscockpit:businesscockpit-operaton-adapter' or \
            'io.vanillabp.businesscockpit:businesscockpit-process-engine-api-adapter', each in the \
            variant of your platform."""
            .formatted(
                adapterId,
                listed(configuration.getConfiguredAdapterIds()),
                listed(bridges.keySet())));

  }

  /**
   * Builds the report of a user-task event and the entry carrying it, in the transaction the
   * event arrived in.
   * <p>
   * The BPMS half answers out of the event it is reporting, the details provider reads the
   * workflow aggregate as the event left it, and the titles are rendered on both. What comes
   * out is the whole report, and it travels with the entry.
   *
   * @return The entry to write, or <code>null</code> where there is nothing to report
   */
  private PhaseTwoCall userTaskCall(
      final UserTaskReference userTask,
      final UserTaskEventKind kind,
      final Map<String, String> args,
      final String eventId,
      final OffsetDateTime timestamp,
      final String suspendedBy) {

    if (changesTheSuspension(kind)) {
      // a suspension carries no business data, so neither the BPMS half nor the details provider
      // is asked
      return PhaseTwoCall
          .of(
              BusinessCockpitOperations.publishUserTaskEvent(),
              userTask.workflowModuleId(),
              userTask.bpmnProcessId(),
              userTask.workflowAggregateId(),
              userTask.adapterId(),
              args,
              ReportPayload.of(suspensionReport(buildUserTaskEvent(userTask, kind, eventId, timestamp), suspendedBy)))
          .replacingWhatIsStillWaiting();
    }
    final var prefill = prefilledUserTaskDetails(userTask);
    if (prefill.isEmpty() && !ends(kind)) {
      reportDropped(described(userTask), kind.name(), userTask.adapterId());
      DebugTrail.step(CockpitStep.REPORT_DROPPED, "{}: the BPMS half says nothing about the user task", kind);
      return null;
    }
    return PhaseTwoCall
        .of(
            BusinessCockpitOperations.publishUserTaskEvent(),
            userTask.workflowModuleId(),
            userTask.bpmnProcessId(),
            userTask.workflowAggregateId(),
            userTask.adapterId(),
            args,
            ReportPayload.of(userTaskReport(userTask, kind, eventId, timestamp, prefill)))
        .replacingWhatIsStillWaiting();

  }

  /**
   * Builds the report of a user-task event out of what the BPMS half answered: the prefill, the
   * application's details provider and the titles. It is the same at the moment of the event and
   * at the dispatch of a change which is resolved then.
   *
   * @param prefill What the BPMS half answered. Empty only for an end, which is then reported
   *          without details
   * @return The report
   */
  private UserTaskEvent userTaskReport(
      final UserTaskReference userTask,
      final UserTaskEventKind kind,
      final String eventId,
      final OffsetDateTime timestamp,
      final Optional<UserTaskDetailsPrefill> prefill) {

    final var event = buildUserTaskEvent(userTask, kind, eventId, timestamp);
    if (prefill.isEmpty()) {
      reportedWithoutDetails(kind, eventId);
      event.setInitiator(Initiator.SYSTEM);
      return event;
    }
    applyPrefill(event, prefill.get());
    invokeUserTaskDetailsProvider(event, userTask, prefill.get());
    requireAnInitiator(
        event, userTask.workflowModuleId(), userTask.bpmnProcessId(),
        userTask.taskDefinition(), "the event "
            + kind.name());
    fillTitles(event, prefill.get());
    DebugTrail.step(CockpitStep.REPORT_BUILT, "{}, event '{}'", kind, eventId);
    return event;

  }

  /**
   * Builds the report of a workflow event and the entry carrying it. It is the counterpart of
   * {@link #userTaskCall} for a workflow.
   *
   * @return The entry to write, or <code>null</code> where there is nothing to report
   */
  private PhaseTwoCall workflowCall(
      final WorkflowReference workflow,
      final WorkflowEventKind kind,
      final Map<String, String> args,
      final String eventId,
      final OffsetDateTime timestamp,
      final String suspendedBy) {

    if (changesTheSuspension(kind)) {
      // see userTaskCall
      return PhaseTwoCall
          .of(
              BusinessCockpitOperations.publishWorkflowEvent(),
              workflow.workflowModuleId(),
              workflow.bpmnProcessId(),
              workflow.workflowAggregateId(),
              workflow.adapterId(),
              args,
              ReportPayload.of(suspensionReport(buildWorkflowEvent(workflow, kind, eventId, timestamp), suspendedBy)))
          .replacingWhatIsStillWaiting();
    }
    final var prefill = prefilledWorkflowDetails(workflow);
    if (prefill.isEmpty() && !ends(kind)) {
      reportDropped(described(workflow), kind.name(), workflow.adapterId());
      DebugTrail.step(CockpitStep.REPORT_DROPPED, "{}: the BPMS half says nothing about the workflow", kind);
      return null;
    }
    return PhaseTwoCall
        .of(
            BusinessCockpitOperations.publishWorkflowEvent(),
            workflow.workflowModuleId(),
            workflow.bpmnProcessId(),
            workflow.workflowAggregateId(),
            workflow.adapterId(),
            args,
            ReportPayload.of(workflowReport(workflow, kind, eventId, timestamp, prefill)))
        .replacingWhatIsStillWaiting();

  }

  /**
   * Builds the report of a workflow event out of what the BPMS half answered: the prefill, the
   * application's details provider and the titles. It is the same at the moment of the event and
   * at the dispatch of a change which is resolved then.
   *
   * @param prefill What the BPMS half answered. Empty only for an end, which is then reported
   *          without details
   * @return The report
   */
  private WorkflowEvent workflowReport(
      final WorkflowReference workflow,
      final WorkflowEventKind kind,
      final String eventId,
      final OffsetDateTime timestamp,
      final Optional<WorkflowDetailsPrefill> prefill) {

    final var module = configuration.workflowModule(workflow.workflowModuleId());
    final var event = buildWorkflowEvent(workflow, kind, eventId, timestamp);
    if (prefill.isEmpty()) {
      reportedWithoutDetails(kind, eventId);
      event.setInitiator(Initiator.SYSTEM);
      return event;
    }
    event.setBpmnProcessVersion(prefill.get().bpmnProcessVersion());
    event.setBusinessId(prefill.get().businessId());
    event.setCreatedAt(prefill.get().createdAt());
    event.setInitiator(prefill.get().initiator());
    // for the details provider to read: the suspension itself reaches the cockpit only through
    // the reports of SUSPENDED and ACTIVATED
    event.setSuspendedAt(prefill.get().suspendedAt());
    event.setSuspendedBy(prefill.get().suspendedBy());
    // set before the details provider runs, so a comment of the module replaces it
    event.setComment(prefill.get().comment());
    askTheDetailsProvider(
        HandlerCall
            .of(
                WorkflowDetailsProvider.class, workflow.workflowModuleId(),
                workflow.bpmnProcessId())
            .processVersion(workflow.processVersion())
            .workflowAggregateId(workflow.workflowAggregateId())
            .payload(event)
            .build())
        .map(WorkflowDetails.class::cast)
        .ifPresent(event::applyReturnedDetails);
    requireAnInitiator(
        event, workflow.workflowModuleId(), workflow.bpmnProcessId(), null, "the event "
            + kind.name());
    EventTitles.fill(event, module, templating, prefill.get().bpmnProcessName());
    DebugTrail.step(CockpitStep.REPORT_BUILT, "{}, event '{}'", kind, eventId);
    return event;

  }

  /**
   * What the BPMS says about a user task at the moment of the event.
   *
   * @param userTask The task the event is about
   * @return What the BPMS half answered
   * @throws IllegalStateException If the half asks to be tried again later, which nothing can do
   *           here (guiding message)
   */
  private Optional<UserTaskDetailsPrefill> prefilledUserTaskDetails(
      final UserTaskReference userTask) {

    final var bridge = bridgeOf(userTask.adapterId());
    try {
      return bridge.prefilledUserTaskDetails(userTask);
    } catch (final PhaseTwoRetryLater e) {
      throw nothingToTryAgain(bridge, described(userTask), e);
    }

  }

  /**
   * What the BPMS says about a workflow at the moment of the event.
   *
   * @param workflow The workflow the event is about
   * @return What the BPMS half answered
   * @throws IllegalStateException If the half asks to be tried again later (guiding message)
   */
  private Optional<WorkflowDetailsPrefill> prefilledWorkflowDetails(
      final WorkflowReference workflow) {

    final var bridge = bridgeOf(workflow.adapterId());
    try {
      return bridge.prefilledWorkflowDetails(workflow);
    } catch (final PhaseTwoRetryLater e) {
      throw nothingToTryAgain(bridge, described(workflow), e);
    }

  }

  private void dispatchUserTaskEvent(
      final PhaseTwoCall call) {

    if (call.args().containsKey(BusinessCockpitOperations.ARG_RESOLVED_WHEN_DISPATCHED)) {
      dispatchUserTaskChange(call);
      return;
    }
    send(
        call.hasPayload()
            ? ReportPayload.userTaskEvent(call.payload())
            : userTaskEventWithoutItsReport(call));

  }

  /**
   * Sends an entry of the history. Where it names no workflow yet, the BPMS half is asked now, the
   * way {@link #dispatchWorkflowChange} asks for the workflows of a changed aggregate. While the BPMS
   * has not written the workflow, the entry goes back to the outbox.
   * <p>
   * An aggregate with several workflows gets one entry for each, with an id of its own. An entry about
   * a user task belongs to the workflow of that task. The half is asked for the task only where there
   * are several workflows to choose from, because a task which ended a moment ago is often gone.
   * <p>
   * A half which knows that the BPMS removed the workflow says so, and then the entry is dropped with a
   * warning, as for a change ({@link #endsBecauseItIsGone}).
   */
  private void dispatchHistoryEntry(
      final PhaseTwoCall entry) {

    if (!entry.hasPayload()) {
      logger
          .warn(
              "Dropping an entry of the history of aggregate '{}' of '{}/{}': it has lost its texts. An outbox entry and its payload are written together, so check that this application writes both in one transaction.",
              entry.workflowAggregateId(), entry.workflowModuleId(), entry.bpmnProcessId());
      DebugTrail.step(CockpitStep.REPORT_DROPPED, "the entry of the history lost its texts");
      return;
    }
    final var event = ReportPayload.historyEntryEvent(entry.payload());
    if (event.workflowId() != null) {
      send(event);
      return;
    }

    final var call = withItsAdapter(entry, event.timestamp());
    final var bridge = bridgeOf(call.adapterId());
    final var workflowIds = readInOneTransaction(
        aggregateOf(call.workflowModuleId(), call.bpmnProcessId(), null),
        () -> workflowIdsOf(event, bridge, call));
    if (workflowIds.isEmpty()) {
      final var waitingFor = WaitingFor.workflowOfAHistoryEntry(call);
      final var waited = waitedSince(event.timestamp());
      if (!endsBecauseItIsGone(
          waitingFor, waited, theWindowIsOver -> bridge
              .whyTheWorkflowIsGone(
                  call.workflowModuleId(), call.bpmnProcessId(), call.workflowAggregateId(),
                  theWindowIsOver))) {
        tryTheChangeAgainLater(waited, waitingFor);
      }
      return;
    }
    theHalfNamed(workflowIds.size(), "workflow(s)");
    workflowIds
        .forEach(
            workflowId -> send(
                event
                    .forWorkflow(
                        workflowIds.size() == 1
                            ? event.eventId()
                            : "%s-%s".formatted(event.eventId(), workflowId),
                        workflowId)));

  }

  private static void theHalfNamed(
      final int howMany,
      final String what) {

    DebugTrail.step(CockpitStep.CHANGE_RESOLVED, "the BPMS half named {} {}", howMany, what);

  }

  private static List<String> workflowIdsOf(
      final HistoryEntryEvent event,
      final BusinessCockpitBpmsBridge bridge,
      final PhaseTwoCall call) {

    final var workflowIds = bridge
        .workflowsOfAggregate(call.workflowModuleId(), call.bpmnProcessId(), call.workflowAggregateId())
        .stream()
        .map(WorkflowReference::workflowId)
        .distinct()
        .toList();
    if ((event.userTaskId() == null) || (workflowIds.size() < 2)) {
      return workflowIds;
    }
    return bridge
        .userTaskOfAggregate(
            call.workflowModuleId(), call.bpmnProcessId(), call.workflowAggregateId(), event
                .userTaskId())
        .map(UserTaskReference::workflowId)
        .map(List::of)
        .orElseGet(() -> {
          // the report has to name a workflow. The cockpit knows the one of every task it holds, and
          // takes that instead of this one
          DebugTrail
              .step(
                  CockpitStep.CHANGE_RESOLVED,
                  "the BPMS half names {} workflows and does not know the user task any more, so the entry is sent with the first one",
                  workflowIds.size());
          return List.of(workflowIds.getFirst());
        });

  }

  private void dispatchWorkflowEvent(
      final PhaseTwoCall call) {

    if (call.args().containsKey(BusinessCockpitOperations.ARG_RESOLVED_WHEN_DISPATCHED)) {
      dispatchWorkflowChange(call);
      return;
    }
    send(
        call.hasPayload()
            ? ReportPayload.workflowEvent(call.payload())
            : workflowEventWithoutItsReport(call));

  }

  /**
   * Resolves a changed workflow aggregate the BPMS half could not name in the application's
   * transaction, builds its reports and sends them.
   * <p>
   * The half is asked now which workflows the aggregate has and what it says about each of them,
   * and the application's details provider runs in a transaction of this dispatch. That is the
   * exception decision 26 in the repository's DECISIONS.md makes for this one way.
   * <p>
   * An empty answer of the half means that its BPMS has not written the workflow yet, so the entry
   * is given back to the outbox and comes again a little later ({@link #tryTheChangeAgainLater}).
   * An exception of the half travels on to the outbox, which repeats the entry with its own
   * backoff, and a <code>PhaseTwoRetryLater</code> of the half is an answer the outbox
   * understands. A half which knows that the BPMS removed the workflow says so, and then the entry
   * ends without a report ({@link #endsBecauseItIsGone}).
   * <p>
   * Several workflows of one aggregate are sent one by one. If a later one fails, the entry
   * comes again and sends the earlier ones a second time, with the same event ids. The outbox
   * promises at-least-once delivery anyway, so this is fine.
   */
  private void dispatchWorkflowChange(
      final PhaseTwoCall entry) {

    final var args = entry.args();
    final var eventId = args.get(BusinessCockpitOperations.ARG_EVENT_ID);
    final var timestamp = parseTimestamp(args.get(BusinessCockpitOperations.ARG_TIMESTAMP));
    final var call = withItsAdapter(entry, timestamp);
    final var bridge = bridgeOf(call.adapterId());
    final var reports = readInOneTransaction(
        aggregateOf(call.workflowModuleId(), call.bpmnProcessId(), null),
        () -> {
          final var workflows = bridge
              .workflowsOfAggregate(
                  call.workflowModuleId(), call.bpmnProcessId(), call.workflowAggregateId());
          if (workflows.isEmpty()) {
            return List.<WorkflowEvent>of();
          }
          theHalfNamed(workflows.size(), "workflow(s)");
          final var built = new LinkedList<WorkflowEvent>();
          for (final var workflow : workflows) {
            LogContext.add(LogContext.WORKFLOW_ID, workflow.workflowId());
            final var prefill = bridge.prefilledWorkflowDetails(workflow);
            if (prefill.isEmpty()) {
              return List.<WorkflowEvent>of();
            }
            built
                .add(
                    workflowReport(
                        workflow, WorkflowEventKind.UPDATED, eventIdOfOneOf(
                            eventId, workflow.workflowId(), workflows.size()),
                        timestamp, prefill));
          }
          return built;
        });
    if (reports.isEmpty()) {
      final var waitingFor = WaitingFor.workflow(call);
      final var waited = waitedSince(timestamp);
      if (!endsBecauseItIsGone(
          waitingFor, waited, theWindowIsOver -> bridge
              .whyTheWorkflowIsGone(
                  call.workflowModuleId(), call.bpmnProcessId(), call.workflowAggregateId(),
                  theWindowIsOver))) {
        tryTheChangeAgainLater(waited, waitingFor);
      }
      return;
    }
    reports.forEach(this::send);

  }

  /**
   * Resolves a changed user task whose report the BPMS half could not build in the application's
   * transaction, builds the report and sends it. It is the counterpart of
   * {@link #dispatchWorkflowChange} for user tasks.
   * <p>
   * The entry names the task as VanillaBP wrote it down when it delivered the task. Where
   * VanillaBP wrote nothing down, the entry names the id the application named, and the half is
   * asked for that task first ({@link BusinessCockpitBpmsBridge#userTaskOfAggregate}). Where the
   * application named no task either, the half is asked for every open task of the aggregate.
   * <p>
   * An empty answer about a named task means that its BPMS has not written the task yet, so the
   * entry is given back to the outbox and comes again a little later. An empty answer of the
   * search for every task is taken as it is: an aggregate without an open task is nothing
   * unusual, and nothing is sent. An exception of the half travels on to the outbox, and a
   * <code>PhaseTwoRetryLater</code> of the half is an answer the outbox understands. A half which
   * knows that the BPMS removed the task says so, and then the entry ends without a report
   * ({@link #endsBecauseItIsGone}).
   */
  private void dispatchUserTaskChange(
      final PhaseTwoCall entry) {

    final var args = entry.args();
    final var eventId = args.get(BusinessCockpitOperations.ARG_EVENT_ID);
    final var timestamp = parseTimestamp(args.get(BusinessCockpitOperations.ARG_TIMESTAMP));
    final var call = withItsAdapter(entry, timestamp);
    final var bridge = bridgeOf(call.adapterId());
    final var named = userTaskOf(call);
    final var reports = readInOneTransaction(
        aggregateOf(call.workflowModuleId(), call.bpmnProcessId(), null),
        () -> {
          final var userTasks = userTasksOfTheChange(bridge, named);
          if (userTasks.isEmpty()) {
            return Optional.<List<UserTaskEvent>>empty();
          }
          theHalfNamed(userTasks.get().size(), "user task(s)");
          final var built = new LinkedList<UserTaskEvent>();
          for (final var userTask : userTasks.get()) {
            LogContext.add(LogContext.WORKFLOW_ID, userTask.workflowId());
            LogContext.add(LogContext.TASK_ID, userTask.userTaskId());
            LogContext.add(LogContext.TASK_DEFINITION, userTask.taskDefinition());
            final var prefill = bridge.prefilledUserTaskDetails(userTask);
            if (prefill.isEmpty()) {
              return Optional.<List<UserTaskEvent>>empty();
            }
            built
                .add(
                    userTaskReport(
                        userTask, UserTaskEventKind.UPDATED, eventIdOfOneOf(
                            eventId, userTask.userTaskId(), userTasks.get().size()),
                        timestamp, prefill));
          }
          return Optional.<List<UserTaskEvent>>of(built);
        });
    if (reports.isEmpty()) {
      final var waitingFor = WaitingFor.userTask(named);
      final var waited = waitedSince(timestamp);
      if (!endsBecauseItIsGone(
          waitingFor, waited, theWindowIsOver -> bridge.whyTheUserTaskIsGone(named))) {
        tryTheChangeAgainLater(waited, waitingFor);
      }
      return;
    }
    if (reports.get().isEmpty()) {
      DebugTrail.step(CockpitStep.REPORT_SKIPPED, "the aggregate has no open user task");
      return;
    }
    reports.get().forEach(this::send);

  }

  /**
   * The entry with the adapter of its aggregate. An entry written without one is the change of an
   * application with several adapters, where nothing VanillaBP wrote down named the adapter.
   * <p>
   * This runs in the transaction of the dispatch, so nothing here waits. VanillaBP's rows are read
   * first, because the row of the start may have come in the meantime. A workflow which started
   * before VanillaBP wrote such rows, or whose row is past its retention, never gets one. Only the
   * election finds it, and the election may ask a BPMS and wait for it. So it is asked on a thread of
   * its own ({@link ElectionInTheBackground}), and the entry goes back to the outbox until the answer
   * is there.
   * <p>
   * The election answers "no adapter" by throwing. Some BPMS write what the engine did into a
   * separate store, a little later. There a workflow started a moment ago looks exactly like
   * this. So the entry gets the same window as every other change: it goes back to the outbox,
   * and it is blocked after ten minutes. It is only blocked for an answer the election gave after
   * the window had ended. An entry which is dispatched for the first time after that, because the
   * application was down, still gets its question asked.
   *
   * @param call The entry as the outbox read it
   * @param timestamp When the change happened
   * @return The entry, naming its adapter
   * @throws PhaseTwoRetryLater While the election has not answered, or names no adapter and the
   *           window is open
   * @throws PhaseTwoPermanentFailure Once the election named no adapter for the whole window
   */
  private PhaseTwoCall withItsAdapter(
      final PhaseTwoCall call,
      final OffsetDateTime timestamp) {

    if (call.adapterId() != null) {
      return call;
    }
    final var question = new ElectionInTheBackground.Question(
        call.workflowModuleId(), call.bpmnProcessId(), call.workflowAggregateId());
    final Optional<String> recorded;
    try {
      recorded = election
          .get()
          .recordedLocationOfWorkflow(call.workflowModuleId(), call.bpmnProcessId(), call.workflowAggregateId())
          .map(WorkflowLocation::adapterId);
    } catch (final IllegalStateException e) {
      // no workflow service serves the process any more, and the election would say the same
      return noAdapterYet(call, timestamp, e);
    }
    if (recorded.isPresent()) {
      electionInTheBackground.forget(question);
      return namingItsAdapter(call, recorded.get(), "VanillaBP wrote it down");
    }

    final var answer = electionInTheBackground
        .answerTo(question)
        .orElseThrow(() -> comeBackForTheAnswer(call, question));
    if (answer.adapterId() != null) {
      return namingItsAdapter(call, answer.adapterId(), "the election named it");
    }
    if (answer.failure() instanceof final IllegalStateException noAdapter) {
      final var endOfTheWindow = timestamp.toInstant().plus(CHANGE_RESOLUTION_WINDOW);
      final var theWindowIsOver = !Instant.now().isBefore(endOfTheWindow);
      if (theWindowIsOver && !answer.askedAt().isBefore(endOfTheWindow)) {
        electionInTheBackground.forget(question);
      } else {
        electionInTheBackground.askAgain(question);
        if (theWindowIsOver) {
          throw comeBackForTheAnswer(call, question);
        }
      }
      return noAdapterYet(call, timestamp, noAdapter);
    }
    // any other failure is the outbox's to count, as if the election had been asked right here
    electionInTheBackground.forget(question);
    if (answer.failure() instanceof final Error error) {
      throw error;
    }
    throw (RuntimeException) answer.failure();

  }

  private static PhaseTwoCall namingItsAdapter(
      final PhaseTwoCall call,
      final String adapterId,
      final String how) {

    LogContext.add(LogContext.ADAPTER, adapterId);
    DebugTrail.step(CockpitStep.BPMS_ELECTED, "{}", how);
    return new PhaseTwoCall(
        call.operation(), call.workflowModuleId(), call.bpmnProcessId(), call
            .workflowAggregateId(), adapterId, call.args(), call.idempotencyKey(), call.payload(), call
                .replacesWhatIsStillWaiting());

  }

  /** Never returns: the entry goes back to the outbox, or is blocked once its window is over. */
  private static PhaseTwoCall noAdapterYet(
      final PhaseTwoCall call,
      final OffsetDateTime timestamp,
      final IllegalStateException answer) {

    tryTheChangeAgainLater(waitedSince(timestamp), WaitingFor.adapter(call, answer));
    throw answer;

  }

  /**
   * The election has not answered yet, and that says nothing about the workflow. So neither the
   * window of a change nor the limit of the outbox, <code>vanillabp.outbox.wait-for-visibility-at-most</code>,
   * may end this wait. Both could be over already where the application was down for hours. The
   * deadline of its own replaces the limit of the outbox.
   */
  private PhaseTwoRetryLater comeBackForTheAnswer(
      final PhaseTwoCall call,
      final ElectionInTheBackground.Question question) {

    return new PhaseTwoRetryLater(
        "VanillaBP wrote down no adapter for the change of aggregate '%s' of '%s/%s', so the election is asked in the background and has not answered yet"
            .formatted(call.workflowAggregateId(), call.workflowModuleId(), call
                .bpmnProcessId()), electionInTheBackground
                    .pauseBeforeTheNextLook(question), Instant.now().plus(CHANGE_RESOLUTION_WINDOW));

  }

  /**
   * The user tasks a changed user-task entry is about, as the BPMS half names them now.
   *
   * @param named The task the entry names
   * @return The tasks, or empty where the half says nothing about a task the entry names. A
   *         present but empty list means the entry names no task and the aggregate has no open
   *         one
   */
  private static Optional<List<UserTaskReference>> userTasksOfTheChange(
      final BusinessCockpitBpmsBridge bridge,
      final UserTaskReference named) {

    if (named.userTaskId() == null) {
      return Optional
          .of(
              bridge
                  .userTasksOfAggregate(
                      named.workflowModuleId(), named.bpmnProcessId(), named
                          .workflowAggregateId(),
                      List.of()));
    }
    if (named.workflowId() == null) {
      return bridge
          .userTaskOfAggregate(
              named.workflowModuleId(), named.bpmnProcessId(), named.workflowAggregateId(), named
                  .userTaskId())
          .map(List::of);
    }
    return Optional.of(List.of(named));

  }

  /**
   * The user task an entry names, read back from its arguments. Fields the entry does not carry
   * stay empty.
   */
  private static UserTaskReference userTaskOf(
      final PhaseTwoCall call) {

    final var args = call.args();
    return new UserTaskReference(
        call.adapterId(), call.workflowModuleId(), call.bpmnProcessId(), args.get(
            BusinessCockpitOperations.ARG_PROCESS_VERSION), call.workflowAggregateId(), args.get(
                BusinessCockpitOperations.ARG_WORKFLOW_ID), args.get(BusinessCockpitOperations.ARG_USER_TASK_ID), args
                    .get(
                        BusinessCockpitOperations.ARG_TASK_DEFINITION), args
                            .get(BusinessCockpitOperations.ARG_BPMN_TASK_ID));

  }

  /**
   * The event id of the report of one workflow or one task of a changed aggregate. An entry
   * which ends up as one report keeps its own id. Where it ends up as several, each of them gets
   * an id of its own, derived from the entry's id, so that a repeated dispatch sends the same ids
   * again.
   *
   * @param eventId The id of the entry
   * @param reportedId The id of the workflow or the task the report is about
   * @param numberOfReports How many reports the entry ends up as
   */
  private static String eventIdOfOneOf(
      final String eventId,
      final String reportedId,
      final int numberOfReports) {

    if (numberOfReports == 1) {
      return eventId;
    }
    return UUID
        .nameUUIDFromBytes(
            "%s|%s".formatted(eventId, reportedId).getBytes(StandardCharsets.UTF_8))
        .toString();

  }

  /**
   * Asks the BPMS half whether what a change is about is gone from its BPMS for good. Then nobody
   * will ever answer, and an operator could do nothing about a blocked entry. So the entry ends, and
   * a line at WARN says what was dropped and why. It is no ERROR, because nothing is broken. It is
   * visible in normal work, because the cockpit keeps showing the data of the report before.
   * <p>
   * A change which is younger than the shortest distance between two attempts does not ask. Most of the
   * time the BPMS is only a moment behind, and the next attempt finds the record. The age decides this
   * and not the outbox: an entry which came back with a <code>PhaseTwoRetryLater</code> does not count
   * as attempted there.
   *
   * @param waitingFor What the change waits for, in the words of the log
   * @param waited How long the change has waited
   * @param half Asks the half. It is told whether the window is over
   * @return Whether the entry ends
   */
  private static boolean endsBecauseItIsGone(
      final WaitingFor waitingFor,
      final Duration waited,
      final Function<Boolean, Optional<String>> half) {

    if (waited.compareTo(FIRST_DISTANCE_OF_A_CHANGE) < 0) {
      return false;
    }
    final var gone = half.apply(isOver(waited));
    gone
        .ifPresent(
            reason -> {
              logger
                  .warn(
                      "Dropping {}, so the Business Cockpit keeps what it showed before. {} says that it is gone: {}. Nothing has to be done.",
                      waitingFor.change(),
                      waitingFor.askerAtTheStartOfASentence(),
                      reason);
              DebugTrail.step(CockpitStep.REPORT_DROPPED, "its BPMS removed what it is about");
            });
    return gone.isPresent();

  }

  private static Duration waitedSince(
      final OffsetDateTime timestamp) {

    return Duration.between(timestamp, OffsetDateTime.now());

  }

  private static boolean isOver(
      final Duration waited) {

    return waited.compareTo(CHANGE_RESOLUTION_WINDOW) >= 0;

  }

  /**
   * Gives a change back to the outbox while its BPMS has not written the workflow yet, or blocks
   * its entry once it waited for {@link #CHANGE_RESOLUTION_WINDOW}.
   * <p>
   * The window is ten minutes, because that is how long an exporter of Camunda 8 may stand still
   * without a report getting lost. The extension ends the window itself. The outbox does not count
   * a <code>PhaseTwoRetryLater</code> as an attempt, and it blocks such an entry only after
   * <code>vanillabp.outbox.wait-for-visibility-at-most</code>, which is hours by default.
   * <p>
   * The distance starts at two seconds and grows with the time the change has waited
   * ({@link #distanceToTheNextAttempt}). While an exporter stands still for minutes, its BPMS is
   * not asked every two seconds for every waiting change.
   * <p>
   * A change which waited the whole window is not dropped. Its entry is blocked with a
   * <code>PhaseTwoPermanentFailure</code>, the same state the outbox gives an entry after
   * <code>block-after-attempts</code>, and the log says so at ERROR. Ten minutes without the
   * workflow mean that something is wrong: the aggregate has no workflow in that BPMS, or the
   * BPMS stopped writing it. Somebody has to look, and a blocked entry stays where it can be
   * seen. A dropped change would be gone. The line links to the platform's page on blocked outbox
   * entries, which shows how to find the entry and open it again, and it names the column the
   * entry keeps its reason in.
   *
   * @param waited How long the change has waited since it happened
   * @param waitingFor What the change waits for, in the words of the log
   * @throws PhaseTwoRetryLater While the window is open
   * @throws PhaseTwoPermanentFailure Once the change waited the whole window
   */
  static void tryTheChangeAgainLater(
      final Duration waited,
      final WaitingFor waitingFor) {

    if (isOver(waited)) {
      logger
          .error(
              "Not reporting {} to the Business Cockpit: {} has named {} for {}. Either {}, or the BPMS has not written it for that long. The outbox entry is now blocked, and the outbox names it in a line of its own. Check {} and that its BPMS writes what its engine does (on Camunda 8, that the exporter runs). The outbox keeps the blocked entry and does not dispatch it again by itself. The entry keeps the reason in the column LAST_FAILURE, on MongoDB in the field lastFailure. How to find the entry and open it again or delete it: {}",
              waitingFor.change(),
              waitingFor.asker(),
              waitingFor.missing(),
              CHANGE_RESOLUTION_WINDOW,
              waitingFor.otherReading(),
              waitingFor.whatToCheck(),
              PhaseTwoOutbox.BLOCKED_ENTRIES_GUIDE);
      throw new PhaseTwoPermanentFailure(
          "%s named %s for %s, which is %s"
              .formatted(
                  waitingFor.askerAtTheStartOfASentence(), waitingFor.missing(), CHANGE_RESOLUTION_WINDOW,
                  waitingFor.change()), null);
    }
    // an outbox does not count an entry which comes back like this, so nothing here knows the first
    // attempt from a later one. A line above DEBUG would come with each of the 46 attempts
    DebugTrail
        .step(
            CockpitStep.CHANGE_NOT_RESOLVED_YET,
            "{} names {} yet, as a BPMS does while its storage is behind its engine",
            waitingFor.asker(),
            waitingFor.missing());
    throw new PhaseTwoRetryLater(
        "%s names %s yet, which is %s"
            .formatted(waitingFor.askerAtTheStartOfASentence(), waitingFor.missing(), waitingFor
                .change()), distanceToTheNextAttempt(waited));

  }

  /**
   * What a change resolved at its dispatch waits for, in the words its log lines use.
   *
   * @param change The change, for example "the change of aggregate 'A' of 'module/Process'"
   * @param asker Who was asked and named nothing, for example "the BPMS half of adapter 'c8'"
   * @param missing What the asker did not name, fitting "the BPMS half has named ..."
   * @param otherReading The reading of a silence which is no delay of the BPMS, fitting
   *          "Either ..."
   * @param whatToCheck What an operator checks, fitting "Check ..."
   */
  record WaitingFor(
                    String change,
                    String asker,
                    String missing,
                    String otherReading,
                    String whatToCheck) {

    static WaitingFor workflow(
        final PhaseTwoCall call) {

      return new WaitingFor(
          "the change of aggregate '%s' of '%s/%s'"
              .formatted(call.workflowAggregateId(), call.workflowModuleId(), call
                  .bpmnProcessId()), halfOf(
                      call.adapterId()), "no workflow of it", "the aggregate has no workflow in that BPMS", "that the aggregate has a workflow in adapter '%s'"
                          .formatted(call.adapterId()));

    }

    /** An entry of the history waits for the same as a change, and the log names it as what it is. */
    static WaitingFor workflowOfAHistoryEntry(
        final PhaseTwoCall call) {

      final var change = workflow(call);
      return new WaitingFor(
          "an entry of the history of aggregate '%s' of '%s/%s'"
              .formatted(call.workflowAggregateId(), call.workflowModuleId(), call
                  .bpmnProcessId()), change.asker(), change.missing(), change.otherReading(), change
                      .whatToCheck());

    }

    static WaitingFor userTask(
        final UserTaskReference userTask) {

      return new WaitingFor(
          "the change of user task '%s' of aggregate '%s' of '%s/%s'"
              .formatted(
                  userTask.userTaskId(), userTask.workflowAggregateId(),
                  userTask.workflowModuleId(),
                  userTask
                      .bpmnProcessId()), halfOf(
                          userTask
                              .adapterId()), "nothing about that task", "the task is not one of that aggregate in that BPMS", "that user task '%s' belongs to aggregate '%s' in adapter '%s'"
                                  .formatted(
                                      userTask.userTaskId(), userTask.workflowAggregateId(), userTask.adapterId()));

    }

    /**
     * A change whose entry names no adapter, while the election names none either.
     *
     * @param call The entry's call
     * @param answer What the election threw, whose message says why it named no adapter
     */
    static WaitingFor adapter(
        final PhaseTwoCall call,
        final RuntimeException answer) {

      return new WaitingFor(
          "the change of aggregate '%s' of '%s/%s'"
              .formatted(call.workflowAggregateId(), call.workflowModuleId(), call
                  .bpmnProcessId()), "VanillaBP's election", "no adapter holding it", "the aggregate has no workflow in any adapter configured for it", "that the aggregate has a workflow in one of its adapters (the election answered: %s)"
                      .formatted(answer.getMessage()));

    }

    private static String halfOf(
        final String adapterId) {

      return "the BPMS half of adapter '%s'".formatted(adapterId);

    }

    String askerAtTheStartOfASentence() {

      return Character.toUpperCase(asker.charAt(0)) + asker.substring(1);

    }

  }

  /**
   * How long a change waits before it is resolved again: two seconds, or a tenth of the time it
   * has waited so far, whichever is longer.
   * <p>
   * Two seconds serve the usual case, an exporter a moment behind its engine. The tenth makes
   * the distances grow by a tenth per attempt once the change waited twenty seconds. Ten attempts
   * cover the first twenty seconds, and about thirty-six more reach the ten minutes. So a change
   * whose BPMS stands still asks it about forty-six times in ten minutes instead of three hundred
   * (see {@link #tryTheChangeAgainLater}).
   *
   * @param waited How long the change has waited since it happened
   * @return The distance to the next attempt
   */
  static Duration distanceToTheNextAttempt(
      final Duration waited) {

    final var tenth = waited.dividedBy(10);
    return tenth.compareTo(FIRST_DISTANCE_OF_A_CHANGE) > 0
        ? tenth
        : FIRST_DISTANCE_OF_A_CHANGE;

  }

  /**
   * The report of an entry whose report is gone: the identifiers of the event and nothing else.
   * <p>
   * An entry keeps its bytes for as long as it stands in the outbox, waiting or blocked, and
   * loses them together with itself once it was dispatched. An entry which outlives its own
   * bytes was therefore written by a transaction which crashed between the entry and the bytes,
   * which is possible where MongoDB writes outside a transaction. All that is left is to send
   * it without business data, and that is the better choice: the cockpit keeps what it stored
   * about that task before. A task whose end is never reported would stay open in the list for
   * good.
   */
  private UserTaskEvent userTaskEventWithoutItsReport(
      final PhaseTwoCall call) {

    final var args = call.args();
    final var kind = UserTaskEventKind
        .valueOf(args.get(BusinessCockpitOperations.ARG_EVENT_KIND));
    final var userTask = new UserTaskReference(
        call.adapterId(), call.workflowModuleId(), call.bpmnProcessId(), args.get(
            BusinessCockpitOperations.ARG_PROCESS_VERSION), call.workflowAggregateId(), args.get(
                BusinessCockpitOperations.ARG_WORKFLOW_ID), args.get(BusinessCockpitOperations.ARG_USER_TASK_ID), args
                    .get(
                        BusinessCockpitOperations.ARG_TASK_DEFINITION), args
                            .get(BusinessCockpitOperations.ARG_BPMN_TASK_ID));
    reportWithoutItsPayload(described(userTask), kind.name());
    return buildUserTaskEvent(
        userTask, kind, args.get(BusinessCockpitOperations.ARG_EVENT_ID),
        parseTimestamp(args.get(BusinessCockpitOperations.ARG_TIMESTAMP)));

  }

  /**
   * The report of a workflow entry whose report is gone, for the reasons given at
   * {@link #userTaskEventWithoutItsReport}.
   */
  private WorkflowEvent workflowEventWithoutItsReport(
      final PhaseTwoCall call) {

    final var args = call.args();
    final var kind = WorkflowEventKind
        .valueOf(args.get(BusinessCockpitOperations.ARG_EVENT_KIND));
    final var workflow = new WorkflowReference(
        call.adapterId(), call.workflowModuleId(), call.bpmnProcessId(), args.get(
            BusinessCockpitOperations.ARG_PROCESS_VERSION), call.workflowAggregateId(), args
                .get(BusinessCockpitOperations.ARG_WORKFLOW_ID));
    reportWithoutItsPayload(described(workflow), kind.name());
    return buildWorkflowEvent(
        workflow, kind, args.get(BusinessCockpitOperations.ARG_EVENT_ID),
        parseTimestamp(args.get(BusinessCockpitOperations.ARG_TIMESTAMP)));

  }

  private void dispatchWorkflowModuleRegistration(
      final PhaseTwoCall call) {

    final var module = configuration.workflowModule(call.workflowModuleId());
    final var provider = workflowModuleDetailsProviders.get(call.workflowModuleId());
    final var event = new RegisterWorkflowModuleEvent(
        UUID.randomUUID().toString(), OffsetDateTime.now(), source, module.workflowModuleId(), module
            .workflowModuleUri(), RegisterWorkflowModuleEvent.TASK_PROVIDER_API_URI_PATH, RegisterWorkflowModuleEvent.WORKFLOW_PROVIDER_API_URI_PATH, provider == null
                ? List.of()
                : provider.getAccessibleToGroups(), configuration.groupHierarchyOf(module.workflowModuleId()));
    send("the registration of the workflow module", event.eventId(), () -> transport.registerWorkflowModule(event));

  }

  private UserTaskEvent buildUserTaskEvent(
      final UserTaskReference userTask,
      final UserTaskEventKind kind,
      final String eventId,
      final OffsetDateTime timestamp) {

    final var module = configuration.workflowModule(userTask.workflowModuleId());
    final var event = new UserTaskEvent(kind);
    event.setEventId(eventId);
    event.setTimestamp(timestamp);
    event.setSource(source);
    event.setUserTaskId(userTask.userTaskId());
    event.setWorkflowId(userTask.workflowId());
    event.setWorkflowModuleId(userTask.workflowModuleId());
    event.setBpmnProcessId(userTask.bpmnProcessId());
    event.setTaskDefinition(userTask.taskDefinition());
    event.setBpmnTaskId(userTask.bpmnTaskId());
    event.setUiUriPath(module.uiUriPath());
    event.setUiUriType(module.uiUriType());
    return event;

  }

  private WorkflowEvent buildWorkflowEvent(
      final WorkflowReference workflow,
      final WorkflowEventKind kind,
      final String eventId,
      final OffsetDateTime timestamp) {

    final var module = configuration.workflowModule(workflow.workflowModuleId());
    final var event = new WorkflowEvent(kind);
    event.setEventId(eventId);
    event.setTimestamp(timestamp);
    event.setSource(source);
    event.setWorkflowId(workflow.workflowId());
    event.setWorkflowModuleId(workflow.workflowModuleId());
    event.setBpmnProcessId(workflow.bpmnProcessId());
    event.setUiUriPath(module.uiUriPath());
    event.setUiUriType(module.uiUriType());
    return event;

  }

  private void applyPrefill(
      final UserTaskEvent event,
      final UserTaskDetailsPrefill prefill) {

    event.setBpmnProcessVersion(prefill.bpmnProcessVersion());
    event.setBusinessId(prefill.businessId());
    event.setSubWorkflowId(prefill.subWorkflowId());
    event.setInitiator(prefill.initiator());
    event.setAssignee(prefill.assignee());
    event.setCandidateUsers(prefill.candidateUsers());
    event.setCandidateGroups(prefill.candidateGroups());
    event.setDueDate(prefill.dueDate());
    event.setFollowUpDate(prefill.followUpDate());
    event.setCreatedAt(prefill.createdAt());
    // for the details provider to read: the suspension itself reaches the cockpit only through
    // the reports of SUSPENDED and ACTIVATED
    event.setSuspendedAt(prefill.suspendedAt());
    event.setSuspendedBy(prefill.suspendedBy());
    // set before the details provider runs, so a comment of the module replaces it
    event.setComment(prefill.comment());
    if (prefill.workflowId() != null) {
      event.setWorkflowId(prefill.workflowId());
    }

  }

  /**
   * Runs the application's <code>&#64;UserTaskDetailsProvider</code>, if it has one.
   * <p>
   * The aggregate is there to be read. The platform does not save it afterwards, whichever way
   * the provider was reached. A provider is a question about what to report, not an instruction
   * to change the case. See decision 17 in the repository's DECISIONS.md. The contract of the
   * annotation carries that rule, so no call repeats it.
   */
  private void invokeUserTaskDetailsProvider(
      final UserTaskEvent event,
      final UserTaskReference userTask,
      final UserTaskDetailsPrefill prefill) {

    final var call = HandlerCall
        .of(
            UserTaskDetailsProvider.class, userTask.workflowModuleId(),
            userTask.bpmnProcessId())
        .lookupKeys(
            BusinessCockpitHandlers
                .lookupKeysOf(userTask.taskDefinition(), userTask.bpmnTaskId()))
        .processVersion(userTask.processVersion())
        .workflowAggregateId(userTask.workflowAggregateId())
        .payload(event);
    // a variable the engine holds as null is left out instead of being handed on. VanillaBP
    // copies the variables of an invocation into an immutable map, and such a map has no room
    // for a null. A '@TaskParam' of a variable nobody set receives null either way
    prefill
        .variables()
        .forEach((
            name,
            value) -> {
          if (value != null) {
            call.variable(name, value);
          }
        });
    prefill.multiInstances().forEach(call::multiInstance);
    askTheDetailsProvider(call.build())
        .map(UserTaskDetails.class::cast)
        .ifPresent(event::applyReturnedDetails);

  }

  /**
   * Calls the details provider of the application, if it has one for this task or workflow. The trail
   * names neither what it read nor what it returned.
   */
  private Optional<?> askTheDetailsProvider(
      final HandlerCall call) {

    DebugTrail.step(CockpitStep.ASKING_DETAILS_PROVIDER, "if the application has one");
    final Optional<?> details;
    try {
      details = handlers.invoke(call);
    } catch (final RuntimeException | Error e) {
      DebugTrail.step(CockpitStep.DETAILS_PROVIDER_THREW, "{}", e.getClass().getName());
      throw e;
    }
    DebugTrail
        .step(
            CockpitStep.DETAILS_PROVIDER_ANSWERED, details.isPresent()
                ? "it returned details"
                : "nothing came back: the application has no provider for this, or it returned nothing");
    return details;

  }

  private void fillTitles(
      final UserTaskEvent event,
      final UserTaskDetailsPrefill prefill) {

    EventTitles
        .fill(
            event,
            configuration.workflowModule(event.getWorkflowModuleId()),
            templating,
            prefill.bpmnTaskName(),
            prefill.bpmnProcessName());

  }

  /**
   * Makes sure a report names an initiator, after the details provider had its say.
   *
   * @param event The report being built
   * @param workflowModuleId The module the report belongs to
   * @param bpmnProcessId The BPMN process the report belongs to
   * @param taskDefinition The task definition, for a message naming the task
   * @param describedEvent What happened, as a message names it
   */
  private void requireAnInitiator(
      final UserTaskEvent event,
      final String workflowModuleId,
      final String bpmnProcessId,
      final String taskDefinition,
      final String describedEvent) {

    event
        .setInitiator(
            initiatorOf(
                event.getInitiator(), workflowModuleId, bpmnProcessId, taskDefinition,
                describedEvent));

  }

  /**
   * The same rule for the report of a workflow, which has no task to name.
   *
   * @param event The report being built
   * @param workflowModuleId The module the report belongs to
   * @param bpmnProcessId The BPMN process the report belongs to
   * @param taskDefinition Always <code>null</code> here, so that both calls read alike
   * @param describedEvent What happened, as a message names it
   */
  private void requireAnInitiator(
      final WorkflowEvent event,
      final String workflowModuleId,
      final String bpmnProcessId,
      final String taskDefinition,
      final String describedEvent) {

    event
        .setInitiator(
            initiatorOf(
                event.getInitiator(), workflowModuleId, bpmnProcessId, taskDefinition,
                describedEvent));

  }

  /**
   * The initiator a report carries, which is never nothing.
   * <p>
   * The order is prefill, then the details provider, then this. An adapter fills what its BPMS
   * knows, the provider may set it or overwrite it, and only what is still empty afterwards
   * meets the rule. What happens then is what the application configured: with
   * <code>system</code> the constant is filled in, with <code>by-application</code> the report
   * fails.
   * <p>
   * A provider which called <code>setInitiator(null)</code> on purpose, to drop a value its
   * BPMS prefilled, looks exactly like a provider which did nothing. To drop such a value, a
   * provider sets the constant on purpose.
   *
   * @param initiator What stands in the report
   * @return The value to report
   * @throws IllegalStateException If nothing stands there and the application answers for the
   *           initiator itself. The message names both ways out and says what the failure costs
   */
  private String initiatorOf(
      final String initiator,
      final String workflowModuleId,
      final String bpmnProcessId,
      final String taskDefinition,
      final String describedEvent) {

    if ((initiator != null) && !initiator.isBlank()) {
      return initiator;
    }
    if (configuration.initiatorSource(workflowModuleId, bpmnProcessId) == InitiatorSource.SYSTEM) {
      return Initiator.SYSTEM;
    }
    throw new IllegalStateException(
        """
            No initiator was set for %s: workflow module '%s', BPMN process '%s'%s. This \
            workflow is configured as '%s', so the application answers who the initiator is. Set \
            it in your @WorkflowDetailsProvider or @UserTaskDetailsProvider method, out of what \
            the workflow aggregate knows about the user. Or set the constant Initiator.SYSTEM, \
            where no user caused this one event. Until one of the two is done, none of the work \
            this event belongs to is committed. That is on purpose: nobody can find out later \
            who caused a case, so a case reported without an initiator would stay without one \
            for good. The setting is read at '%s', at '%s' and at '%s', most specific first."""
            .formatted(
                describedEvent,
                workflowModuleId,
                bpmnProcessId,
                taskDefinition == null
                    ? ""
                    : ", user task '%s'".formatted(taskDefinition),
                InitiatorSource.BY_APPLICATION.configuredAs(),
                ConfigurationKeys
                    .workflowKey(
                        workflowModuleId, bpmnProcessId, ConfigurationKeys.INITIATOR_SOURCE),
                ConfigurationKeys
                    .workflowModuleKey(workflowModuleId, ConfigurationKeys.INITIATOR_SOURCE),
                ConfigurationKeys.globalKey(ConfigurationKeys.INITIATOR_SOURCE)));

  }

  /**
   * One report on its way into the outbox: what it is about, and how it is built.
   *
   * @param operation The name of the operation, for a message about a failed report
   * @param workflowModuleId The module the event belongs to
   * @param bpmnProcessId The BPMN process the event belongs to
   * @param adapterId The BPMS the event came from
   * @param workflowAggregateClass The aggregate the caller knows, or <code>null</code>
   * @param buildTheEntry Builds the report and the entry carrying it. It is called inside the
   *          transaction the entry is written in, because a report is put together from the
   *          workflow aggregate and has to read it as that transaction sees it
   */
  private record ReportBeingPlanned(
                                    String operation,
                                    String workflowModuleId,
                                    String bpmnProcessId,
                                    String adapterId,
                                    Class<?> workflowAggregateClass,
                                    Supplier<PhaseTwoCall> buildTheEntry) {
  }

  /**
   * Builds one report and writes its entry, into the store the workflow aggregate's transaction
   * reaches and into the transaction the caller asked for.
   * <p>
   * {@link EventTransaction#CURRENT} runs through the transaction runner instead of writing
   * straight away. A BPMS half which promised a running transaction and brought none is then
   * told about it, instead of having its entry committed on its own.
   * <p>
   * The report is built inside that transaction and not before it. It reads the workflow
   * aggregate, and the answer has to be the one the transaction of the event sees: a workflow
   * service which changed its aggregate and has not written it yet is reported with that
   * change. It is the rule a question of the service follows as well, see decision 21 in the
   * repository's DECISIONS.md.
   */
  private boolean schedule(
      final ReportBeingPlanned report,
      final EventTransaction transaction) {

    try {
      return scheduleInItsTransaction(report, transaction);
    } catch (final RuntimeException | Error e) {
      DebugTrail.step(CockpitStep.REPORT_FAILED, "{}", e.getClass().getName());
      throw e;
    }

  }

  private boolean scheduleInItsTransaction(
      final ReportBeingPlanned report,
      final EventTransaction transaction) {

    if (!configuration.reportsToTheCockpit(report.workflowModuleId())) {
      DebugTrail
          .step(CockpitStep.REPORT_SKIPPED, "the workflow module configured none of the Business Cockpit's settings");
      return false;
    }
    final var aggregateClass = aggregateOf(
        report.workflowModuleId(), report.bpmnProcessId(), report.workflowAggregateClass());
    final var store = aggregateClass == null
        ? outbox.ofEventObservedByABpms(report.workflowModuleId(), report.bpmnProcessId())
        : outbox.ofWorkflowAggregate(aggregateClass);
    final var transactionRunner = requireTransactionFor(aggregateClass);
    if (transaction == EventTransaction.NEW) {
      return transactionRunner.requireNew(() -> buildAndSchedule(store, report));
    }
    // whether the entry was written at all tells the two failures apart. A runner which never
    // reached the supplier refused the transaction. Everything else is the store's own failure
    // and travels on as it is
    final var entered = new AtomicBoolean();
    try {
      return transactionRunner.inCurrent(() -> {
        entered.set(true);
        return buildAndSchedule(store, report);
      });
    } catch (final RuntimeException e) {
      if (entered.get()) {
        throw e;
      }
      throw new IllegalStateException(
          """
              The Business Cockpit was asked to report %s of workflow module '%s' with \
              EventTransaction.CURRENT, and the thread it was asked on runs no transaction. That \
              value means "write the entry in the transaction the BPMS is already in", which only \
              an embedded engine invoking its listeners inside its own transaction can promise. \
              The BPMS half of adapter '%s' has to pass EventTransaction.NEW where it reports from \
              a worker thread, or open a transaction around the report."""
              .formatted(
                  report.operation(), report.workflowModuleId(), report.adapterId()), e);
    }

  }

  /**
   * Builds the report and hands its entry to the store.
   * <p>
   * The entry of a report replaces a waiting entry of the same key. It is not dropped in favour of the
   * waiting one. An entry carries its report now, so the waiting one carries the older state,
   * and a user reading the cockpit after a backlog wants the newest. As before, the waiting
   * reports of one task end up as one. See decision 26 in the repository's
   * DECISIONS.md. An entry of the history replaces none, because each one says something of its own.
   *
   * @return Whether an entry was written
   */
  private static boolean buildAndSchedule(
      final PhaseTwoOutbox store,
      final ReportBeingPlanned report) {

    final var call = report.buildTheEntry().get();
    if (call == null) {
      return false;
    }
    return call.replacesWhatIsStillWaiting()
        ? store.scheduleReplacingWhatIsStillWaiting(call)
        : store.schedule(call);

  }

  /**
   * The workflow aggregate an entry belongs to. It is the class VanillaBP serves that BPMN
   * process of that workflow module with, and otherwise the class the caller knows.
   * <p>
   * The class decides both the store and the transaction, and VanillaBP names the class whose
   * own writes reach that store. So a caller who names another class is served with VanillaBP's
   * answer instead of being refused. Two workflow services may declare one BPMN process for
   * different aggregates. VanillaBP then serves the process with the class it found first and
   * warns about the other. If the extension refused there, it would end a boot which the
   * platform lets run, and it would repeat a warning which has already been said.
   */
  private Class<?> aggregateOf(
      final String workflowModuleId,
      final String bpmnProcessId,
      final Class<?> workflowAggregateClass) {

    return handlers
        .workflowAggregateOf(workflowModuleId, bpmnProcessId)
        .orElse(workflowAggregateClass);

  }

  /**
   * Says that a report was dropped because the BPMS says nothing about what it is about.
   * <p>
   * A dropped report was to carry details, so the cockpit loses what it would have shown. That
   * is why it is logged, with everything needed to find the case again. The BPMS half is asked
   * while the event is being observed, so an empty answer means that the half has nothing about
   * the very event it is reporting.
   * <p>
   * Only a report of a task or a case which is still running reaches this method. An end is
   * reported without its details instead, because a report which never arrives leaves a task
   * the cockpit shows as open forever.
   */
  private static void reportDropped(
      final String what,
      final String kind,
      final String adapterId) {

    logger
        .warn(
            "Not reporting {} as {} to the Business Cockpit: the BPMS half of adapter '{}' says nothing about it",
            what,
            kind,
            adapterId);

  }

  /**
   * Says that an end was reported with the identifiers alone.
   * <p>
   * The BPMS was asked and answered nothing. For an end that is an answer, not a defect. An
   * engine may forget a task the moment it is over. The cockpit then keeps the business data of
   * the last change instead of the data the case was finished with, and this line says which
   * case that happened to.
   */
  private static void reportedWithoutDetails(
      final Enum<?> kind,
      final String eventId) {

    DebugTrail
        .step(
            CockpitStep.REPORT_BUILT, "{} without details, event '{}': the BPMS half says nothing about it", kind,
            eventId);

  }

  /**
   * Says that an entry outlived the report it was to carry, and what that costs.
   */
  private static void reportWithoutItsPayload(
      final String what,
      final String kind) {

    logger
        .warn(
            """
                Reporting {} as {} to the Business Cockpit with its identifiers alone: the entry \
                carries no report any more. A report is written beside its entry and the two are \
                removed together once the entry was dispatched, so this entry lost its report to \
                a write which never committed, which is possible where MongoDB writes outside a \
                transaction. Check that this application writes an outbox entry and its report in \
                one transaction. The cockpit keeps what it knows about this one from the report \
                before.""",
            what,
            kind);

  }

  /**
   * Refuses a BPMS half which asks for a report to be repeated later, at the moment of an event.
   * <p>
   * That answer needs an entry the outbox can bring back. A report is built while the event is
   * observed, and there is no entry yet. The one way where the answer is understood is a change
   * which is resolved when its entry is dispatched, and that way asks the half directly
   * ({@link #dispatchWorkflowChange} and {@link #dispatchUserTaskChange}).
   */
  private static IllegalStateException nothingToTryAgain(
      final BusinessCockpitBpmsBridge bridge,
      final String what,
      final PhaseTwoRetryLater cause) {

    return new IllegalStateException(
        """
            The BPMS half of adapter '%s' (%s) asked for the report about %s to be tried again \
            later, and there is nothing to try again here: the report is put together while the \
            BPMS event is being observed, and the outbox entry is written after that. A half \
            answers this question out of the event it is reporting. A task listener of an \
            embedded engine holds every field already, and a half whose engine is remote keeps \
            what the engine delivered. A storage which runs behind the engine cannot answer at \
            this moment, because the event being observed has not reached it yet."""
            .formatted(bridge.adapterId(), bridge.adapterType(), what), cause);

  }

  private static String described(
      final UserTaskReference userTask) {

    return "user task '%s' (workflow '%s' of '%s/%s', aggregate '%s')"
        .formatted(
            userTask.userTaskId(), userTask.workflowId(), userTask.workflowModuleId(), userTask
                .bpmnProcessId(),
            userTask.workflowAggregateId());

  }

  private static String described(
      final WorkflowReference workflow) {

    return "workflow '%s' of '%s/%s' (aggregate '%s')"
        .formatted(
            workflow.workflowId(), workflow.workflowModuleId(), workflow.bpmnProcessId(), workflow
                .workflowAggregateId());

  }

  private static String listed(
      final Collection<String> names) {

    return names.isEmpty()
        ? "none"
        : String.join(", ", names);

  }

  /**
   * @param kind What happened to the user task
   * @return Whether the task is over afterwards
   */
  private static boolean ends(
      final UserTaskEventKind kind) {

    return (kind == UserTaskEventKind.COMPLETED) || (kind == UserTaskEventKind.CANCELED);

  }

  /**
   * @param kind What happened to the workflow
   * @return Whether the case is over afterwards
   */
  private static boolean ends(
      final WorkflowEventKind kind) {

    return (kind == WorkflowEventKind.COMPLETED) || (kind == WorkflowEventKind.CANCELLED);

  }

  /**
   * Names the person on the report of a suspension or an activation, as its initiator. The cockpit
   * stores the initiator of these reports as {@code suspendedBy}. It is the only thing such a report
   * carries besides the identifiers and the moment.
   */
  private static UserTaskEvent suspensionReport(
      final UserTaskEvent event,
      final String suspendedBy) {

    event.setInitiator(suspendedBy);
    DebugTrail.step(CockpitStep.REPORT_BUILT, "{} with the identifiers alone, event '{}'", event.getEventKind(),
        event.getEventId());
    return event;

  }

  /** @see #suspensionReport(UserTaskEvent, String) */
  private static WorkflowEvent suspensionReport(
      final WorkflowEvent event,
      final String suspendedBy) {

    event.setInitiator(suspendedBy);
    DebugTrail.step(CockpitStep.REPORT_BUILT, "{} with the identifiers alone, event '{}'", event.getEventKind(),
        event.getEventId());
    return event;

  }

  /**
   * Whether the kind of a user-task event says that the process instance was suspended or
   * activated again.
   *
   * @param kind What happened to the user task
   * @return Whether the report is built from the identifiers alone
   */
  private static boolean changesTheSuspension(
      final UserTaskEventKind kind) {

    return (kind == UserTaskEventKind.SUSPENDED) || (kind == UserTaskEventKind.ACTIVATED);

  }

  /**
   * Whether the kind of a workflow event says that the process instance was suspended or
   * activated again.
   *
   * @param kind What happened to the workflow
   * @return Whether the report is built from the identifiers alone
   */
  private static boolean changesTheSuspension(
      final WorkflowEventKind kind) {

    return (kind == WorkflowEventKind.SUSPENDED) || (kind == WorkflowEventKind.ACTIVATED);

  }

  private static void put(
      final Map<String, String> args,
      final String key,
      final String value) {

    if (value != null) {
      args.put(key, value);
    }

  }

  private static String eventIdOf(
      final String bpmsEventId) {

    return (bpmsEventId == null) || bpmsEventId.isBlank()
        ? UUID.randomUUID().toString()
        : bpmsEventId;

  }

  /**
   * Reads back the time an entry was written with.
   * <p>
   * A value which cannot be read ends the dispatch for good. It is not replaced by the current
   * time. The cockpit orders the history of a case by this timestamp, so an entry with a broken
   * one would be repeated forever or, worse, be shown at the wrong moment. Only this extension
   * writes the value, so an unreadable one is a defect which no retry heals.
   */
  private static OffsetDateTime parseTimestamp(
      final String timestamp) {

    if (timestamp == null) {
      return OffsetDateTime.now();
    }
    try {
      return OffsetDateTime.parse(timestamp);
    } catch (final DateTimeParseException e) {
      throw new PhaseTwoPermanentFailure(
          """
              The outbox entry of a Business Cockpit report carries '%s' as its '%s', which is no \
              ISO-8601 timestamp. The entry cannot be dispatched and repeating it will not change \
              that; remove it from the outbox store."""
              .formatted(timestamp, BusinessCockpitOperations.ARG_TIMESTAMP), e);
    }

  }

  /**
   * The BPMS halves by the adapter id each of them serves.
   *
   * @param bridges What the application brought
   * @return The halves, one per adapter id
   * @throws IllegalStateException If two of them claim the same adapter id, which would make
   *           the answer to "who holds this task" depend on the order the beans were found in
   */
  private static Map<String, BusinessCockpitBpmsBridge> bridgesByAdapterId(
      final Collection<BusinessCockpitBpmsBridge> bridges) {

    final var byAdapterId = new LinkedHashMap<String, BusinessCockpitBpmsBridge>();
    for (final var bridge : bridges) {
      final var previous = byAdapterId.put(bridge.adapterId(), bridge);
      if (previous != null) {
        throw new IllegalStateException(
            """
                Two beans implementing BusinessCockpitBpmsBridge serve the adapter '%s': %s and \
                %s. The Business Cockpit asks exactly one of them what a BPMS knows about a task \
                or a workflow, so let each configured adapter have one - a bridge of a second \
                BPMS answers for the adapter id that BPMS is configured under."""
                .formatted(
                    bridge.adapterId(),
                    TheClassOfABean.nameOf(previous),
                    TheClassOfABean.nameOf(bridge)));
      }
    }
    return byAdapterId;

  }

  private static Map<String, WorkflowModuleDetailsProvider> detailsProvidersByWorkflowModule(
      final Collection<WorkflowModuleDetailsProvider> providers) {

    final var byWorkflowModule = new LinkedHashMap<String, WorkflowModuleDetailsProvider>();
    for (final var provider : providers) {
      final var previous = byWorkflowModule.put(provider.getWorkflowModuleId(), provider);
      if (previous != null) {
        throw new IllegalStateException(
            """
                Two beans implementing WorkflowModuleDetailsProvider answer for the workflow \
                module '%s': %s and %s. The Business Cockpit asks exactly one of them which \
                groups may see the module's cases, so let each module have one."""
                .formatted(
                    provider.getWorkflowModuleId(),
                    TheClassOfABean.nameOf(previous),
                    TheClassOfABean.nameOf(provider)));
      }
    }
    return byWorkflowModule;

  }

  /**
   * Which instance of the workflow module reported an event. The cockpit shows it where several
   * instances report the same case and somebody has to tell which log to read.
   */
  private static String sourceOfThisInstance() {

    try {
      return InetAddress.getLocalHost().getHostName();
    } catch (final UnknownHostException e) {
      return "unknown-host";
    }

  }

}
