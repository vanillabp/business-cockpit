package io.vanillabp.cockpit.devshell.simulator.businesscockpit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;

import io.vanillabp.cockpit.bpms.api.v1_1.HistoryEntryAddedEvent;
import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.UserTask;
import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.UserTaskRepository;
import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.Workflow;
import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.WorkflowRepository;
import io.vanillabp.cockpit.gui.api.v1.EndReason;
import io.vanillabp.cockpit.gui.api.v1.History;
import io.vanillabp.cockpit.gui.api.v1.HistoryActorKind;
import io.vanillabp.cockpit.gui.api.v1.HistoryEntity;
import io.vanillabp.cockpit.gui.api.v1.HistoryEntry;
import io.vanillabp.cockpit.gui.api.v1.HistoryEvent;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The simulator answers the two paths of the history with made-up entries, so a user interface has
 * something to show on a developer's machine. The controllers are called directly, past the login.
 */
@ExtendWith(SuppressOutputExtension.class)
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:a-made-up-history", "dev-shell-simulator.users[0].id=john", "dev-shell-simulator.users[1].id=jane"
})
class TheSimulatorAnswersAHistoryTest {

  private static final OffsetDateTime STARTED_AT = OffsetDateTime.parse("2026-12-01T08:00:00Z");

  @Autowired
  private BpmsApiV1_1Controller bpmsApi;

  @Autowired
  private OfficialApiTaskController tasks;

  @Autowired
  private OfficialApiWorkflowController workflows;

  @Autowired
  private UserTaskRepository userTaskRepository;

  @Autowired
  private WorkflowRepository workflowRepository;

  @BeforeEach
  void aWorkflowWithAnEndedAndAnOpenTask() {

    userTaskRepository.deleteAll();
    workflowRepository.deleteAll();

    final var workflow = new Workflow();
    workflow.setId("ride-1");
    workflow.setWorkflowModuleId("taxi-ride");
    workflow.setCreatedAt(STARTED_AT);
    workflow.setTitle(Map.of("en", "A ride"));
    workflow.setNote("The note of the workflow");
    workflowRepository.save(workflow);

    final var ended = aTask("task-1");
    ended.setEndedAt(STARTED_AT.plusMinutes(5));
    ended.setEndReason(EndReason.COMPLETED);
    ended.setSuspendedAt(STARTED_AT.plusMinutes(2));
    userTaskRepository.save(ended);
    userTaskRepository.save(aTask("task-2"));

  }

  private static UserTask aTask(
      final String id) {

    final var task = new UserTask();
    task.setId(id);
    task.setWorkflowId("ride-1");
    task.setWorkflowModuleId("taxi-ride");
    task.setCreatedAt(STARTED_AT);
    task.setTitle(Map.of("en", "Assign a driver", "de", "Fahrer zuteilen"));
    return task;

  }

  @Test
  void aTaskHasAnEntryOfNearlyEveryKind() {

    final var history = tasks.getUserTaskHistory("task-1", 0, 100).getBody();

    assertThat(history.getEntries())
        .extracting(HistoryEntry::getWhat)
        .contains(
            HistoryEvent.CREATED, HistoryEvent.CHANGED, HistoryEvent.ASSIGNED, HistoryEvent.UNASSIGNED,
            HistoryEvent.CLAIMED, HistoryEvent.UNCLAIMED, HistoryEvent.FOLLOW_UP_DATE_SET, HistoryEvent.NOTE_SET,
            HistoryEvent.SUSPENDED, HistoryEvent.ENDED);
    assertThat(history.getEntries())
        .extracting(HistoryEntry::getAt)
        .isSortedAccordingTo(java.util.Comparator.reverseOrder())
        .allSatisfy(at -> assertThat(at).isBetween(STARTED_AT, STARTED_AT.plusMinutes(5)));
    assertThat(history.getEntries().getFirst().getWhat()).as("nothing comes after the end").isEqualTo(
        HistoryEvent.ENDED);
    assertThat(history.getEntries().getLast().getChanges())
        .extracting(change -> change.getField()
            + "="
            + change.getAfter())
        .containsExactly("title.de=Fahrer zuteilen", "title.en=Assign a driver");
    assertThat(history.getEntries())
        .filteredOn(entry -> entry.getBy().getKind() == HistoryActorKind.USER)
        .extracting(entry -> entry.getBy().getId())
        .as("the users the simulator is configured with")
        .containsOnly("john", "jane");

  }

  @Test
  void aWorkflowHasTheEntriesOfItsTasksUnlessTheyAreNotWanted() {

    final var withTasks = workflows.getWorkflowHistory("ride-1", true, 0, 100).getBody();
    final var alone = workflows.getWorkflowHistory("ride-1", false, 0, 100).getBody();

    assertThat(withTasks.getEntries().stream().map(HistoryEntry::getEntityId).collect(Collectors.toSet()))
        .containsExactlyInAnyOrder("ride-1", "task-1", "task-2");
    assertThat(alone.getEntries()).extracting(HistoryEntry::getEntity).containsOnly(HistoryEntity.WORKFLOW);
    assertThat(alone.getEntries())
        .filteredOn(entry -> entry.getWhat() == HistoryEvent.NOTE_SET)
        .allSatisfy(entry -> assertThat(entry.getChanges().getFirst().getAfter())
            .isEqualTo("The note of the workflow"));

  }

  @Test
  void theEntriesComeInPages() {

    final var all = tasks.getUserTaskHistory("task-2", 0, 100).getBody().getEntries();
    final var second = tasks.getUserTaskHistory("task-2", 1, 4).getBody();

    assertThat(second.getEntries()).isEqualTo(all.subList(4, 8));
    assertThat(second.getPage().getTotalElements()).isEqualTo(all.size());
    assertThat(second.getPage().getTotalPages()).isEqualTo(3);
    assertThat(tasks.getUserTaskHistory("task-2", 0, 0).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(workflows.getWorkflowHistory("ride-1", true, -1, 10).getStatusCode()).isEqualTo(
        HttpStatus.BAD_REQUEST);

  }

  /** What a developer's own application wrote is there as it is, among the made-up entries. */
  @Test
  void whatAWorkflowModuleAddedIsShownOnce() {

    final var ofTheTask = anEntry("entry-1").userTaskId("task-2");
    bpmsApi.userTaskHistoryEntryAddedEvent("task-2", ofTheTask);
    bpmsApi.userTaskHistoryEntryAddedEvent("task-2", ofTheTask);
    bpmsApi.workflowHistoryEntryAddedEvent("ride-1", anEntry("entry-2"));

    assertThat(addedEntries(tasks.getUserTaskHistory("task-2", 0, 100).getBody()))
        .extracting(entry -> entry.getTexts().get("en"))
        .containsExactly("Credit check done");
    assertThat(addedEntries(tasks.getUserTaskHistory("task-1", 0, 100).getBody())).isEmpty();
    assertThat(addedEntries(workflows.getWorkflowHistory("ride-1", true, 0, 100).getBody()))
        .extracting(HistoryEntry::getEntityId)
        .containsExactlyInAnyOrder("ride-1", "task-2");
    assertThat(addedEntries(workflows.getWorkflowHistory("ride-1", false, 0, 100).getBody()))
        .extracting(HistoryEntry::getEntityId)
        .containsExactly("ride-1");

  }

  private static HistoryEntryAddedEvent anEntry(
      final String id) {

    return new HistoryEntryAddedEvent()
        .id(id)
        .workflowModuleId("taxi-ride")
        .workflowId("ride-1")
        .timestamp(STARTED_AT.plusHours(1))
        .texts(Map.of("en", "Credit check done"));

  }

  private static List<HistoryEntry> addedEntries(
      final History history) {

    return history
        .getEntries()
        .stream()
        .filter(entry -> entry.getWhat() == HistoryEvent.ADDED_BY_THE_WORKFLOW_MODULE)
        .toList();

  }

  @Test
  void anUnknownIdAnswers404() {

    assertThat(tasks.getUserTaskHistory("nobody-reported-it", 0, 10).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(workflows.getWorkflowHistory("nobody-reported-it", true, 0, 10).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);

  }

}
