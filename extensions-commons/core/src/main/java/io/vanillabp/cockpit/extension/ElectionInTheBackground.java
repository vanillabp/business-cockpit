package io.vanillabp.cockpit.extension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.vanillabp.cockpit.extension.spi.observability.CockpitStep;
import io.vanillabp.integration.extension.spi.election.WorkflowElection;
import io.vanillabp.integration.spi.observability.DebugTrail;
import io.vanillabp.integration.spi.observability.LogContext;

/**
 * Asks VanillaBP's election which adapter holds a workflow, on threads of its own. The election may
 * ask a BPMS and wait for it. The dispatch of an outbox entry runs in a transaction, so it must not
 * wait there. It orders the question here, gives its entry back to the outbox and reads the answer
 * the next time.
 * <p>
 * Only a workflow without a row of VanillaBP is looked up this way: one which started before VanillaBP
 * wrote such rows, or one whose row is past its retention. Everything else is answered by
 * {@link WorkflowElection#recordedLocationOfWorkflow}.
 * <p>
 * The answers live in the memory of this node. If the outbox hands the entry to another node, that
 * node asks once more itself.
 */
class ElectionInTheBackground {

  private static final Logger logger = LoggerFactory.getLogger(ElectionInTheBackground.class);

  /** So many workflows are looked up at once. A mass change must not flood a BPMS with questions. */
  private static final int THREADS = 4;

  /** So many questions wait at most. More are refused, and their entries ask again later. */
  private static final int WAITING_QUESTIONS = 1_000;

  /** How long an answer is kept. A workflow does not change its BPMS, so this only saves memory. */
  private static final Duration ANSWER_KEPT_FOR = Duration.ofMinutes(10);

  /** A question which is open longer is said to hang. It is the window of a change. */
  private static final Duration LONGEST_ANSWER = BusinessCockpitExtension.CHANGE_RESOLUTION_WINDOW;

  private static final Duration FIRST_PAUSE = Duration.ofSeconds(2);

  private static final Duration LONGEST_PAUSE = Duration.ofSeconds(30);

  /** What the logging context calls the question. It runs on a thread which belongs to no entry. */
  private static final String ACTION = "businesscockpit:ELECT_ADAPTER";

  /**
   * Whose workflow is looked up.
   *
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The BPMN process
   * @param workflowAggregateId The id of the workflow aggregate
   */
  record Question(
                  String workflowModuleId,
                  String bpmnProcessId,
                  String workflowAggregateId) {
  }

  /**
   * What the election said.
   *
   * @param askedAt When the election was asked
   * @param adapterId The adapter which holds the workflow, or {@code null} if it threw
   * @param failure What the election threw, or {@code null}. An {@link IllegalStateException} is its
   *        way to say that no adapter holds the workflow
   */
  record Answer(
                Instant askedAt,
                String adapterId,
                Throwable failure) {
  }

  private static final class Lookup {

    private final AtomicInteger timesTooEarly = new AtomicInteger();

    private volatile Answer answer;

    /** When the election was asked, or {@code null} while the question waits for a thread. */
    private volatile Instant askedAt;

    private final AtomicBoolean saidThatItHangs = new AtomicBoolean();

  }

  private final Clock clock;

  private final Supplier<WorkflowElection> election;

  private final UnaryOperator<Runnable> asThePlatformRunsIt;

  private final Map<Question, Lookup> lookups = new ConcurrentHashMap<>();

  private final ThreadPoolExecutor threads;

  /**
   * Creates the lookup. No thread runs before the first question.
   *
   * @param election VanillaBP's election
   * @param asThePlatformRunsIt Puts around a question what the platform needs on a thread of its own
   */
  ElectionInTheBackground(
      final Supplier<WorkflowElection> election,
      final UnaryOperator<Runnable> asThePlatformRunsIt) {

    this(election, asThePlatformRunsIt, Clock.systemUTC());

  }

  /**
   * Creates the lookup with a clock of its own.
   *
   * @param election VanillaBP's election
   * @param asThePlatformRunsIt Puts around a question what the platform needs on a thread of its own
   * @param clock Says how long a question has been open
   */
  ElectionInTheBackground(
      final Supplier<WorkflowElection> election,
      final UnaryOperator<Runnable> asThePlatformRunsIt,
      final Clock clock) {

    this.clock = clock;
    this.election = election;
    this.asThePlatformRunsIt = asThePlatformRunsIt;
    final var number = new AtomicInteger();
    this.threads = new ThreadPoolExecutor(
        THREADS, THREADS, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(WAITING_QUESTIONS), work -> {
          final var thread = new Thread(work, "business-cockpit-election-"
              + number.incrementAndGet());
          thread.setDaemon(true);
          return thread;
        });
    this.threads.allowCoreThreadTimeOut(true);

  }

  /**
   * The answer of the election, if it is there. If it is not, the question is ordered, and the
   * caller comes back after {@link #pauseBeforeTheNextLook(Question)}.
   *
   * @param question Whose workflow is looked up
   * @return The answer, or empty while the election is still asked
   */
  Optional<Answer> answerTo(
      final Question question) {

    forgetOldAnswers();
    final var lookup = lookups.get(question);
    if (lookup == null) {
      ask(question);
      return Optional.empty();
    }
    if (lookup.answer == null) {
      warnIfTheElectionDoesNotReturn(question, lookup);
    }
    return Optional.ofNullable(lookup.answer);

  }

  /**
   * An adapter which asks its BPMS without a time limit can keep the election for good. Nothing
   * blocks the entry then, because there is no answer, so only this line says why the report never
   * comes. It comes once per question. A question which still waits for a thread is not
   * meant: the ones which keep the threads have their own line.
   */
  private void warnIfTheElectionDoesNotReturn(
      final Question question,
      final Lookup lookup) {

    final var askedAt = lookup.askedAt;
    if ((askedAt == null) || clock.instant().isBefore(askedAt.plus(LONGEST_ANSWER)) || !lookup.saidThatItHangs
        .compareAndSet(false, true)) {
      return;
    }
    logger.warn(
        "VanillaBP's election was asked {} ago which adapter holds the workflow of aggregate '{}' of '{}/{}', and it has not returned. The reports of this workflow to the Business Cockpit wait for it. An adapter asks its BPMS and gets no answer, probably without a time limit. Check that each BPMS configured for this workflow module answers, and that the client of the adapter has a timeout.",
        LONGEST_ANSWER, question.workflowAggregateId(), question.workflowModuleId(), question.bpmnProcessId());

  }

  /**
   * Asks the election once more, after it named no adapter.
   *
   * @param question Whose workflow is looked up
   */
  void askAgain(
      final Question question) {

    lookups.remove(question);
    ask(question);

  }

  /**
   * Forgets an answer, so the next question is asked from the start.
   *
   * @param question Whose workflow was looked up
   */
  void forget(
      final Question question) {

    lookups.remove(question);

  }

  /**
   * How long to wait before the answer is looked for again. It is short, because most answers take
   * milliseconds. It doubles each time, because a BPMS behind its engine takes seconds, and many
   * waiting entries should not keep the outbox busy.
   *
   * @param question Whose workflow is looked up
   * @return The pause
   */
  Duration pauseBeforeTheNextLook(
      final Question question) {

    final var lookup = lookups.get(question);
    if (lookup == null) {
      // the question was refused, because too many wait already
      return LONGEST_PAUSE;
    }
    final var pause = FIRST_PAUSE.multipliedBy(1L << Math.min(lookup.timesTooEarly.getAndIncrement(), 4));
    return pause.compareTo(LONGEST_PAUSE) < 0 ? pause : LONGEST_PAUSE;

  }

  /** Ends the threads. A question which is still open is asked again after the next start. */
  void stop() {

    threads.shutdownNow();

  }

  private void ask(
      final Question question) {

    final var lookup = new Lookup();
    if (lookups.putIfAbsent(question, lookup) != null) {
      return;
    }
    // the thread belongs to nobody, and on both platforms classes are found through the loader of
    // the application
    final var classLoader = Thread.currentThread().getContextClassLoader();
    try {
      threads.execute(() -> {
        lookup.askedAt = clock.instant();
        Thread.currentThread().setContextClassLoader(classLoader);
        try {
          asThePlatformRunsIt.apply(() -> lookup.answer = answerOfTheElection(question)).run();
        } catch (final RuntimeException | Error e) {
          lookup.answer = new Answer(Instant.now(), null, e);
        }
      });
    } catch (final RejectedExecutionException e) {
      lookups.remove(question, lookup);
      if (threads.isShutdown()) {
        DebugTrail.step(CockpitStep.CHANGE_NOT_RESOLVED_YET, "the application stops, so the election is not asked");
      } else {
        DebugTrail
            .step(
                CockpitStep.CHANGE_NOT_RESOLVED_YET,
                "too many workflows are looked up already, so the election is asked later");
      }
    }

  }

  private Answer answerOfTheElection(
      final Question question) {

    final var askedAt = Instant.now();
    try (var ignored = LogContext
        .open(ACTION, question.workflowModuleId(), question.bpmnProcessId(), question.workflowAggregateId())) {
      DebugTrail.step(CockpitStep.ASKING_ELECTION, "which adapter holds the workflow");
      try {
        final var adapterId = election
            .get()
            .adapterIdOfWorkflow(
                question.workflowModuleId(), question.bpmnProcessId(), question.workflowAggregateId());
        LogContext.add(LogContext.ADAPTER, adapterId);
        DebugTrail.step(CockpitStep.ELECTION_ANSWERED, "it names an adapter");
        return new Answer(askedAt, adapterId, null);
      } catch (final RuntimeException | Error e) {
        DebugTrail.step(CockpitStep.ELECTION_ANSWERED, "it names no adapter: {}", e.getClass().getName());
        return new Answer(askedAt, null, e);
      }
    }

  }

  private void forgetOldAnswers() {

    final var tooOld = Instant.now().minus(ANSWER_KEPT_FOR);
    lookups
        .values()
        .removeIf(lookup -> (lookup.answer != null) && lookup.answer.askedAt().isBefore(tooOld));

  }

}
