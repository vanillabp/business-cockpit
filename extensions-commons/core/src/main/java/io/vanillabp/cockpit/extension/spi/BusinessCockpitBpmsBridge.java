package io.vanillabp.cockpit.extension.spi;

import java.util.List;
import java.util.Optional;

/**
 * The BPMS half of the Business Cockpit extension: one implementation per configured adapter
 * id, answering the questions the platform-neutral half cannot answer itself.
 * <p>
 * A BPMS half registers one bean per bridge, or one bean holding a
 * <code>List&lt;BusinessCockpitBpmsBridge&gt;</code> where it builds a bridge per configured
 * adapter id and cannot say at build time how many that is. Both shapes are collected, on
 * Spring Boot and on Quarkus.
 * <p>
 * The neutral half owns the event model, the details providers, the templating and the
 * transports, and it knows no engine. This interface is everything it asks an engine for, and
 * it is kept small: five questions, each about one workflow or one user task named by
 * identifiers, and four more with a default, {@link #workflowsOfAggregateRightAway},
 * {@link #reportsAChangedUserTaskRightAway}, {@link #whyTheWorkflowIsGone} and
 * {@link #whyTheUserTaskIsGone}.
 * <p>
 * <b>When these methods run.</b> The two <code>prefilled…</code> methods are called at the
 * moment of the event, inside the transaction it arrived in, while the report is being put
 * together. A half answers them out of the event it is reporting: a task listener of an
 * embedded engine holds every field of a task already, and a half whose engine is remote keeps
 * what the engine delivered to it. Asking a storage which runs behind the engine does not work
 * there, because the event being reported has not reached it yet.
 * <p>
 * <code>prefilledUserTaskDetails</code> serves a second moment as well.
 * <code>BusinessCockpitService.getUserTask</code> reads a task somebody asks about now, and
 * that read is not about an event at all. A half which cannot answer both out of one source
 * reads the engine for this one and keeps the event's own values for the other.
 * <p>
 * The three <code>…OfAggregate</code> methods are called from
 * <code>io.vanillabp.spi.cockpit.BusinessCockpitService</code>. The two which serve a report
 * run inside the transaction the application was in, except for a change which is resolved
 * when its entry is dispatched (see below). <code>userTaskOfAggregate</code> runs
 * inside that one, or inside a transaction the extension opened where the application brought
 * none. None of them may assume an engine transaction is open.
 * <p>
 * <b>What a failure means.</b> The two <code>prefilled…</code> methods have three answers, and
 * picking the right one decides whether a report is made, made without business data, or not
 * made at all.
 * <ol>
 * <li>The values, where the BPMS says something about the task or the workflow.</li>
 * <li>An exception, where the half cannot read what it was asked for. It travels on to the
 * caller, which is the engine reporting the event, so the engine's own work fails and says so.
 * A report is only read here, but what is read has to be right. A defect hidden by repeating
 * the call is a defect nobody fixes.</li>
 * <li>An empty result, where the BPMS says nothing about it. A report about a task or a case
 * which is still running is then dropped and the log says so; an end is reported with its
 * identifiers and without business data, because a report which never arrives leaves a task
 * the cockpit shows as open for good.</li>
 * </ol>
 * <code>io.vanillabp.integration.spi.PhaseTwoRetryLater</code> is no answer at the moment of an
 * event. It asks for an entry to be dispatched again, and at that moment there is no entry yet.
 * A half which throws it there gets a message which says so. The one place where it is an answer is
 * a change which is resolved when its entry is dispatched, see {@link
 * #workflowsOfAggregateRightAway} and {@link #reportsAChangedUserTaskRightAway}.
 * <p>
 * <b>A change which is resolved later.</b> <code>aggregateChanged(aggregate)</code> runs in the
 * transaction of the application. Some engines copy what they hold into a separate store, a
 * little after the fact. A half for such an engine cannot always name the workflows of a case
 * there, because that store may not hold them yet. Such a half says so through
 * {@link #workflowsOfAggregateRightAway}. The extension then writes an entry without a report,
 * and when the entry is dispatched it calls {@link #workflowsOfAggregate} and
 * {@link #prefilledWorkflowDetails}. An empty answer there means "not yet", and the extension
 * tries again for a while. See decision 26 in the repository's DECISIONS.md for where a report
 * is built. <code>aggregateChanged(aggregate, userTaskIds)</code> works the same way for user
 * tasks, see {@link #reportsAChangedUserTaskRightAway}.
 * <p>
 * <b>A record which is gone for good.</b> A BPMS may remove the history of an ended workflow after
 * a while. Then an empty answer never changes, and the entry would block for nothing. A half which
 * can tell this from "not yet" says so with {@link #whyTheWorkflowIsGone} and
 * {@link #whyTheUserTaskIsGone}.
 * <p>
 * <b>What an empty answer of the three <code>…OfAggregate</code> methods means.</b> That this
 * BPMS says nothing about the task or the workflow which was asked about. It is silence and not
 * an ending, and a half may not answer it to mean the task is over.
 * <p>
 * The reason is that no BPMS can promise the stronger reading. Some engines copy what they hold
 * into a separate store, a little after the fact. There a task created a moment ago is missing
 * from the answer, exactly like a task which ended. A half which answers from what its own node
 * was served has the same gap for a case another node serves.
 * Only an engine asked inside the caller's transaction really knows.
 * <p>
 * So where its answer is empty, a half logs both readings, and nothing in the neutral
 * half turns an empty answer into the end of a task. A report is left out, the cockpit keeps the
 * data it stored before, and <code>BusinessCockpitService.getUserTask</code> hands the empty
 * answer to the application with a javadoc saying what may be read into it. An end reaches the
 * cockpit through the half's own event, never through a search.
 *
 * @see BusinessCockpitEventPublisher for the other direction, which the BPMS half calls
 */
public interface BusinessCockpitBpmsBridge {

  /**
   * The adapter id of this bridge.
   *
   * @return The configured adapter id this bridge serves. Two adapter ids of the same BPMS
   *         type mean two bridges, because during a migration each of them holds workflows of
   *         its own
   */
  String adapterId();

  /**
   * The type of the BPMS behind this bridge.
   *
   * @return The adapter type this bridge belongs to (<code>camunda7</code>,
   *         <code>camunda8</code>, <code>cibseven</code>, <code>operaton</code>,
   *         <code>process-engine-api</code>), used only to name the BPMS in messages
   */
  String adapterType();

  /**
   * What the BPMS says about the given user task: the values of the event being reported, or
   * the values of now where <code>BusinessCockpitService.getUserTask</code> asks.
   *
   * @param userTask The task to read
   * @return The values read, or empty where the BPMS says nothing about the task, which ends
   *         the report of a running task for good
   */
  Optional<UserTaskDetailsPrefill> prefilledUserTaskDetails(
      UserTaskReference userTask);

  /**
   * What the BPMS says about the given workflow, at the moment of the event being reported.
   *
   * @param workflow The workflow to read
   * @return The values read, or empty where the BPMS says nothing about the workflow, which
   *         ends the report of a running case for good
   */
  Optional<WorkflowDetailsPrefill> prefilledWorkflowDetails(
      WorkflowReference workflow);

  /**
   * The workflows of one workflow aggregate this BPMS holds, which is what
   * <code>BusinessCockpitService.aggregateChanged(aggregate)</code> reports a change of. A
   * workflow which already ended is included where the BPMS can still tell, so that the
   * cockpit's view of a finished case is complete.
   *
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The primary BPMN process of the aggregate
   * @param workflowAggregateId The aggregate's id, serialized
   * @return The workflows, empty where the BPMS names none of them. Empty is silence and not
   *         the end of a case
   */
  List<WorkflowReference> workflowsOfAggregate(
      String workflowModuleId,
      String bpmnProcessId,
      String workflowAggregateId);

  /**
   * The workflows of one workflow aggregate, as far as this half can name them in the
   * application's transaction without reading anything which may not be written yet.
   * <p>
   * <code>BusinessCockpitService.aggregateChanged(aggregate)</code> asks this first. Where the
   * answer is present, the report is built right away, as for every other event, and
   * {@link #prefilledWorkflowDetails} is asked for each workflow in the same transaction. So a
   * half which answers here also promises that <code>prefilledWorkflowDetails</code> needs no
   * such read for these workflows.
   * <p>
   * Where the answer is empty, the extension writes an entry which carries no report. When that
   * entry is dispatched, it calls {@link #workflowsOfAggregate} and
   * <code>prefilledWorkflowDetails</code>, and the application's details provider runs in the
   * transaction of the dispatch. An empty answer of either is read as "not written yet", and the
   * entry is dispatched again a little later, for up to ten minutes. After that the entry is
   * blocked and waits for an operator. An exception travels on to the outbox, which tries again
   * with its own backoff.
   * <p>
   * The default answers what {@link #workflowsOfAggregate} answers. That is right for an engine
   * which answers inside the caller's transaction, and for a half which keeps what its own node
   * was served.
   *
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The primary BPMN process of the aggregate
   * @param workflowAggregateId The aggregate's id, serialized
   * @return The workflows, or {@link Optional#empty()} where this half needs a read which may not
   *         be possible yet. A present but empty list is silence, as at
   *         {@link #workflowsOfAggregate}
   */
  default Optional<List<WorkflowReference>> workflowsOfAggregateRightAway(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId) {

    return Optional.of(workflowsOfAggregate(workflowModuleId, bpmnProcessId, workflowAggregateId));

  }

  /**
   * Whether this half can build the report of a changed user task in the application's
   * transaction.
   * <p>
   * <code>BusinessCockpitService.aggregateChanged(aggregate, userTaskIds)</code> asks this
   * first. Where the answer is <code>true</code>, it asks {@link #userTasksOfAggregate} and
   * {@link #prefilledUserTaskDetails} in the application's transaction and builds the reports
   * right away, as for every other event.
   * <p>
   * Where the answer is <code>false</code>, the extension asks this half nothing in the
   * application's transaction. It takes the open user tasks from what VanillaBP wrote down when
   * it delivered them, and it writes an entry without a report for each of them. When such an
   * entry is dispatched, the extension calls {@link #prefilledUserTaskDetails}, and the
   * application's details provider runs in the transaction of the dispatch. A task VanillaBP
   * wrote nothing down about is looked up there with {@link #userTaskOfAggregate}, or with
   * {@link #userTasksOfAggregate} where the application named no task. An empty answer about a
   * task is read as "not written yet", and the entry is dispatched again a little later, for up
   * to ten minutes. After that the entry is blocked and waits for an operator. Only the search
   * for every task of an aggregate takes an empty answer as it is, because an aggregate without
   * an open task is nothing unusual.
   * <p>
   * The default answers <code>true</code>. That is right for an engine which answers inside the
   * caller's transaction, and for a half which keeps what its own node was served. A half whose
   * engine copies the fields of a task into a separate store, a little after the fact, answers
   * <code>false</code>. That store may not hold a task created a moment ago, or any task while
   * the copying stands still.
   *
   * @return Whether the report of a changed user task can be built in the application's
   *         transaction
   */
  default boolean reportsAChangedUserTaskRightAway() {

    return true;

  }

  /**
   * The user tasks of one workflow aggregate this BPMS holds, which is what
   * <code>BusinessCockpitService.aggregateChanged(aggregate, userTaskIds)</code> reports a
   * change of.
   *
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The primary BPMN process of the aggregate
   * @param workflowAggregateId The aggregate's id, serialized
   * @param userTaskIds The ids the caller named, or empty for every active task of the
   *          aggregate
   * @return The tasks, empty where the BPMS names none of them. A task missing from the answer
   *         is a task this BPMS says nothing about, which is not a task which ended
   */
  List<UserTaskReference> userTasksOfAggregate(
      String workflowModuleId,
      String bpmnProcessId,
      String workflowAggregateId,
      List<String> userTaskIds);

  /**
   * One user task of one workflow aggregate, asked for while an entry of the outbox is dispatched.
   * An entry whose BPMS names no task yet comes back, so the same question may come again for up to
   * ten minutes. A question of the application itself comes through
   * {@link #userTaskTheApplicationAsksFor}. The task is answered only where it really belongs to this
   * aggregate, so that an application cannot read another case's task by guessing an id.
   *
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The primary BPMN process of the aggregate
   * @param workflowAggregateId The aggregate's id, serialized
   * @param userTaskId The task's id
   * @return The task, or empty where this BPMS says nothing about it. That covers a task which
   *         belongs to another case, a task which ended, and a task the BPMS has not published
   *         yet. A half says at DEBUG which readings there are, because the caller cannot tell
   *         them apart. The extension says at ERROR when it stops asking
   */
  Optional<UserTaskReference> userTaskOfAggregate(
      String workflowModuleId,
      String bpmnProcessId,
      String workflowAggregateId,
      String userTaskId);

  /**
   * {@link #userTaskOfAggregate} for a question the application itself asks, with
   * <code>BusinessCockpitService.getUserTask</code>. The extension asks the other method while an entry
   * of the outbox waits for its BPMS, and then it asks again and again. This one is asked once, and
   * nobody but the application hears the answer. So a half whose BPMS may be behind warns here and names
   * all readings of an empty answer, and stays at DEBUG there.
   * <p>
   * The default makes no difference between the two.
   *
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The primary BPMN process of the aggregate
   * @param workflowAggregateId The aggregate's id, serialized
   * @param userTaskId The task's id
   * @return The task, or empty where this BPMS says nothing about it
   */
  default Optional<UserTaskReference> userTaskTheApplicationAsksFor(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId,
      final String userTaskId) {

    return userTaskOfAggregate(workflowModuleId, bpmnProcessId, workflowAggregateId, userTaskId);

  }

  /**
   * Whether the BPMS may still roll back the end of a workflow after this half reported it.
   * <p>
   * The extension tells VanillaBP each end a half reports, and VanillaBP then never asks the BPMS
   * whether that workflow still runs. That is only right for an end which stays. An engine which runs
   * in the application but commits on its own may roll its step back after the report, and then the
   * workflow runs on. A half of such an engine answers <code>true</code>. VanillaBP is not told the end
   * then, and asks the BPMS once the row about the start of the workflow gets old.
   * <p>
   * {@link EventTransaction#NEW} does not say this. A remote engine uses it as well, and what it reports
   * has happened for good.
   * <p>
   * The default answers <code>false</code>. That is right for a remote engine, and for an engine which
   * ends the workflow in the transaction the end is written in.
   *
   * @return Whether a reported end may still be rolled back
   */
  default boolean aReportedEndMayBeRolledBack() {

    return false;

  }

  /**
   * Whether the workflow of an aggregate is gone from this BPMS for good, for example because the
   * BPMS removed the history of ended workflows.
   * <p>
   * The extension asks this while it resolves a changed aggregate and the half answered nothing
   * about its workflow, once the change is two seconds old. If the answer is present, the entry ends without a
   * report, and the log says why. If it is empty, everything stays as it is: the extension tries
   * again for a while, and then the entry is blocked.
   * <p>
   * A half answers only if it is sure that the workflow existed. A changed aggregate which never had
   * a workflow has to block, because somebody has to look at it.
   * <p>
   * The default cannot tell.
   *
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The primary BPMN process of the aggregate
   * @param workflowAggregateId The aggregate's id, serialized
   * @param theWaitIsOver Whether this is the last question before the entry is blocked. The BPMS has
   *          answered nothing for ten minutes then
   * @return Why the workflow is gone, as a sentence for the log without a full stop. Empty where the
   *         half cannot tell
   */
  default Optional<String> whyTheWorkflowIsGone(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId,
      final boolean theWaitIsOver) {

    return Optional.empty();

  }

  /**
   * Whether a user task is gone from this BPMS for good. It is the counterpart of
   * {@link #whyTheWorkflowIsGone} for a changed user task, and the default cannot tell either.
   *
   * @param userTask The task as the entry names it. Only the adapter, the workflow module, the BPMN
   *          process, the aggregate and the id of the task are always there
   * @return Why the task is gone, as a sentence for the log without a full stop. Empty where the half
   *         cannot tell
   */
  default Optional<String> whyTheUserTaskIsGone(
      final UserTaskReference userTask) {

    return Optional.empty();

  }

}
