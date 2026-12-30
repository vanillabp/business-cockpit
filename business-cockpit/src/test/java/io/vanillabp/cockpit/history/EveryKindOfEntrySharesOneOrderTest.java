package io.vanillabp.cockpit.history;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.cockpit.history.model.HistoryActor;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.history.model.WhatHappened;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The action of a user, reports of a workflow module and entries two modules added, all within one
 * millisecond. A date in MongoDB cannot tell them apart, and their ids are of different types. The
 * history shows them in the order of their exact times, on one page and page by page.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class EveryKindOfEntrySharesOneOrderTest extends HistoryTestBase {

  @Test
  void aUserAReportAndAddedEntriesWithinOneMillisecond() {

    aTaskWithoutAHistory("task-1");
    final var claimedAt = claimedWithRoomAroundIt();

    // stored in an order which is not the one of their times
    report(claimedAt.plus(4, ChronoUnit.MICROS), "report 2");
    add("z-module", claimedAt.plus(5, ChronoUnit.MICROS), "added 4");
    add("a-module", claimedAt.plus(3, ChronoUnit.MICROS), "added 3");
    add("z-module", claimedAt.minus(1, ChronoUnit.MICROS), "added 2");
    report(claimedAt.minus(2, ChronoUnit.MICROS), "report 1");
    add("a-module", claimedAt.minus(3, ChronoUnit.MICROS), "added 1");

    final var newestFirst = List.of(
        "added 4", "report 2", "added 3", "CLAIMED", "added 2", "report 1", "added 1");
    final var all = pagesOf(100);
    assertThat(all).extracting(EveryKindOfEntrySharesOneOrderTest::named).containsExactlyElementsOf(newestFirst);
    assertThat(all)
        .extracting(entry -> entry.getAt().truncatedTo(ChronoUnit.MILLIS))
        .as("all of them in one millisecond")
        .containsOnly(claimedAt.truncatedTo(ChronoUnit.MILLIS));
    for (var pageSize = 1; pageSize < newestFirst.size(); pageSize++) {
      assertThat(pagesOf(pageSize))
          .as("in pages of %d", pageSize)
          .extracting(HistoryEntry::getId)
          .containsExactlyElementsOf(all.stream().map(HistoryEntry::getId).toList());
    }

  }

  /** Nothing tells their order, but every page has to agree on one, or an entry is shown twice. */
  @Test
  void entriesOfTheSameMicrosecondStayOnTheirPages() {

    aTaskWithoutAHistory("task-1");
    report(STARTED_AT.plusMinutes(1), "report 1");
    report(STARTED_AT.plusMinutes(1), "report 2");
    for (var number = 1; number <= 5; number++) {
      add("module-"
          + number, STARTED_AT.plusMinutes(1),
          "added "
              + number);
    }

    final var all = pagesOf(100).stream().map(HistoryEntry::getId).toList();

    assertThat(all).hasSize(7).doesNotHaveDuplicates();
    assertThat(pagesOf(2)).extracting(HistoryEntry::getId).containsExactlyElementsOf(all);

  }

  /** The clock is the real one, so the claim is made again if it is too close to the next millisecond. */
  private OffsetDateTime claimedWithRoomAroundIt() {

    while (true) {
      tasks.claimTask(EVERY_TASK, "task-1", person(MARTIN));
      final var claimedAt = historyOf(HistoryEntry.USER_TASK, "task-1").getFirst().getAt();
      final var microsOfTheMillisecond = (claimedAt.getNano() / 1_000) % 1_000;
      if ((microsOfTheMillisecond >= 3) && (microsOfTheMillisecond <= 994)) {
        return claimedAt;
      }
      tasks.unclaimTask(EVERY_TASK, MARTIN, "task-1", MARTIN);
      history.deleteFor(HistoryEntry.USER_TASK, "task-1");
    }

  }

  private void report(
      final OffsetDateTime at,
      final String comment) {

    assertThat(tasks.reportChangedUserTask("task-1", at, () -> null, task -> task.setComment(comment)).isUpToDate())
        .isTrue();

  }

  private void add(
      final String module,
      final OffsetDateTime at,
      final String text) {

    history.add("1-"
        + text, "task-1", CASE, HistoryActor.workflowModule(module, null), at, Map.of("en", text));

  }

  private List<HistoryEntry> pagesOf(
      final int pageSize) {

    final var entries = new ArrayList<HistoryEntry>();
    for (var number = 0; true; number++) {
      final var page = history.historyOfWorkflow(CASE, List.of("task-1"), number, pageSize);
      entries.addAll(page.getContent());
      if (!page.hasNext()) {
        return entries;
      }
    }

  }

  private static String named(
      final HistoryEntry entry) {

    return switch (entry.getWhat()) {
      case ADDED_BY_THE_WORKFLOW_MODULE -> entry.getTexts().get("en");
      case CHANGED -> entry.getChanges().getFirst().after();
      default -> entry.getWhat() == WhatHappened.CLAIMED ? "CLAIMED" : entry.toString();
    };

  }

}
