package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.jayway.jsonpath.DocumentContext;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Whoever sees a user task or a case reads its history over the GUI API: who did what and when, the
 * newest entry first. Whoever does not see it gets the answer an unknown id gets.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheHistoryOfATaskAndACaseTest extends ItestBase {

  private String moduleId;

  private String token;

  private String caseId;

  private String martin;

  private String petra;

  @BeforeEach
  void aCaseBothSee() {
    moduleId = unique("history-module");
    token = unique("token");
    caseId = unique("workflow");
    registerWorkflowModule(moduleId, "http://localhost:65000");
    martin = loginToGui(USER_MARTIN);
    petra = loginToGui(USER_PETRA);
    reportWorkflow(moduleId, token, caseId, "created");
  }

  private DocumentContext historyOf(
      final String cookie,
      final String path) {

    final var response = guiGet(cookie, path);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return json(response);

  }

  private void patch(
      final String cookie,
      final String path,
      final String body) {

    assertThat(guiPatch(cookie, path, body).statusCode()).isEqualTo(200);

  }

  private String aTaskBothSee() {

    return reportUserTask(moduleId, token, caseId, """
        "candidateGroups": [ "%s", "%s" ]
        """.formatted(GROUP_OF_MARTIN, GROUP_OF_PETRA));

  }

  @Test
  void whatTheUsersDidWithATaskTheNewestFirst() {

    final var task = aTaskBothSee();
    patch(martin, "/usertask/"
        + task
        + "/note", """
            { "text": "Waiting for the papers" }
            """);
    patch(petra, "/usertask/"
        + task
        + "/note", """
            { "text": "The papers are here" }
            """);
    patch(petra, "/usertask/"
        + task
        + "/claim", null);
    patch(petra, "/usertask/"
        + task
        + "/follow-up-date", """
            { "timestamp": "2027-01-10T09:00:00+01:00" }
            """);

    final var history = historyOf(martin, "/usertask/"
        + task
        + "/history");

    assertThat(history.read("$.entries[*].what", List.class))
        .containsExactly("FOLLOW_UP_DATE_SET", "CLAIMED", "NOTE_SET", "NOTE_SET", "CREATED");
    assertThat(history.read("$.entries[*].entityId", List.class)).containsOnly(task);
    assertThat(history.read("$.entries[*].entity", List.class)).containsOnly("UserTask");
    assertThat(history.read("$.entries[0].by.kind", String.class)).isEqualTo("USER");
    assertThat(history.read("$.entries[0].by.id", String.class)).isEqualTo(USER_PETRA);
    assertThat(history.read("$.entries[0].changes[0].after", String.class)).isEqualTo("2027-01-10T08:00:00Z");
    assertThat(history.read("$.entries[1].changes[0].field", String.class)).isEqualTo("assignee");
    assertThat(history.read("$.entries[1].changes[0].after", String.class)).isEqualTo(USER_PETRA);
    assertThat(history.read("$.entries[2].changes[0].before", String.class)).isEqualTo("Waiting for the papers");
    assertThat(history.read("$.entries[2].changes[0].after", String.class)).isEqualTo("The papers are here");
    assertThat(history.read("$.entries[4].by.kind", String.class)).isEqualTo("WORKFLOW_MODULE");
    assertThat(history.read("$.entries[4].by.id", String.class)).isEqualTo(moduleId);
    assertThat(history.read("$.entries[4].changes[?(@.field=='candidateGroups')].added[*]", List.class))
        .containsExactlyInAnyOrder(GROUP_OF_MARTIN, GROUP_OF_PETRA);
    assertThat(history.read("$.page.totalElements", Integer.class)).isEqualTo(5);
    assertThat(history.read("$.serverTimestamp", String.class)).isNotBlank();

  }

  @Test
  void aCaseShowsItsOwnEntriesAndThoseOfItsTasks() {

    final var task = aTaskBothSee();
    patch(martin, "/workflow/"
        + caseId
        + "/note", """
            { "text": "A regular customer" }
            """);
    patch(martin, "/usertask/"
        + task
        + "/claim", null);

    final var withItsTasks = historyOf(petra, "/workflow/"
        + caseId
        + "/history");
    final var alone = historyOf(petra, "/workflow/"
        + caseId
        + "/history?includeUserTasks=false");

    assertThat(withItsTasks.read("$.entries[*].what", List.class))
        .containsExactly("CLAIMED", "NOTE_SET", "CREATED", "CREATED");
    assertThat(withItsTasks.read("$.entries[*].entity", List.class))
        .containsExactly("UserTask", "Workflow", "UserTask", "Workflow");
    assertThat(alone.read("$.entries[*].what", List.class)).containsExactly("NOTE_SET", "CREATED");
    assertThat(alone.read("$.entries[*].entityId", List.class)).containsOnly(caseId);

  }

  /** An entry of a task would tell that the task exists, and what somebody wrote about it. */
  @Test
  void aCaseHidesTheEntriesOfATaskTheUserDoesNotSee() {

    final var seen = aTaskBothSee();
    final var hidden = reportUserTask(moduleId, token, caseId, """
        "assignee": "%s"
        """.formatted(USER_MARTIN));
    patch(martin, "/usertask/"
        + hidden
        + "/note", """
            { "text": "For Martin only" }
            """);

    final var ofPetra = guiGet(petra, "/workflow/"
        + caseId
        + "/history");

    assertThat(ofPetra.body()).doesNotContain("For Martin only").doesNotContain(hidden);
    assertThat(json(ofPetra).read("$.entries[*].entityId", List.class)).containsExactly(seen, caseId);
    assertThat(json(ofPetra).read("$.page.totalElements", Integer.class)).isEqualTo(2);
    assertThat(historyOf(martin, "/workflow/"
        + caseId
        + "/history").read("$.entries[*].entityId", List.class))
        .containsExactly(hidden, hidden, seen, caseId);

  }

  @Test
  void whoDoesNotSeeATaskOrACaseGetsTheAnswerOfAnUnknownId() {

    final var ofMartin = reportUserTask(moduleId, token, caseId, """
        "assignee": "%s"
        """.formatted(USER_MARTIN));

    assertThat(guiGet(petra, "/usertask/"
        + ofMartin
        + "/history").statusCode()).isEqualTo(404);
    assertThat(guiGet(petra, "/usertask/nobody-reported-it/history").statusCode()).isEqualTo(404);
    assertThat(guiGet(petra, "/workflow/nobody-reported-it/history").statusCode()).isEqualTo(404);

    final var hiddenCase = unique("workflow");
    assertThat(bpmsV1_1("/workflow/created", """
        {
          "id": "%s", "workflowId": "%s", "timestamp": "%s", "workflowModuleId": "%s",
          "bpmnProcessId": "taxi-ride", "title": { "en": "A ride" }, "uiUriPath": "/remoteEntry.js",
          "uiUriType": "WEBPACK_MF_REACT", "accessibleToUsers": [ "%s" ]
        }
        """.formatted(unique("event"), hiddenCase, isoNow(), moduleId, USER_MARTIN)).statusCode()).isEqualTo(200);
    assertThat(guiGet(petra, "/workflow/"
        + hiddenCase
        + "/history").statusCode()).isEqualTo(404);
    assertThat(guiGet(martin, "/workflow/"
        + hiddenCase
        + "/history").statusCode()).isEqualTo(200);

  }

  @Test
  void theHistoryIsReadPageByPage() {

    final var task = aTaskBothSee();
    for (var number = 1; number <= 4; number++) {
      patch(martin, "/usertask/"
          + task
          + "/note", """
              { "text": "Note %d" }
              """.formatted(number));
    }

    final var path = "/usertask/"
        + task
        + "/history?pageSize=2&pageNumber=";
    final var first = historyOf(martin, path + 0);
    final var second = historyOf(martin, path + 1);
    final var last = historyOf(martin, path + 2);

    assertThat(first.read("$.entries[*].changes[0].after", List.class)).containsExactly("Note 4", "Note 3");
    assertThat(second.read("$.entries[*].changes[0].after", List.class)).containsExactly("Note 2", "Note 1");
    assertThat(last.read("$.entries[*].what", List.class)).containsExactly("CREATED");
    assertThat(first.read("$.page.totalElements", Integer.class)).isEqualTo(5);
    assertThat(first.read("$.page.totalPages", Integer.class)).isEqualTo(3);
    assertThat(last.read("$.page.number", Integer.class)).isEqualTo(2);

  }

  @ParameterizedTest
  @ValueSource(strings = {
      "pageSize=0", "pageSize=1001", "pageNumber=-1"
  })
  void aPageWhichCannotBeIsRefused(
      final String paging) {

    assertThat(guiGet(martin, "/workflow/"
        + caseId
        + "/history?"
        + paging).statusCode()).isEqualTo(400);

  }

}
