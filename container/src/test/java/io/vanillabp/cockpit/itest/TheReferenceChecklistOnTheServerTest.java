package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import io.vanillabp.cockpit.gui.api.v1.client.model.SearchQuery;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTask;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The items of the checklist of the skill {@code business-cockpit-creator},
 * {@code references/reference-1.0.0.md}, which hold only if the server does its part. A generated
 * user interface proves each item in its own end-to-end tests. These tests prove the part of the
 * server, so a change of the cockpit cannot take it away unnoticed. Each test starts with the id
 * of its item.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheReferenceChecklistOnTheServerTest extends GuiApiSkillTestBase {

  private String moduleId;
  private String token;
  private String martin;

  @BeforeEach
  void registerModuleAndLogin() {
    moduleId = unique("skill-checklist");
    token = unique("token");
    registerWorkflowModule(moduleId, "http://localhost:65000/module");
    martin = loginToGui(USER_MARTIN);
  }

  @Test
  void ext061_aRequestBelowWmWithoutTheLoginOfTheCockpitGets401AndDoesNotReachTheModuleAndWithALoginItDoes() {

    final var module = startModuleStub();
    try {
      final var proxiedModuleId = unique("skill-checklist-proxied");
      registerWorkflowModule(proxiedModuleId, module.uri());
      final var path = url("/wm/"
          + proxiedModuleId
          + "/api/answer");

      await().untilAsserted(() -> assertThat(send(HttpRequest
          .newBuilder(URI.create(path))
          .header(HttpHeaders.COOKIE, martin)
          .GET()
          .build()).statusCode()).isEqualTo(HttpStatus.OK.value()));
      final var requestsWithALogin = module.requests().get();

      final var withoutALogin = send(HttpRequest.newBuilder(URI.create(path)).GET().build());

      assertThat(withoutALogin.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
      assertThat(module.requests().get()).isEqualTo(requestsWithALogin);
    } finally {
      module.stop();
    }

  }

  @Test
  void col021_theFixedColumnsCanBeSortedAndFilteredByTheirPathWithoutA400() {

    final var userTaskId = reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%s", "candidateUsers": [ "martin" ],
        "workflowTitle": { "en": "Loan approval" }
        """.formatted(token));

    for (final var path : List.of("workflowTitle", "workflowTitle.en", "taskDefinition", "bpmnProcessId", "title.en")) {
      assertThat(tasklist(martin).getUserTasks(allTasksOf(token).sort(path), null).getStatusCode())
          .as("sort by "
              + path)
          .isEqualTo(HttpStatus.OK);
    }
    assertThat(tasklist(martin)
        .getUserTasks(allTasksOf(token).searchQueries(List.of(
            new SearchQuery().query(token),
            new SearchQuery().path("taskDefinition").query("assess-risk"),
            new SearchQuery().path("workflowTitle.en").query("Loan"),
            new SearchQuery().path("bpmnProcessId").query("loan-approval"))), null)
        .getBody()
        .getUserTasks()).extracting(UserTask::getId).containsExactly(userTaskId);

    for (final var path : List.of("title", "title.en", "bpmnProcessId")) {
      assertThat(workflowlist(martin).getWorkflows(allCasesOf(token).sort(path), null, null).getStatusCode())
          .as("sort cases by "
              + path)
          .isEqualTo(HttpStatus.OK);
      assertThat(workflowlist(martin)
          .getWorkflows(allCasesOf(token).searchQueries(List.of(new SearchQuery().path(path).query("x"))), null, null)
          .getStatusCode())
          .as("filter cases by "
              + path)
          .isEqualTo(HttpStatus.OK);
    }

  }

  @Test
  void srch004_theInputGoesToTheServerAsTypedAndASearchForADotOrAParenthesisFindsOnlyRowsWithThatCharacter() {

    final var withDot = reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%s 1.5", "candidateUsers": [ "martin" ]
        """.formatted(token));
    final var withParenthesis = reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%s (draft)", "candidateUsers": [ "martin" ]
        """.formatted(token));
    reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%s plain", "candidateUsers": [ "martin" ]
        """.formatted(token));

    assertThat(tasklist(martin)
        .getUserTasks(
            allTasksOf(token).workflowModuleIds(List.of(moduleId)).searchQueries(List.of(new SearchQuery().query("."))),
            null)
        .getBody()
        .getUserTasks()).extracting(UserTask::getId).containsExactly(withDot);
    assertThat(tasklist(martin)
        .getUserTasks(
            allTasksOf(token).workflowModuleIds(List.of(moduleId)).searchQueries(List.of(new SearchQuery().query("("))),
            null)
        .getBody()
        .getUserTasks()).extracting(UserTask::getId).containsExactly(withParenthesis);

  }

}
