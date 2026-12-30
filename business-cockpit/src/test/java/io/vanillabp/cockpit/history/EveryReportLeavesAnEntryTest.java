package io.vanillabp.cockpit.history;

import static io.vanillabp.cockpit.history.model.HistoryChange.ofList;
import static io.vanillabp.cockpit.history.model.HistoryChange.ofValue;
import static io.vanillabp.cockpit.history.model.HistoryChange.withoutContent;
import static io.vanillabp.cockpit.history.model.HistoryEntry.USER_TASK;
import static io.vanillabp.cockpit.history.model.HistoryEntry.WORKFLOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import io.vanillabp.cockpit.history.model.HistoryActor;
import io.vanillabp.cockpit.history.model.HistoryActor.Kind;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.history.model.WhatHappened;
import io.vanillabp.cockpit.mongo.WriteConflictException;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.tasklist.model.UserTaskEndReason;
import io.vanillabp.cockpit.workflowlist.model.Workflow;
import io.vanillabp.cockpit.workflowlist.model.WorkflowEndReason;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Every report of a workflow module the cockpit takes over is in the history: which module sent it,
 * who caused it, when, and what changed. A report which is dropped leaves nothing.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class EveryReportLeavesAnEntryTest extends HistoryTestBase {

  private static final HistoryActor MODULE_FOR_OLIVIA = new HistoryActor(Kind.WORKFLOW_MODULE, MODULE, "olivia");

  private static UserTask aTask() {

    final var task = new UserTask();
    task.setId("task-1");
    task.setWorkflowModuleId(MODULE);
    task.setWorkflowId(CASE);
    task.setInitiator("olivia");
    task.setCreatedAt(STARTED_AT);
    task.setTitle(Map.of("de", "Fahrer zuteilen", "en", "Assign a driver"));
    task.setCandidateGroups(List.of(group("dispatchers")));
    task.setDueDate(OffsetDateTime.parse("2026-12-24T12:00:00+01:00"));
    task.setDetails(Map.of("customer", "Anna", "amount", new BigDecimal("120.50")));
    task.setDetailsFulltextSearch("Anna");
    return task;

  }

  private static Workflow aCase() {

    final var workflow = new Workflow();
    workflow.setId(CASE);
    workflow.setWorkflowModuleId(MODULE);
    workflow.setInitiator(person("olivia"));
    workflow.setCreatedAt(STARTED_AT);
    workflow.setTitle(Map.of("en", "A ride"));
    workflow.setAccessibleToUsers(List.of(person(MARTIN)));
    workflow.setAccessibleToGroups(List.of(group("dispatchers")));
    return workflow;

  }

  private void aTaskIsReported() {

    assertThat(tasks.reportCreatedUserTask("task-1", STARTED_AT, EveryReportLeavesAnEntryTest::aTask).isUpToDate())
        .isTrue();

  }

  private void aCaseIsReported() {

    assertThat(cases.reportCreatedWorkflow(CASE, STARTED_AT, EveryReportLeavesAnEntryTest::aCase).isUpToDate())
        .isTrue();

  }

  @Test
  void aCreatedTaskStartsItsHistoryWithEverythingTheReportSaid() {

    aTaskIsReported();

    final var entries = historyOf(USER_TASK, "task-1");
    assertThat(entries)
        .extracting(HistoryEntry::getWhat, HistoryEntry::getBy, HistoryEntry::getWorkflowId, HistoryEntry::getAt)
        .containsExactly(tuple(WhatHappened.CREATED, MODULE_FOR_OLIVIA, CASE, STARTED_AT));
    assertThat(entries.getFirst().getChanges())
        .containsExactlyInAnyOrder(
            ofValue("title.de", null, "Fahrer zuteilen"),
            ofValue("title.en", null, "Assign a driver"),
            ofValue("dueDate", null, "2026-12-24T11:00:00Z"),
            ofList("candidateGroups", List.of("dispatchers"), List.of()));

  }

  @Test
  void aChangeRecordsOnlyWhatChanged() {

    aTaskIsReported();
    final var at = STARTED_AT.plusMinutes(5);

    tasks.reportChangedUserTask("task-1", at, () -> null, task -> {
      task.setInitiator("petra");
      task.setTitle(Map.of("de", "Fahrer zuteilen", "en", "Find a driver"));
      task.setComment("The first driver is ill");
      task.setDueDate(null);
      task.setDetails(Map.of("customer", "Bert"));
      task.setDetailsFulltextSearch("Bert");
    });

    final var entry = historyOf(USER_TASK, "task-1").getLast();
    assertThat(entry.getWhat()).isEqualTo(WhatHappened.CHANGED);
    assertThat(entry.getBy()).isEqualTo(new HistoryActor(Kind.WORKFLOW_MODULE, MODULE, "petra"));
    assertThat(entry.getAt()).isEqualTo(at);
    assertThat(entry.getRecordedAt()).as("the clock of the cockpit").isAfter(at);
    assertThat(entry.getChanges())
        .containsExactlyInAnyOrder(
            ofValue("title.en", "Assign a driver", "Find a driver"),
            ofValue("comment", null, "The first driver is ill"),
            ofValue("dueDate", "2026-12-24T11:00:00Z", null),
            withoutContent("details"));
    assertThat(mongoTemplate.getCollection("history").find().into(new java.util.ArrayList<>()).toString())
        .as("the business data stays out of the history")
        .doesNotContain("Anna")
        .doesNotContain("Bert");

  }

  /**
   * What is read back from MongoDB differs from what was reported in its types and in the precision
   * of a time, and that is no change.
   */
  @Test
  void aChangeWhichSaysTheSameAgainLeavesNoEntry() {

    aTaskIsReported();

    final var stored = tasks.reportChangedUserTask("task-1", STARTED_AT.plusMinutes(5), () -> null, task -> {
      task.setInitiator("petra");
      task.setDueDate(OffsetDateTime.parse("2026-12-24T11:00:00.000000400Z"));
      task.setDetails(Map.of("customer", "Anna", "amount", 120.5));
      task.setUiUriPath("/moved");
    });

    assertThat(stored.isUpToDate()).isTrue();
    assertThat(tasks.getUserTask("task-1").getUiUriPath()).as("the report is stored").isEqualTo("/moved");
    assertThat(historyOf(USER_TASK, "task-1")).hasSize(1);

  }

  @Test
  void onlyTheDifferenceOfWhoMayOpenACase() {

    aCaseIsReported();

    cases.reportChangedWorkflow(CASE, STARTED_AT.plusMinutes(5), () -> null, workflow -> workflow
        .setAccessibleToGroups(List.of(group("accounting"), group("sales"))));

    assertThat(historyOf(WORKFLOW, CASE).getLast().getChanges())
        .as("the users stay the same, so only the groups are named")
        .containsExactly(ofList("accessibleToGroups", List.of("accounting", "sales"), List.of("dispatchers")));

  }

  /**
   * A task which addresses nobody takes the people from a later report, see decision 54. That is the
   * one way a report changes the candidates.
   */
  @Test
  void whoWasNamedByALaterReport() {

    tasks.reportCreatedUserTask("task-1", STARTED_AT, () -> {
      final var task = aTask();
      task.setCandidateGroups(null);
      return task;
    });

    tasks.reportChangedUserTask("task-1", STARTED_AT.plusMinutes(5), () -> null, task -> {
      task.setAssignee(person(MARTIN));
      task.setCandidateUsers(List.of(person(MARTIN), person(PETRA)));
    });

    assertThat(historyOf(USER_TASK, "task-1").getLast().getChanges())
        .containsExactlyInAnyOrder(
            ofValue("assignee", null, MARTIN),
            ofList("candidateUsers", List.of(MARTIN, PETRA), List.of()));

  }

  @Test
  void whoSuspendedAndWhoActivated() {

    aTaskIsReported();
    aCaseIsReported();

    tasks.reportSuspendedUserTask("task-1", STARTED_AT.plusMinutes(1), "olivia");
    tasks.reportSuspendedUserTask("task-1", STARTED_AT.plusMinutes(1), "olivia");
    tasks.reportActivatedUserTask("task-1", STARTED_AT.plusMinutes(2), null);
    cases.reportSuspendedWorkflow(CASE, STARTED_AT.plusMinutes(1), "olivia");
    cases.reportActivatedWorkflow(CASE, STARTED_AT.plusMinutes(2), "petra");

    assertThat(historyOf(USER_TASK, "task-1"))
        .extracting(HistoryEntry::getWhat, entry -> entry.getBy().initiator(), entry -> entry.getAt().getMinute())
        .as("the second suspension is a repetition")
        .containsExactly(
            tuple(WhatHappened.CREATED, "olivia", 0),
            tuple(WhatHappened.SUSPENDED, "olivia", 1),
            tuple(WhatHappened.ACTIVATED, null, 2));
    assertThat(historyOf(WORKFLOW, CASE))
        .extracting(HistoryEntry::getWhat, entry -> entry.getBy().initiator())
        .containsExactly(
            tuple(WhatHappened.CREATED, "olivia"),
            tuple(WhatHappened.SUSPENDED, "olivia"),
            tuple(WhatHappened.ACTIVATED, "petra"));

  }

  @Test
  void anEndSaysHowItEndedAndWhoEndedIt() {

    aTaskIsReported();
    aCaseIsReported();

    tasks.reportEndedUserTask("task-1", STARTED_AT.plusHours(1), UserTaskEndReason.COMPLETED, null, task -> task
        .setInitiator("petra"));
    // an end which names nobody leaves the initiator of the case as it is
    cases.reportEndedWorkflow(CASE, STARTED_AT.plusHours(1), WorkflowEndReason.CANCELLED, null, workflow -> workflow
        .setComment("No driver found"));

    assertThat(historyOf(USER_TASK, "task-1").getLast())
        .extracting(HistoryEntry::getWhat, HistoryEntry::getBy, HistoryEntry::getChanges)
        .containsExactly(
            WhatHappened.ENDED, new HistoryActor(Kind.WORKFLOW_MODULE, MODULE, "petra"), List
                .of(ofValue("endReason", null, "COMPLETED")));
    final var endOfTheCase = historyOf(WORKFLOW, CASE).getLast();
    assertThat(endOfTheCase.getBy()).isEqualTo(new HistoryActor(Kind.WORKFLOW_MODULE, MODULE, null));
    assertThat(endOfTheCase.getChanges())
        .containsExactlyInAnyOrder(
            ofValue("comment", null, "No driver found"), ofValue("endReason", null, "CANCELLED"));

  }

  @Test
  void aReportWhichIsOlderThanWhatIsStoredLeavesNothing() {

    aTaskIsReported();
    aCaseIsReported();
    tasks.reportChangedUserTask("task-1", STARTED_AT.plusMinutes(5), () -> null, task -> task.setComment("young"));
    cases.reportChangedWorkflow(CASE, STARTED_AT.plusMinutes(5), () -> null, workflow -> workflow.setComment("young"));
    tasks.reportEndedUserTask("task-1", STARTED_AT.plusHours(1), UserTaskEndReason.COMPLETED, null, task -> {
    });
    final var entries = numberOfEntries();

    tasks.reportChangedUserTask("task-1", STARTED_AT.plusMinutes(1), () -> null, task -> task.setComment("old"));
    cases.reportChangedWorkflow(CASE, STARTED_AT.plusMinutes(1), () -> null, workflow -> workflow.setComment("old"));
    tasks.reportEndedUserTask("task-1", STARTED_AT.plusHours(1), UserTaskEndReason.COMPLETED, null, task -> {
    });
    tasks.reportCreatedUserTask("task-1", STARTED_AT, EveryReportLeavesAnEntryTest::aTask);
    cases.reportCreatedWorkflow(CASE, STARTED_AT, EveryReportLeavesAnEntryTest::aCase);
    tasks.reportSuspendedUserTask("nobody-knows-it", STARTED_AT, "olivia");

    assertThat(numberOfEntries()).isEqualTo(entries);

  }

  /**
   * The outbox of a workflow module keeps no order, so the creation can come last. Each report the
   * cockpit takes over is recorded with its own time, so the history is in the right order anyway.
   */
  @Test
  void aCreationWhichArrivesLastIsRecordedWithItsOwnTime() {

    tasks.reportEndedUserTask("task-1", STARTED_AT.plusHours(1), UserTaskEndReason.CANCELLED, null, task -> task
        .setInitiator("petra"));
    aTaskIsReported();
    cases.reportChangedWorkflow(CASE, STARTED_AT.plusMinutes(5), () -> {
      final var workflow = aCase();
      // a change does not say when the case began, so its own time is the start for now
      workflow.setCreatedAt(STARTED_AT.plusMinutes(5));
      return workflow;
    }, workflow -> {
    });
    aCaseIsReported();

    assertThat(historyOf(USER_TASK, "task-1"))
        .extracting(HistoryEntry::getWhat, HistoryEntry::getAt, entry -> entry.getBy().initiator())
        .containsExactly(
            tuple(WhatHappened.ENDED, STARTED_AT.plusHours(1), "petra"),
            tuple(WhatHappened.CREATED, STARTED_AT, "olivia"));
    assertThat(historyOf(USER_TASK, "task-1").getLast().getChanges())
        .as("the end did not say it")
        .contains(ofValue("title.en", null, "Assign a driver"));
    assertThat(historyOf(WORKFLOW, CASE))
        .extracting(HistoryEntry::getWhat, HistoryEntry::getAt, entry -> entry.getChanges().isEmpty())
        .containsExactly(
            tuple(WhatHappened.CHANGED, STARTED_AT.plusMinutes(5), false),
            tuple(WhatHappened.CREATED, STARTED_AT, true));

  }

  @Test
  void aReportWhichMeetsAnotherWriterIsWeighedAndStoredAgain() throws Exception {

    aTaskIsReported();
    final var written = new CountDownLatch(1);
    final var theOther = CompletableFuture.runAsync(() -> {
      try (var session = mongoClient.startSession()) {
        session.startTransaction();
        mongoTemplate
            .getCollection("usertask")
            .updateOne(session, Filters.eq("_id", "task-1"), Updates.combine(
                Updates.set("note", "by the other one"), Updates.inc("version", 1)));
        written.countDown();
        Thread.sleep(60);
        session.commitTransaction();
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    });
    assertThat(written.await(20, TimeUnit.SECONDS)).isTrue();

    final var outcome = tasks.reportChangedUserTask(
        "task-1", STARTED_AT.plusMinutes(5), () -> null, task -> task.setComment("reported"));
    theOther.get(20, TimeUnit.SECONDS);

    assertThat(outcome.isUpToDate()).isTrue();
    final var stored = tasks.getUserTask("task-1");
    assertThat(stored.getComment()).isEqualTo("reported");
    assertThat(stored.getNote()).isEqualTo("by the other one");
    assertThat(historyOf(USER_TASK, "task-1")).hasSize(2);

  }

  /** The workflow module sends the report again then, so nothing is lost. */
  @Test
  void aReportWhichNeverGetsThroughIsAskedForAgain() {

    aCaseIsReported();
    try (var session = mongoClient.startSession()) {
      session.startTransaction();
      mongoTemplate
          .getCollection("workflow")
          .updateOne(session, Filters.eq("_id", CASE), Updates.inc("version", 1));

      final var outcome = cases.reportChangedWorkflow(
          CASE, STARTED_AT.plusMinutes(5), () -> null, workflow -> workflow.setComment("reported"));

      assertThat(outcome.isUpToDate()).isFalse();
      assertThat(outcome.failsEveryTime()).isFalse();
      assertThat(outcome.failure()).isInstanceOf(WriteConflictException.class);
      session.abortTransaction();
    }
    assertThat(historyOf(WORKFLOW, CASE)).hasSize(1);

  }

  @Test
  void aReportIsNotStoredWithoutItsEntry() {

    noEntryCanBeWritten();

    final var outcome = tasks.reportCreatedUserTask("task-1", STARTED_AT, EveryReportLeavesAnEntryTest::aTask);

    assertThat(outcome.isUpToDate()).isFalse();
    assertThat(tasks.getUserTask("task-1")).isNull();

  }

}
