package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpStatus;

import io.vanillabp.cockpit.gui.api.v1.client.model.UserTask;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskRetrieveMode;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksUpdateRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.Workflow;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowRetrieveMode;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowsRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowsUpdateRequest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the skill {@code business-cockpit-creator} promises about the rows a list holds, in
 * {@code references/gui-api.md}, sections "The primary filter: which rows come at all", "The
 * timestamp that keeps a list stable" and "The second form of the same query". Each test names
 * the sentence it checks.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheGuiApiSkillOnModesTimestampsAndUpdatesTest extends GuiApiSkillTestBase {

  private String moduleId;
  private String token;
  private String martin;

  @BeforeEach
  void registerModuleAndLogin() {
    moduleId = unique("skill-modes");
    token = unique("token");
    registerWorkflowModule(moduleId, "http://localhost:65000/module");
    martin = loginToGui(USER_MARTIN);
  }

  private String reportTaskWith(
      final String fields) {
    return reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%s", "candidateUsers": [ "martin" ]%s
        """.formatted(token, fields.isEmpty() ? "" : ", "
        + fields));
  }

  private String reportCaseOfTheTest() {
    return reportCase(moduleId, "\"detailsFulltextSearch\": \"%s\"".formatted(token));
  }

  private List<String> taskIds(
      final UserTasksRequest request) {
    return taskIds(request, null);
  }

  private List<String> taskIds(
      final UserTasksRequest request,
      final OffsetDateTime initialTimestamp) {

    return tasklist(martin)
        .getUserTasks(request, initialTimestamp)
        .getBody()
        .getUserTasks()
        .stream()
        .map(UserTask::getId)
        .toList();

  }

  private List<String> caseIds(
      final WorkflowsRequest request,
      final OffsetDateTime initialTimestamp) {

    return workflowlist(martin)
        .getWorkflows(request, null, initialTimestamp)
        .getBody()
        .getWorkflows()
        .stream()
        .map(Workflow::getId)
        .toList();

  }

  private static String inDays(
      final int days) {
    return OffsetDateTime.now(ZoneOffset.UTC).plusDays(days).truncatedTo(ChronoUnit.SECONDS).toString();
  }

  // The primary filter

  @Test
  void eachModeOfATaskListGivesTheRowsTheTableSays() {

    final var open = reportTaskWith("");
    final var dueFollowUp = reportTaskWith("\"followUpDate\": \"%s\"".formatted(inDays(-1)));
    final var futureFollowUp = reportTaskWith("\"followUpDate\": \"%s\"".formatted(inDays(1)));
    final var ended = reportTaskWith("");
    endTask(moduleId, token, ended, "completed");

    assertThat(taskIds(allTasksOf(token).mode(UserTaskRetrieveMode.ALL)))
        .containsExactlyInAnyOrder(open, dueFollowUp, futureFollowUp, ended);
    assertThat(taskIds(allTasksOf(token).mode(UserTaskRetrieveMode.OPENTASKSWITHFOLLOWUP)))
        .containsExactlyInAnyOrder(open, dueFollowUp, futureFollowUp);
    assertThat(taskIds(allTasksOf(token).mode(UserTaskRetrieveMode.OPENTASKSWITHOUTFOLLOWUP)))
        .containsExactlyInAnyOrder(open, dueFollowUp);
    assertThat(taskIds(allTasksOf(token).mode(UserTaskRetrieveMode.OPENTASKONLYFOLLOWUP)))
        .containsExactly(futureFollowUp);
    assertThat(taskIds(allTasksOf(token).mode(UserTaskRetrieveMode.CLOSEDTASKSONLY)))
        .containsExactly(ended);

  }

  @Test
  void eachModeOfACaseListGivesTheRowsTheTableSaysAndASuspendedCaseIsInProgress() {

    final var active = reportCaseOfTheTest();
    final var suspended = reportCaseOfTheTest();
    suspensionOfCase(suspended, "suspended");
    final var ended = reportCaseOfTheTest();
    endCase(moduleId, token, ended, "completed");

    assertThat(caseIds(allCasesOf(token).mode(WorkflowRetrieveMode.ALL), null))
        .containsExactlyInAnyOrder(active, suspended, ended);
    assertThat(caseIds(allCasesOf(token).mode(WorkflowRetrieveMode.INPROGRESS), null))
        .containsExactlyInAnyOrder(active, suspended);
    assertThat(caseIds(allCasesOf(token).mode(WorkflowRetrieveMode.DONE), null)).containsExactly(ended);

  }

  @Test
  void withoutModeTheServerTakesOpenTasksWithFollowUpAndInProgressForPostAndPut() {

    final var open = reportTaskWith("");
    final var futureFollowUp = reportTaskWith("\"followUpDate\": \"%s\"".formatted(inDays(1)));
    final var ended = reportTaskWith("");
    endTask(moduleId, token, ended, "completed");
    final var active = reportCaseOfTheTest();
    final var endedCase = reportCaseOfTheTest();
    endCase(moduleId, token, endedCase, "completed");

    assertThat(taskIds(allTasksOf(token).mode(null))).containsExactlyInAnyOrder(open, futureFollowUp);
    assertThat(tasklist(martin)
        .getUserTasksUpdate(new UserTasksUpdateRequest()
            .size(PAGE_SIZE)
            .knownUserTasksIds(List.of())
            .searchQueries(List.of(onlyRowsOf(token))), null)
        .getBody()
        .getUserTasks()).extracting(UserTask::getId).containsExactlyInAnyOrder(open, futureFollowUp);
    assertThat(caseIds(allCasesOf(token).mode(null), null)).containsExactly(active);
    assertThat(workflowlist(martin)
        .getWorkflowsUpdate(new WorkflowsUpdateRequest()
            .size(PAGE_SIZE)
            .knownWorkflowsIds(List.of())
            .searchQueries(List.of(onlyRowsOf(token))), null, null)
        .getBody()
        .getWorkflows()).extracting(Workflow::getId).containsExactly(active);

  }

  @Test
  void anUnknownModeIsNotSilentlyIgnored() {

    for (final var list : List.of("/usertask", "/workflow")) {
      final var answer = guiPost(martin, list, """
          { "pageNumber": 0, "pageSize": 1, "mode": "OpenTasks" }
          """);
      assertThat(answer.statusCode()).as(list).isNotEqualTo(HttpStatus.OK.value());
    }

  }

  @Test
  void llatcupTrueGivesTheUserTasksThisUserMayWorkOnAndFalseAllUserTasksOfTheCase() {

    final var workflowId = reportCaseOfTheTest();
    final var forMartin = reportTask(moduleId, workflowId, """
        "detailsFulltextSearch": "%s", "candidateUsers": [ "martin" ]
        """.formatted(token));
    final var forPetra = reportTask(moduleId, workflowId, """
        "detailsFulltextSearch": "%s", "candidateUsers": [ "petra" ]
        """.formatted(token));

    assertThat(workflowlist(martin)
        .getUserTasksOfWorkflow(workflowId, true, new UserTasksRequest().mode(UserTaskRetrieveMode.ALL))
        .getBody()).extracting(UserTask::getId).containsExactly(forMartin);
    assertThat(workflowlist(martin)
        .getUserTasksOfWorkflow(workflowId, false, new UserTasksRequest().mode(UserTaskRetrieveMode.ALL))
        .getBody()).extracting(UserTask::getId).containsExactlyInAnyOrder(forMartin, forPetra);

  }

  // The timestamp that keeps a list stable

  @Test
  void withoutInitialTimestampTheServerPutsInTheCurrentTimeAndAnswersTheValuePutInAsServerTimestamp() {

    final var before = OffsetDateTime.now();
    final var putIn = tasklist(martin).getUserTasks(allTasksOf(token), null).getBody().getServerTimestamp();
    final var after = OffsetDateTime.now();
    assertThat(putIn).isBetween(before, after);

    final var sent = OffsetDateTime.now(ZoneOffset.UTC).minusHours(1).truncatedTo(ChronoUnit.MILLIS);
    assertThat(tasklist(martin).getUserTasks(allTasksOf(token), sent).getBody().getServerTimestamp())
        .isAtSameInstantAs(sent);
    assertThat(workflowlist(martin).getWorkflows(allCasesOf(token), null, sent).getBody().getServerTimestamp())
        .isAtSameInstantAs(sent);

  }

  @Test
  void inTheOpenPrimaryFiltersARowStillComesIfItEndedAfterTheTimestamp() {

    final var userTaskId = reportTaskWith("");
    final var workflowId = reportCaseOfTheTest();
    final var openTasks = allTasksOf(token).mode(UserTaskRetrieveMode.OPENTASKSWITHFOLLOWUP);
    final var activeCases = allCasesOf(token).mode(WorkflowRetrieveMode.INPROGRESS);
    final var timestamp = tasklist(martin).getUserTasks(openTasks, null).getBody().getServerTimestamp();

    endTask(moduleId, token, userTaskId, "completed");
    endCase(moduleId, token, workflowId, "completed");

    assertThat(taskIds(openTasks, timestamp)).containsExactly(userTaskId);
    assertThat(caseIds(activeCases, timestamp)).containsExactly(workflowId);
    assertThat(taskIds(openTasks)).isEmpty();
    assertThat(caseIds(activeCases, null)).isEmpty();

  }

  @Test
  void requestIdOfTheCaseListIsReturnedUnchangedByPostAndPut() {

    final var requestId = unique("request");

    assertThat(workflowlist(martin).getWorkflows(allCasesOf(token), requestId, null).getBody().getRequestId())
        .isEqualTo(requestId);
    assertThat(workflowlist(martin)
        .getWorkflowsUpdate(new WorkflowsUpdateRequest().size(1).knownWorkflowsIds(List.of()), requestId, null)
        .getBody()
        .getRequestId()).isEqualTo(requestId);

  }

  // The second form of the same query

  @Test
  void thePutAnswersTheFirstRowsInTheOrderOfTheListWithAKnownRowAsAShellOfVersion0AndANewRowInFull() {

    final var first = reportTaskWith("\"dueDate\": \"2027-01-01T08:00:00Z\"");
    final var second = reportTaskWith("\"dueDate\": \"2027-01-02T08:00:00Z\"");
    reportTaskWith("\"dueDate\": \"2027-01-03T08:00:00Z\"");

    final var answer = tasklist(martin)
        .getUserTasksUpdate(new UserTasksUpdateRequest()
            .size(2)
            .knownUserTasksIds(List.of(first))
            .mode(UserTaskRetrieveMode.ALL)
            .searchQueries(List.of(onlyRowsOf(token)))
            .sort("dueDate"), null)
        .getBody();

    assertThat(answer.getUserTasks()).extracting(UserTask::getId).containsExactly(first, second);
    assertThat(answer.getUserTasks().get(0).getVersion()).isZero();
    assertThat(answer.getUserTasks().get(1).getVersion()).isNotZero();
    assertThat(answer.getUserTasks().get(1).getTaskDefinition()).isEqualTo("assess-risk");
    assertThat(answer.getPage().getNumber()).isZero();
    assertThat(answer.getPage().getSize()).isEqualTo(2);

  }

  @Test
  void thePutOfTheCaseListAnswersAKnownRowAsAShellOfVersion0Too() {

    final var known = reportCaseOfTheTest();
    final var unknown = reportCaseOfTheTest();

    final var answer = workflowlist(martin)
        .getWorkflowsUpdate(new WorkflowsUpdateRequest()
            .size(PAGE_SIZE)
            .knownWorkflowsIds(List.of(known))
            .mode(WorkflowRetrieveMode.ALL)
            .searchQueries(List.of(onlyRowsOf(token))), null, null)
        .getBody();

    assertThat(answer.getWorkflows()).extracting(Workflow::getId).containsExactly(known, unknown);
    assertThat(answer.getWorkflows().get(0).getVersion()).isZero();
    assertThat(answer.getWorkflows().get(1).getVersion()).isNotZero();
    assertThat(answer.getPage().getSize()).isEqualTo(2);

  }

  @Test
  void thePutTakesThePrimaryFilterOfTheList() {

    reportTaskWith("");
    final var ended = reportTaskWith("");
    endTask(moduleId, token, ended, "completed");

    assertThat(tasklist(martin)
        .getUserTasksUpdate(new UserTasksUpdateRequest()
            .size(PAGE_SIZE)
            .knownUserTasksIds(List.of())
            .mode(UserTaskRetrieveMode.CLOSEDTASKSONLY)
            .searchQueries(List.of(onlyRowsOf(token))), null)
        .getBody()
        .getUserTasks()).extracting(UserTask::getId).containsExactly(ended);

  }

}
