package io.vanillabp.cockpit.history;

import static io.vanillabp.cockpit.history.model.HistoryChange.ofList;
import static io.vanillabp.cockpit.history.model.HistoryChange.ofValue;
import static io.vanillabp.cockpit.history.model.HistoryEntry.USER_TASK;
import static io.vanillabp.cockpit.history.model.HistoryEntry.WORKFLOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;

import org.assertj.core.data.TemporalUnitWithinOffset;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.cockpit.history.model.HistoryActor;
import io.vanillabp.cockpit.history.model.HistoryActor.Kind;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.history.model.WhatHappened;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Whatever a user does to a task or a case is in its history afterwards: who did it, when, and the
 * values before and after.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class EveryUserActionLeavesAnEntryTest extends HistoryTestBase {

  private static final HistoryActor MARTIN_HIMSELF = new HistoryActor(Kind.USER, MARTIN, null);

  @Test
  void whoClaimedATaskAndWhoGaveItBack() {

    aTaskWithoutAHistory("task-1");

    tasks.claimTask(EVERY_TASK, "task-1", person(MARTIN));
    tasks.claimTask(EVERY_TASK, List.of("task-1"), person(PETRA));
    tasks.unclaimTask(EVERY_TASK, PETRA, "task-1", PETRA);

    assertThat(historyOf(USER_TASK, "task-1"))
        .extracting(HistoryEntry::getWhat, HistoryEntry::getBy, HistoryEntry::getChanges)
        .containsExactly(
            tuple(WhatHappened.CLAIMED, MARTIN_HIMSELF, List.of(ofValue("assignee", null, MARTIN))),
            tuple(WhatHappened.CLAIMED, MARTIN_HIMSELF, List.of(ofValue("assignee", MARTIN, PETRA))),
            tuple(WhatHappened.UNCLAIMED, new HistoryActor(Kind.USER, PETRA, null), List
                .of(ofValue("assignee", PETRA, null))));

  }

  @Test
  void anEntrySaysWhenItHappenedAndWhichCaseItBelongsTo() {

    aTaskWithoutAHistory("task-1");

    tasks.claimTask(EVERY_TASK, "task-1", person(MARTIN));

    final var entry = historyOf(USER_TASK, "task-1").getFirst();
    assertThat(entry.getWorkflowId()).isEqualTo(CASE);
    final var aFewSeconds = new TemporalUnitWithinOffset(30, java.time.temporal.ChronoUnit.SECONDS);
    assertThat(entry.getAt()).isCloseTo(OffsetDateTime.now(), aFewSeconds);
    assertThat(entry.getRecordedAt()).isCloseTo(OffsetDateTime.now(), aFewSeconds);

  }

  /** The names are read by whoever looks into the database, and a query by hand uses them. */
  @Test
  void anEntryIsStoredUnderTheNamesItIsDescribedWith() {

    aTaskWithoutAHistory("task-1");

    tasks.claimTask(EVERY_TASK, "task-1", person(MARTIN));

    final var stored = mongoTemplate.getCollection("history").find().first();
    assertThat(stored)
        .containsEntry("entity", "usertask")
        .containsEntry("entityId", "task-1")
        .containsEntry("workflowId", CASE)
        .containsEntry("what", "CLAIMED")
        .containsEntry("by", new Document("kind", "USER").append("id", MARTIN))
        .containsEntry("changes", List.of(new Document("field", "assignee").append("after", MARTIN)));

  }

  @Test
  void whoWasMadeACandidateAndWhoWasTakenOff() {

    aTaskWithoutAHistory("task-1");

    tasks.assignTask(EVERY_TASK, "task-1", person(PETRA));
    tasks.unassignTask(EVERY_TASK, "task-1", PETRA);

    assertThat(historyOf(USER_TASK, "task-1"))
        .extracting(HistoryEntry::getWhat, HistoryEntry::getBy, HistoryEntry::getChanges)
        .containsExactly(
            tuple(WhatHappened.ASSIGNED, MARTIN_HIMSELF, List.of(ofList("candidateUsers", List.of(PETRA), List.of()))),
            tuple(WhatHappened.UNASSIGNED, MARTIN_HIMSELF, List
                .of(ofList("candidateUsers", List.of(), List.of(PETRA)))));

  }

  @Test
  void theFollowUpDateBeforeAndAfter() {

    aTaskWithoutAHistory("task-1");

    tasks.setFollowUpDate(EVERY_TASK, "task-1", OffsetDateTime.parse("2027-01-10T09:00:00+01:00"));
    tasks.setFollowUpDate(EVERY_TASK, "task-1", null);

    assertThat(historyOf(USER_TASK, "task-1"))
        .extracting(HistoryEntry::getWhat, HistoryEntry::getChanges)
        .containsExactly(
            tuple(WhatHappened.FOLLOW_UP_DATE_SET, List.of(ofValue("followUpDate", null, "2027-01-10T08:00:00Z"))),
            tuple(WhatHappened.FOLLOW_UP_DATE_SET, List.of(ofValue("followUpDate", "2027-01-10T08:00:00Z", null))));

  }

  @Test
  void theOldTextOfANoteIsKept() {

    aTaskWithoutAHistory("task-1");

    tasks.setNote(EVERY_TASK, MARTIN, "task-1", "Waiting for the papers");
    tasks.setNote(EVERY_TASK, PETRA, "task-1", "The papers are here");
    tasks.setNote(EVERY_TASK, MARTIN, "task-1", " ");

    assertThat(historyOf(USER_TASK, "task-1"))
        .extracting(HistoryEntry::getWhat, entry -> entry.getBy().id(), HistoryEntry::getChanges)
        .containsExactly(
            tuple(WhatHappened.NOTE_SET, MARTIN, List.of(ofValue("note", null, "Waiting for the papers"))),
            tuple(WhatHappened.NOTE_SET, PETRA, List
                .of(ofValue("note", "Waiting for the papers", "The papers are here"))),
            tuple(WhatHappened.NOTE_SET, MARTIN, List.of(ofValue("note", "The papers are here", null))));

  }

  @Test
  void theNoteOfACase() {

    aCaseWithoutAHistory(CASE);
    aCaseWithoutAHistory("ride-2");

    cases.setNote(EVERY_CASE, MARTIN, CASE, "A regular customer");
    cases.setNote(EVERY_CASE, PETRA, List.of(CASE, "ride-2"), "Call back");

    assertThat(historyOf(WORKFLOW, CASE))
        .extracting(HistoryEntry::getWhat, entry -> entry.getBy().id(), HistoryEntry::getChanges)
        .containsExactly(
            tuple(WhatHappened.NOTE_SET, MARTIN, List.of(ofValue("note", null, "A regular customer"))),
            tuple(WhatHappened.NOTE_SET, PETRA, List.of(ofValue("note", "A regular customer", "Call back"))));
    assertThat(historyOf(WORKFLOW, "ride-2"))
        .extracting(HistoryEntry::getWorkflowId, HistoryEntry::getChanges)
        .containsExactly(tuple("ride-2", List.of(ofValue("note", null, "Call back"))));

  }

  @Test
  void aChangeOfSeveralTasksLeavesOneEntryPerTask() {

    final var ids = List.of("task-1", "task-2", "task-3");
    ids.forEach(this::aTaskWithoutAHistory);
    tasks.setNote(EVERY_TASK, MARTIN, "task-2", "Already there");

    tasks.setNote(EVERY_TASK, MARTIN, ids, "Checked in the weekly meeting");
    tasks.claimTask(EVERY_TASK, ids, person(MARTIN));
    tasks.unclaimTask(EVERY_TASK, MARTIN, ids, MARTIN);
    tasks.assignTask(EVERY_TASK, ids, person(PETRA));
    tasks.unassignTask(EVERY_TASK, ids, PETRA);

    for (final var id : List.of("task-1", "task-3")) {
      assertThat(historyOf(USER_TASK, id))
          .extracting(HistoryEntry::getWhat)
          .containsExactly(
              WhatHappened.NOTE_SET, WhatHappened.CLAIMED, WhatHappened.UNCLAIMED, WhatHappened.ASSIGNED,
              WhatHappened.UNASSIGNED);
    }
    assertThat(historyOf(USER_TASK, "task-2").get(1).getChanges())
        .containsExactly(ofValue("note", "Already there", "Checked in the weekly meeting"));

  }

  @Test
  void readingATaskIsNoChangeOfIt() {

    aTaskWithoutAHistory("task-1");

    tasks.markAsRead(EVERY_TASK, "task-1", MARTIN);
    tasks.markAsRead(EVERY_TASK, List.of("task-1"), MARTIN);
    tasks.markAsUnread(EVERY_TASK, "task-1", MARTIN);
    tasks.markAsUnread(EVERY_TASK, List.of("task-1"), MARTIN);

    assertThat(numberOfEntries()).isZero();

  }

  @Test
  void anActionWhichChangesNothingLeavesNoEntry() {

    aTaskWithoutAHistory("task-1");

    tasks.unclaimTask(EVERY_TASK, MARTIN, "task-1", MARTIN);
    tasks.unassignTask(EVERY_TASK, "task-1", PETRA);
    tasks.setNote(EVERY_TASK, MARTIN, "task-1", "");
    tasks.setFollowUpDate(EVERY_TASK, "task-1", null);

    assertThat(numberOfEntries()).isZero();

  }

  @Test
  void aChangeWithoutAUserIsByTheCockpitItself() {

    aTaskWithoutAHistory("task-1");
    when(userContext.getUserLoggedIn()).thenReturn(null);

    tasks.claimTask(EVERY_TASK, "task-1", person(MARTIN));

    assertThat(historyOf(USER_TASK, "task-1"))
        .extracting(HistoryEntry::getBy)
        .containsExactly(new HistoryActor(Kind.SYSTEM, null, null));

  }

  @Test
  void theHistoryGoesWithItsTaskAndItsCase() {

    aCaseWithoutAHistory(CASE);
    List.of("task-1", "task-2").forEach(this::aTaskWithoutAHistory);
    aCaseWithoutAHistory("ride-2");
    cases.setNote(EVERY_CASE, MARTIN, List.of(CASE, "ride-2"), "Call back");
    tasks.claimTask(EVERY_TASK, List.of("task-1", "task-2"), person(MARTIN));

    assertThat(history.deleteFor(USER_TASK, "task-1")).isEqualTo(1);
    assertThat(historyOf(USER_TASK, "task-1")).isEmpty();
    assertThat(historyOf(USER_TASK, "task-2")).hasSize(1);

    assertThat(history.deleteFor(WORKFLOW, CASE)).as("the entry of the case and the one of its task").isEqualTo(2);
    assertThat(numberOfEntries()).isEqualTo(1);
    assertThat(historyOf(WORKFLOW, "ride-2")).hasSize(1);

  }

  /** An entry in a log line must not give a note away. */
  @Test
  void anEntryPrintsNoText() {

    aTaskWithoutAHistory("task-1");
    tasks.setNote(EVERY_TASK, MARTIN, "task-1", "Waiting for the papers");

    final var entry = historyOf(USER_TASK, "task-1").getFirst();

    assertThat(entry.toString()).contains("NOTE_SET", "task-1").doesNotContain("papers");
    assertThat(entry.getChanges().toString()).contains("note").doesNotContain("papers");

  }

}
