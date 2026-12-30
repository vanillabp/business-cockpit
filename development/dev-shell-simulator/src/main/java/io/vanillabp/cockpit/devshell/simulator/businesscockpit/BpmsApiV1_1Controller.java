package io.vanillabp.cockpit.devshell.simulator.businesscockpit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.vanillabp.cockpit.bpms.api.v1_1.BpmsApi;
import io.vanillabp.cockpit.bpms.api.v1_1.HistoryEntryAddedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.RegisterWorkflowModuleEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.UserTaskActivatedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.UserTaskCancelledEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.UserTaskCompletedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.UserTaskCreatedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.UserTaskSuspendedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.UserTaskUpdatedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.WorkflowActivatedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.WorkflowCancelledEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.WorkflowCompletedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.WorkflowCreatedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.WorkflowSuspendedEvent;
import io.vanillabp.cockpit.bpms.api.v1_1.WorkflowUpdatedEvent;

/**
 * REST controller for the BPMS API.
 * Allows the creation and updating of UserTasks.
 * (See BpmsApi interface for more details about each overridden method)
 */
@RestController
@RequestMapping("/bpms/api/v1_1")
public class BpmsApiV1_1Controller implements BpmsApi {

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  @Autowired
  private TaskService taskService;

  @Autowired
  private WorkflowService workflowService;

  @Autowired
  private WorkflowModuleService workflowModuleService;

  @Autowired
  private OfficialApiMapper mapper;

  @Autowired
  private MadeUpHistory history;

  /**
   * Creates the controller. Spring creates it, nobody else does.
   */
  public BpmsApiV1_1Controller() {
  }

  /**
   * Register a workflow-module or update the registration
   *
   * @param workflowModuleId    (required)
   * @param event (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> registerWorkflowModule(
      final String workflowModuleId,
      final RegisterWorkflowModuleEvent event) {

    log.info("Registering workflow module v1.1: {}", event);

    final var workflowModule = mapper.toModel(event, workflowModuleId);
    workflowModuleService.registerWorkflowModule(workflowModuleId, workflowModule);

    return ResponseEntity.ok().build();

  }

  /**
   * Stores the user task a creation report describes.
   *
   * @param event (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> userTaskCreatedEvent(
      final UserTaskCreatedEvent event) {

    log.info("Received UserTaskCreatedEvent v1.1: {}", event);

    final var userTask = mapper.toModel(event);

    // Store the task in the TaskService
    taskService.createTask(event.getUserTaskId(), userTask);

    return ResponseEntity.ok().build();

  }

  /**
   * Ends the user task of a cancellation report.
   *
   * @param userTaskId (required)
   * @param event      (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> userTaskCancelledEvent(
      final String userTaskId,
      final UserTaskCancelledEvent event) {

    log.info("Received UserTaskCancelledEvent v1.1: {}", event);

    if (event == null) {
      throw new IllegalArgumentException("Event cannot be null!");
    }

    taskService.cancelTask(userTaskId, userTask -> {
      mapper.ontoModel(userTask, event);
      startsWhereTheEndCreatesIt(userTask, event.getCreatedAt(), event.getTimestamp());
    });

    return ResponseEntity.ok().build();

  }

  /**
   * Ends the user task of a completion report.
   *
   * @param userTaskId (required)
   * @param event      (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> userTaskCompletedEvent(
      final String userTaskId,
      final UserTaskCompletedEvent event) {

    log.info("Received UserTaskCompletedEvent v1.1: {}", event);

    if (event == null) {
      throw new IllegalArgumentException("Event cannot be null!");
    }

    taskService.completeTask(userTaskId, userTask -> {
      mapper.ontoModel(userTask, event);
      startsWhereTheEndCreatesIt(userTask, event.getCreatedAt(), event.getTimestamp());
    });

    return ResponseEntity.ok().build();

  }

  /**
   * Changes the stored user task the way an update report says.
   *
   * @param userTaskId (required)
   * @param event      (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> userTaskUpdatedEvent(
      final String userTaskId,
      final UserTaskUpdatedEvent event) {

    log.info("Received UserTaskUpdatedEvent v1.1: {}", event);

    if (event == null) {
      throw new IllegalArgumentException("Event cannot be null!");
    }

    taskService.updateTask(userTaskId, userTask -> mapper.ontoModel(userTask, event));

    return ResponseEntity.ok().build();

  }


  /**
   * Stores the workflow a creation report describes.
   *
   * @param event (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> workflowCreatedEvent(
      final WorkflowCreatedEvent event) {

    log.info("Received WorkflowCreatedEvent v1.1: {}", event);

    if (event == null) {
      throw new IllegalArgumentException("Event cannot be null!");
    }

    final var workflow = mapper.toModel(event);
    workflowService.createWorkflow(event.getWorkflowId(), workflow);

    return ResponseEntity.ok().build();

  }

  /**
   * Ends the workflow of a cancellation report.
   *
   * @param workflowId The unique key of the workflow (required)
   * @param event      (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> workflowCancelledEvent(
      final String workflowId,
      final WorkflowCancelledEvent event) {

    log.info("Received WorkflowCancelledEvent v1.1: {}", event);

    if (event == null) {
      throw new IllegalArgumentException("Event cannot be null!");
    }

    workflowService.cancelWorkflow(workflowId, workflow -> mapper.ontoModel(workflow, event));

    return ResponseEntity.ok().build();

  }

  /**
   * Changes the stored workflow the way an update report says.
   *
   * @param workflowId The unique key of the workflow (required)
   * @param event      (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> workflowUpdatedEvent(
      final String workflowId,
      final WorkflowUpdatedEvent event) {

    log.info("Received WorkflowUpdatedEvent v1.1: {}", event);

    if (event == null) {
      throw new IllegalArgumentException("Event cannot be null!");
    }

    workflowService.updateWorkflow(workflowId, workflow -> mapper.ontoModel(workflow, event));

    return ResponseEntity.ok().build();

  }

  /**
   * Ends the workflow of a completion report.
   *
   * @param workflowId The unique key of the workflow (required)
   * @param event      (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> workflowCompletedEvent(
      final String workflowId,
      final WorkflowCompletedEvent event) {

    log.info("Received WorkflowCompletedEvent v1.1: {}", event);

    if (event == null) {
      throw new IllegalArgumentException("Event cannot be null!");
    }

    workflowService.completeWorkflow(workflowId, workflow -> mapper.ontoModel(workflow, event));

    return ResponseEntity.ok().build();

  }

  /**
   * Marks the user task as suspended. The simulator keeps the latest report as it comes.
   *
   * @param userTaskId (required)
   * @param event (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> userTaskSuspendedEvent(
      final String userTaskId,
      final UserTaskSuspendedEvent event) {

    log.info("Received UserTaskSuspendedEvent v1.1: {}", event);
    taskService.changeSuspension(userTaskId, event.getTimestamp(), event.getInitiator());
    return ResponseEntity.ok().build();

  }

  /**
   * Removes the mark of a suspension from the user task.
   *
   * @param userTaskId (required)
   * @param event (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> userTaskActivatedEvent(
      final String userTaskId,
      final UserTaskActivatedEvent event) {

    log.info("Received UserTaskActivatedEvent v1.1: {}", event);
    taskService.changeSuspension(userTaskId, null, event.getInitiator());
    return ResponseEntity.ok().build();

  }

  /**
   * Marks the workflow as suspended. The simulator keeps the latest report as it comes.
   *
   * @param workflowId (required)
   * @param event (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> workflowSuspendedEvent(
      final String workflowId,
      final WorkflowSuspendedEvent event) {

    log.info("Received WorkflowSuspendedEvent v1.1: {}", event);
    workflowService.changeSuspension(workflowId, event.getTimestamp(), event.getInitiator());
    return ResponseEntity.ok().build();

  }

  /**
   * Removes the mark of a suspension from the workflow.
   *
   * @param workflowId (required)
   * @param event (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> workflowActivatedEvent(
      final String workflowId,
      final WorkflowActivatedEvent event) {

    log.info("Received WorkflowActivatedEvent v1.1: {}", event);
    workflowService.changeSuspension(workflowId, null, event.getInitiator());
    return ResponseEntity.ok().build();

  }

  /**
   * Keeps an entry a workflow module adds to the history of a user task. The log names the entry and
   * not its texts, because the cockpit does not log them either.
   *
   * @param userTaskId (required)
   * @param event (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> userTaskHistoryEntryAddedEvent(
      final String userTaskId,
      final HistoryEntryAddedEvent event) {

    log.info("Received an entry for the history of user task {} v1.1: {}", userTaskId, event.getId());
    history.add(event);
    return ResponseEntity.ok().build();

  }

  /**
   * Keeps an entry a workflow module adds to the history of a workflow.
   *
   * @param workflowId (required)
   * @param event (required)
   * @return Returns the fitting response code.
   */
  @Override
  public ResponseEntity<Void> workflowHistoryEntryAddedEvent(
      final String workflowId,
      final HistoryEntryAddedEvent event) {

    log.info("Received an entry for the history of workflow {} v1.1: {}", workflowId, event.getId());
    history.add(event);
    return ResponseEntity.ok().build();

  }

  /**
   * Gives a user task which an end creates its start, the way the cockpit does: the start the end
   * reports, or else the time of the end. A stored task keeps its start.
   */
  private static void startsWhereTheEndCreatesIt(
      final io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.UserTask userTask,
      final java.time.OffsetDateTime reportedStart,
      final java.time.OffsetDateTime endedAt) {

    if (userTask.getCreatedAt() == null) {
      userTask.setCreatedAt(reportedStart != null ? reportedStart : endedAt);
    }

  }

}
