package io.vanillabp.cockpit.extension.spi.observability;

import io.vanillabp.cockpit.extension.outbox.BusinessCockpitOperations;
import io.vanillabp.cockpit.extension.spi.UserTaskReference;
import io.vanillabp.cockpit.extension.spi.WorkflowReference;
import io.vanillabp.integration.spi.observability.LogContext;

/**
 * Opens the logging context of a report, from the reference the report is addressed by. The neutral
 * half opens it around everything it does with one report. A BPMS half opens it as well, around the
 * event it received. Then the lines it writes before and after it reports name the same workflow:
 *
 * <pre>
 * try (var logContext = ReportLogContext.of(userTask)) {
 *   DebugTrail.step(BpmsStep.RECEIVED_FROM_BPMS, "task listener event '{}'", eventName);
 *   publisher.publishUserTaskEvent(userTask, kind, eventId, timestamp, transaction);
 *   DebugTrail.step(BpmsStep.HANDED_BACK_TO_BPMS, "the listener returns");
 * }
 * </pre>
 * <p>
 * The action is the name of the outbox operation. VanillaBP uses the same name while it dispatches
 * the entry, so one search finds the event and the dispatch.
 */
public final class ReportLogContext {

  private ReportLogContext() {
  }

  /**
   * The logging context of a report about a user task.
   *
   * @param userTask The user task the report is about
   * @return The logging context, to be closed when the event is dealt with
   */
  public static LogContext of(
      final UserTaskReference userTask) {

    return LogContext
        .open(
            BusinessCockpitOperations.PUBLISH_USER_TASK_EVENT,
            userTask.workflowModuleId(),
            userTask.bpmnProcessId(),
            userTask.workflowAggregateId())
        .with(LogContext.ADAPTER, userTask.adapterId())
        .with(LogContext.WORKFLOW_ID, userTask.workflowId())
        .with(LogContext.TASK_DEFINITION, userTask.taskDefinition())
        .with(LogContext.TASK_ID, userTask.userTaskId());

  }

  /**
   * The logging context of a report about a workflow.
   *
   * @param workflow The workflow the report is about
   * @return The logging context, to be closed when the event is dealt with
   */
  public static LogContext of(
      final WorkflowReference workflow) {

    return LogContext
        .open(
            BusinessCockpitOperations.PUBLISH_WORKFLOW_EVENT,
            workflow.workflowModuleId(),
            workflow.bpmnProcessId(),
            workflow.workflowAggregateId())
        .with(LogContext.ADAPTER, workflow.adapterId())
        .with(LogContext.WORKFLOW_ID, workflow.workflowId());

  }

}
