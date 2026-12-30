package io.vanillabp.cockpit.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.vanillabp.cockpit.bpms.OutcomeOfStoring;
import io.vanillabp.cockpit.exceptions.BcInvalidRequestException;
import io.vanillabp.cockpit.history.model.HistoryActor;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.history.model.WhatHappened;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A workflow module adds entries of its own to the history. Its outbox may send one twice and gives
 * them no order, and the cockpit still shows each one once and in the order the module wrote them.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class AWorkflowModuleAddsEntriesTest extends HistoryTestBase {

  private OutcomeOfStoring add(
      final String module,
      final String id,
      final String userTaskId,
      final OffsetDateTime at,
      final String text) {

    return history.add(
        id, userTaskId, CASE, HistoryActor.workflowModule(module, "anna"), at, Map.of("en", text));

  }

  private List<String> textsOfTheCase(
      final String... userTaskIds) {

    return history
        .historyOfWorkflow(CASE, List.of(userTaskIds), 0, 100)
        .getContent()
        .stream()
        .map(entry -> entry.getTexts().get("en"))
        .toList();

  }

  @Test
  void anEntryCarriesTheTextsAndWhoAddedIt() {

    history.add(
        "entry-1", null, CASE, HistoryActor.workflowModule(MODULE, "anna"), STARTED_AT, Map.of(
            "en", "Credit check done", "de", "Prüfung erledigt"));

    assertThat(history.historyOfWorkflow(CASE, List.of(), 0, 100).getContent())
        .extracting(HistoryEntry::getWhat, HistoryEntry::getBy, HistoryEntry::getAt, HistoryEntry::getTexts)
        .containsExactly(tuple(
            WhatHappened.ADDED_BY_THE_WORKFLOW_MODULE, HistoryActor.workflowModule(MODULE, "anna"), STARTED_AT, Map.of(
                "en", "Credit check done", "de", "Prüfung erledigt")));

  }

  @Test
  void anEntrySentTwiceIsStoredOnce() {

    assertThat(add(MODULE, "entry-1", null, STARTED_AT, "Credit check done").isUpToDate()).isTrue();
    assertThat(add(MODULE, "entry-1", null, STARTED_AT, "Credit check done").isUpToDate()).isTrue();

    assertThat(textsOfTheCase()).containsExactly("Credit check done");

  }

  @Test
  void twoModulesMayCountTheirEntriesTheSameWay() {

    add(MODULE, "1", null, STARTED_AT, "from the taxi ride");
    add("payment", "1", null, STARTED_AT.plusMinutes(1), "from the payment");

    assertThat(textsOfTheCase()).containsExactly("from the payment", "from the taxi ride");

  }

  /** Two calls in one transaction are microseconds apart, and a MongoDB date holds milliseconds. */
  @Test
  void entriesOfOneMillisecondAreInTheOrderOfTheirTimes() {

    add(MODULE, "b", null, STARTED_AT.plusNanos(2_000), "second");
    add("a-module", "a", null, STARTED_AT.plusNanos(3_000), "third");
    add(MODULE, "c", null, STARTED_AT.plusNanos(1_000), "first");

    assertThat(textsOfTheCase()).as("the newest first").containsExactly("third", "second", "first");

  }

  /**
   * A method which reports a change and then says what happened does both within one millisecond. The
   * two entries are of different kinds, and that must not decide about their order.
   */
  @Test
  void aReportAndAnAddedEntryOfOneMillisecondAreInTheOrderOfTheirTimes() {

    aCaseWithoutAHistory(CASE);
    final var changed = STARTED_AT.plusMinutes(1).plusNanos(123_456_000);
    cases.reportChangedWorkflow(CASE, changed, () -> null, workflow -> workflow.setComment("reported"));
    add(MODULE, "0001", null, changed.plusNanos(1_000), "after the report");
    add(MODULE, "0000", null, changed.minusNanos(1_000), "before the report");

    assertThat(history.historyOfWorkflow(CASE, List.of(), 0, 100).getContent())
        .as("the newest first")
        .extracting(entry -> entry.getTexts() == null ? "the report" : entry.getTexts().get("en"))
        .containsExactly("after the report", "the report", "before the report");

  }

  /**
   * The aggregate of the module has several workflows, and the BPMS has forgotten the task. So the
   * module guessed the case, and the cockpit knows better.
   */
  @Test
  void theCaseTheCockpitStoredWithTheTaskWinsOverTheReportedOne() {

    aTaskWithoutAHistory("task-1");

    history.add(
        "entry-1", "task-1", "another-ride", HistoryActor.workflowModule(MODULE, null), STARTED_AT, Map.of(
            "en", "The papers are complete"));

    assertThat(historyOf(HistoryEntry.USER_TASK, "task-1").getFirst().getWorkflowId()).isEqualTo(CASE);
    assertThat(textsOfTheCase("task-1")).containsExactly("The papers are complete");
    assertThat(history.deleteFor(HistoryEntry.WORKFLOW, CASE)).isEqualTo(1);

  }

  /** Then nobody can correct the guess while it is stored, and the case shows the entry all the same. */
  @Test
  void aWrongCaseDoesNotHideAnEntryWhichCameBeforeItsTask() {

    history.add(
        "entry-1", "task-1", "another-ride", HistoryActor.workflowModule(MODULE, null), STARTED_AT, Map.of(
            "en", "The papers are complete"));
    aTaskWithoutAHistory("task-1");

    assertThat(textsOfTheCase("task-1")).containsExactly("The papers are complete");
    assertThat(history.historyOfWorkflow("another-ride", List.of(), 0, 100).getContent())
        .as("the case which was guessed")
        .isEmpty();

  }

  /** The history grows without a limit, so a page must not read and sort all of it. */
  @Test
  void aPageOfACaseIsReadInTheOrderOfAnIndex() {

    for (var number = 0; number < 200; number++) {
      add(MODULE, "entry-"
          + number,
          "task-"
              + (number % 5),
          STARTED_AT.plusMinutes(number), "text");
    }
    mongoTemplate.getDb().runCommand(new Document("profile", 2));

    history.historyOfWorkflow(CASE, List.of("task-1", "task-2"), 0, 10);

    mongoTemplate.getDb().runCommand(new Document("profile", 0));
    final var read = mongoTemplate
        .getCollection("system.profile")
        .find(new Document("command.find", "history"))
        .first();
    assertThat(read.getString("planSummary")).startsWith("IXSCAN");
    assertThat(read.containsKey("hasSortStage")).as(read.toJson()).isFalse();
    assertThat(read.getInteger("docsExamined")).as(read.toJson()).isLessThanOrEqualTo(15);

  }

  /** The creation of the task may still be waiting in the outbox of the module. */
  @Test
  void anEntryMayArriveBeforeItsTask() {

    add(MODULE, "entry-1", "task-1", STARTED_AT, "The papers are complete");
    assertThat(textsOfTheCase()).as("nobody sees an entry of a task the cockpit does not know").isEmpty();

    aTaskWithoutAHistory("task-1");

    assertThat(tasks.getIdsOfUserTasksOfWorkflow(EVERY_TASK, CASE)).containsExactly("task-1");
    assertThat(textsOfTheCase("task-1")).containsExactly("The papers are complete");

  }

  @Test
  void aBlankTextIsLeftOutAndAnEntryWithoutAnyIsRefused() {

    final var by = HistoryActor.workflowModule(MODULE, null);
    final var texts = new HashMap<String, String>();
    texts.put("en", "Credit check done");
    texts.put("de", " ");
    history.add("entry-1", null, CASE, by, STARTED_AT, texts);

    assertThat(historyOf(HistoryEntry.WORKFLOW, CASE).getFirst().getTexts()).containsOnlyKeys("en");
    assertThatThrownBy(() -> history.add("entry-2", null, CASE, by, STARTED_AT, Map.of("en", "")))
        .isInstanceOf(BcInvalidRequestException.class)
        .hasMessageContaining("'texts'");
    assertThatThrownBy(() -> history.add("entry-2", null, CASE, by, STARTED_AT, null))
        .isInstanceOf(BcInvalidRequestException.class);

  }

  @ParameterizedTest
  @CsvSource({
      "'',taxi-ride,ride-1,id", "entry-1,,ride-1,workflowModuleId", "entry-1,taxi-ride,'',workflowId"
  })
  void anEntryNeedsItsIds(
      final String id,
      final String module,
      final String workflowId,
      final String missing) {

    assertThatThrownBy(() -> history.add(
        id, null, workflowId, HistoryActor.workflowModule(module, null), STARTED_AT, Map.of("en", "text")))
        .isInstanceOf(BcInvalidRequestException.class)
        .hasMessageContaining("'"
            + missing
            + "' is missing");

  }

  @Test
  void anEntryWhichCannotBeStoredSaysSoWithoutItsText() {

    noEntryCanBeWritten();

    final var outcome = add(MODULE, "entry-1", null, STARTED_AT, "Credit check done");

    assertThat(outcome.isUpToDate()).isFalse();
    assertThat(outcome.reason()).contains("entry-1", "taxi-ride").doesNotContain("Credit check");

  }

}
