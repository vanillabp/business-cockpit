package io.vanillabp.cockpit.bpms.api.v1_1;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.vanillabp.cockpit.bpms.AnswerToAReport;
import io.vanillabp.cockpit.bpms.BpmsApiAuthority;
import io.vanillabp.cockpit.bpms.PathAndBody;
import io.vanillabp.cockpit.exceptions.BcInvalidRequestException;
import io.vanillabp.cockpit.history.HistoryService;
import io.vanillabp.cockpit.history.model.HistoryActor;
import io.vanillabp.cockpit.tasklist.UserTaskService;
import io.vanillabp.cockpit.tasklist.model.UserTaskEndReason;
import io.vanillabp.cockpit.workflowlist.WorkflowlistService;
import io.vanillabp.cockpit.workflowlist.model.WorkflowEndReason;
import io.vanillabp.cockpit.workflowmodules.WhatARegistrationMustSay;
import io.vanillabp.cockpit.workflowmodules.WorkflowModuleService;
import jakarta.validation.Valid;

/**
 * Takes the reports of the BPMS adapters by REST, in version 1.1 of the BPMS API. It checks each
 * report, hands it to the services which store it and tells the sender whether to send it again.
 */
@RestController("bpmsApiControllerV1_1")
@RequestMapping(path = BpmsApiController.BPMS_API_URL_PREFIX)
@Secured(BpmsApiAuthority.BPMS_API_AUTHORITY)
public class BpmsApiController implements BpmsApi {

  /**
   * The path all endpoints of version 1.1 of the BPMS API start with.
   */
  public static final String BPMS_API_URL_PREFIX = "/bpms/api/v1_1";

  @Autowired
  private HistoryService historyService;

  @Autowired
  private UserTaskMapper userTaskMapper;

  @Autowired
  private WorkflowMapper workflowMapper;

  @Autowired
  private UserTaskService userTaskService;

  @Autowired
  private WorkflowlistService workflowlistService;

  @Autowired
  private WorkflowModuleService workflowModuleService;

  /**
   * Creates the controller. Spring creates it and fills its fields.
   */
  public BpmsApiController() {
  }

  @Override
  public ResponseEntity<Void> userTaskCreatedEvent(
      final @Valid UserTaskCreatedEvent userTaskCreatedEvent) {

    return AnswerToAReport.afterStoring(
        userTaskService.reportCreatedUserTask(
            userTaskCreatedEvent.getUserTaskId(),
            userTaskCreatedEvent.getTimestamp(),
            () -> userTaskMapper.toNewTask(userTaskCreatedEvent)));

  }

  @Override
  public ResponseEntity<Void> userTaskUpdatedEvent(
      final String userTaskId,
      final @Valid UserTaskUpdatedEvent userTaskUpdatedEvent) {

    if (!PathAndBody.nameTheSameRecord("user task", userTaskId, userTaskUpdatedEvent.getUserTaskId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        userTaskService.reportChangedUserTask(
            userTaskId,
            userTaskUpdatedEvent.getTimestamp(),
            () -> userTaskMapper.toNewTask(userTaskUpdatedEvent),
            task -> userTaskMapper.toUpdatedTask(userTaskUpdatedEvent, task)));

  }

  @Override
  public ResponseEntity<Void> userTaskCompletedEvent(
      final String userTaskId,
      final @Valid UserTaskCompletedEvent userTaskCompletedEvent) {

    if (!PathAndBody.nameTheSameRecord("user task", userTaskId, userTaskCompletedEvent.getUserTaskId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        userTaskService.reportEndedUserTask(
            userTaskId,
            userTaskCompletedEvent.getTimestamp(),
            UserTaskEndReason.COMPLETED,
            userTaskCompletedEvent.getCreatedAt(),
            task -> {
              // an end carries the same fields as a change. So the list of finished
              // work shows what the task was finished with, not what the last change
              // happened to say
              userTaskMapper.toEndedTask(userTaskCompletedEvent, task);
              // keep who completed the task. The notification poller reads it to tell
              // a completion by somebody else from one the user did themselves. It
              // has to be the initiator and not updatedBy, because
              // UpdateInformationEventListener overwrites updatedBy on every save
              task.setInitiator(userTaskCompletedEvent.getInitiator());
            }));

  }

  @Override
  public ResponseEntity<Void> userTaskCancelledEvent(
      final String userTaskId,
      final @Valid UserTaskCancelledEvent userTaskCancelledEvent) {

    if (!PathAndBody.nameTheSameRecord("user task", userTaskId, userTaskCancelledEvent.getUserTaskId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        userTaskService.reportEndedUserTask(
            userTaskId,
            userTaskCancelledEvent.getTimestamp(),
            UserTaskEndReason.CANCELLED,
            userTaskCancelledEvent.getCreatedAt(),
            task -> {
              // see userTaskCompletedEvent
              userTaskMapper.toEndedTask(userTaskCancelledEvent, task);
              task.setInitiator(userTaskCancelledEvent.getInitiator());
            }));

  }

  @Override
  public ResponseEntity<Void> workflowCreatedEvent(
      final @Valid io.vanillabp.cockpit.bpms.api.v1_1.WorkflowCreatedEvent workflowCreatedEvent) {

    return AnswerToAReport.afterStoring(
        workflowlistService.reportCreatedWorkflow(
            workflowCreatedEvent.getWorkflowId(),
            workflowCreatedEvent.getTimestamp(),
            () -> workflowMapper.toNewWorkflow(workflowCreatedEvent)));

  }

  @Override
  public ResponseEntity<Void> workflowCancelledEvent(
      final String workflowId,
      final WorkflowCancelledEvent workflowCancelledEvent) {

    if (!PathAndBody.nameTheSameRecord("workflow", workflowId, workflowCancelledEvent.getWorkflowId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        workflowlistService.reportEndedWorkflow(
            workflowId,
            workflowCancelledEvent.getTimestamp(),
            WorkflowEndReason.CANCELLED,
            workflowCancelledEvent.getCreatedAt(),
            workflow -> workflowMapper.toEndedWorkflow(workflowCancelledEvent, workflow)));

  }

  @Override
  public ResponseEntity<Void> workflowCompletedEvent(
      final String workflowId,
      final WorkflowCompletedEvent workflowCompletedEvent) {

    if (!PathAndBody.nameTheSameRecord("workflow", workflowId, workflowCompletedEvent.getWorkflowId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        workflowlistService.reportEndedWorkflow(
            workflowId,
            workflowCompletedEvent.getTimestamp(),
            WorkflowEndReason.COMPLETED,
            workflowCompletedEvent.getCreatedAt(),
            // see userTaskCompletedEvent: an end says what the case ended with
            workflow -> workflowMapper.toEndedWorkflow(workflowCompletedEvent, workflow)));

  }


  @Override
  public ResponseEntity<Void> workflowUpdatedEvent(
      final String workflowId,
      final WorkflowUpdatedEvent workflowUpdatedEvent) {

    if (!PathAndBody.nameTheSameRecord("workflow", workflowId, workflowUpdatedEvent.getWorkflowId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        workflowlistService.reportChangedWorkflow(
            workflowId,
            workflowUpdatedEvent.getTimestamp(),
            () -> workflowMapper.toNewWorkflow(workflowUpdatedEvent),
            workflow -> workflowMapper.toUpdatedWorkflow(workflowUpdatedEvent, workflow)));

  }

  /**
   * The process instance of the task was suspended. The task stays in every list, marked with the
   * moment of the suspension. The report names only that moment and a person, so a task the cockpit
   * does not hold is not created by it.
   */
  @Override
  public ResponseEntity<Void> userTaskSuspendedEvent(
      final String userTaskId,
      final @Valid UserTaskSuspendedEvent userTaskSuspendedEvent) {

    if (!PathAndBody.nameTheSameRecord("user task", userTaskId, userTaskSuspendedEvent.getUserTaskId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        userTaskService.reportSuspendedUserTask(
            userTaskId,
            userTaskSuspendedEvent.getTimestamp(),
            userTaskSuspendedEvent.getInitiator()));

  }

  /** @see #userTaskSuspendedEvent(String, UserTaskSuspendedEvent) */
  @Override
  public ResponseEntity<Void> userTaskActivatedEvent(
      final String userTaskId,
      final @Valid UserTaskActivatedEvent userTaskActivatedEvent) {

    if (!PathAndBody.nameTheSameRecord("user task", userTaskId, userTaskActivatedEvent.getUserTaskId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        userTaskService.reportActivatedUserTask(
            userTaskId,
            userTaskActivatedEvent.getTimestamp(),
            userTaskActivatedEvent.getInitiator()));

  }

  /**
   * The process instance which is the workflow was suspended. The case stays in every list, marked
   * with the moment of the suspension. The report names only that moment and a person, so a case
   * the cockpit does not hold is not created by it.
   */
  @Override
  public ResponseEntity<Void> workflowSuspendedEvent(
      final String workflowId,
      final @Valid WorkflowSuspendedEvent workflowSuspendedEvent) {

    if (!PathAndBody.nameTheSameRecord("workflow", workflowId, workflowSuspendedEvent.getWorkflowId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        workflowlistService.reportSuspendedWorkflow(
            workflowId,
            workflowSuspendedEvent.getTimestamp(),
            workflowSuspendedEvent.getInitiator()));

  }

  /** @see #workflowSuspendedEvent(String, WorkflowSuspendedEvent) */
  @Override
  public ResponseEntity<Void> workflowActivatedEvent(
      final String workflowId,
      final @Valid WorkflowActivatedEvent workflowActivatedEvent) {

    if (!PathAndBody.nameTheSameRecord("workflow", workflowId, workflowActivatedEvent.getWorkflowId())) {
      return AnswerToAReport.refused();
    }
    return AnswerToAReport.afterStoring(
        workflowlistService.reportActivatedWorkflow(
            workflowId,
            workflowActivatedEvent.getTimestamp(),
            workflowActivatedEvent.getInitiator()));

  }

  @Override
  public ResponseEntity<Void> registerWorkflowModule(
      final String id,
      final RegisterWorkflowModuleEvent registerWorkflowModuleEvent) {

    workflowModuleService.registerOrUpdateWorkflowModule(
        id,
        registerWorkflowModuleEvent.getUri(),
        registerWorkflowModuleEvent.getTaskProviderApiUriPath(),
        registerWorkflowModuleEvent.getWorkflowProviderApiUriPath(),
        registerWorkflowModuleEvent.getAccessibleToGroups(),
        WhatARegistrationMustSay.groupHierarchyOf(
            registerWorkflowModuleEvent.getGroupHierarchy(),
            GroupHierarchy::getGroup,
            GroupHierarchy::getTargets));

    return ResponseEntity.ok().build();

  }

  /**
   * A workflow module adds an entry of its own to the history of a user task. It changes nothing
   * else, and the cockpit need not know the task yet.
   */
  @Override
  public ResponseEntity<Void> userTaskHistoryEntryAddedEvent(
      final String userTaskId,
      final @Valid HistoryEntryAddedEvent historyEntryAddedEvent) {

    if (!PathAndBody.nameTheSameRecord("user task", userTaskId, historyEntryAddedEvent.getUserTaskId())) {
      return AnswerToAReport.refused();
    }
    return historyEntryAdded(historyEntryAddedEvent);

  }

  /** @see #userTaskHistoryEntryAddedEvent(String, HistoryEntryAddedEvent) */
  @Override
  public ResponseEntity<Void> workflowHistoryEntryAddedEvent(
      final String workflowId,
      final @Valid HistoryEntryAddedEvent historyEntryAddedEvent) {

    if (!PathAndBody.nameTheSameRecord("workflow", workflowId, historyEntryAddedEvent.getWorkflowId())) {
      return AnswerToAReport.refused();
    }
    if (historyEntryAddedEvent.getUserTaskId() != null) {
      throw new BcInvalidRequestException(
          "'userTaskId' is set, and an entry about a user task has a path of its own");
    }
    return historyEntryAdded(historyEntryAddedEvent);

  }

  private ResponseEntity<Void> historyEntryAdded(
      final HistoryEntryAddedEvent event) {

    return AnswerToAReport.afterStoring(
        historyService.add(
            event.getId(),
            event.getUserTaskId(),
            event.getWorkflowId(),
            HistoryActor.workflowModule(event.getWorkflowModuleId(), event.getInitiator()),
            event.getTimestamp(),
            event.getTexts()));

  }

}
