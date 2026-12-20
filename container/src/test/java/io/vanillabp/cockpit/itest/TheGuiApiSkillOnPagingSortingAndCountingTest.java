package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import io.vanillabp.cockpit.gui.api.v1.client.model.UserTask;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskCountFilter;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskCountsRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskRetrieveMode;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksUpdateRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.Workflow;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowsUpdateRequest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the skill {@code business-cockpit-creator} promises about paging, sorting and counting, in
 * {@code references/gui-api.md}, sections "Reading page by page", "Sorting" and "Counting". Each
 * test names the sentence it checks.
 * <p>
 * The limit of 30 sort indexes per collection is checked by {@link SortPathsTest}.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheGuiApiSkillOnPagingSortingAndCountingTest extends GuiApiSkillTestBase {

  private static final String REFUSED_PATH = "The request is not valid: 'sort' may only name fields of the list or keys below 'details.'. A part of a path holds letters, digits and '_', and below 'details.' also '-'.";

  private String moduleId;
  private String token;
  private String martin;

  @BeforeEach
  void registerModuleAndLogin() {
    moduleId = unique("skill-paging");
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

  private String reportTaskDue(
      final String dueDate) {
    return reportTaskWith("\"dueDate\": \"%s\", \"details\": { \"rank\": 1 }".formatted(dueDate));
  }

  private String reportCaseWith(
      final String fields) {
    return reportCase(moduleId, """
        "detailsFulltextSearch": "%s"%s
        """.formatted(token, fields.isEmpty() ? "" : ", "
        + fields));
  }

  private List<String> taskIds(
      final UserTasksRequest request) {

    return tasklist(martin)
        .getUserTasks(request, null)
        .getBody()
        .getUserTasks()
        .stream()
        .map(UserTask::getId)
        .toList();

  }

  private HttpStatus statusOfATaskListSortedBy(
      final String sort) {

    try {
      return HttpStatus.valueOf(tasklist(martin)
          .getUserTasks(allTasksOf(token).sort(sort), null)
          .getStatusCode()
          .value());
    } catch (HttpClientErrorException e) {
      return HttpStatus.valueOf(e.getStatusCode().value());
    }

  }

  private String refusalOfATaskListSortedBy(
      final String sort) {

    final var refusal = refused(() -> tasklist(martin).getUserTasks(allTasksOf(token).sort(sort), null));
    assertThat(refusal.getStatusCode()).as(sort).isEqualTo(HttpStatus.BAD_REQUEST);
    return refusal.getResponseBodyAsString();

  }

  // Reading page by page

  @Test
  void withoutPageNumberTheFirstPageComes() {

    reportTaskDue("2027-01-01T08:00:00Z");
    reportTaskDue("2027-01-02T08:00:00Z");
    reportTaskDue("2027-01-03T08:00:00Z");

    assertThat(taskIds(allTasksOf(token).pageSize(2).pageNumber(null)))
        .containsExactlyElementsOf(taskIds(allTasksOf(token).pageSize(2).pageNumber(0)));

  }

  @Test
  void withoutSortAscendingTheServerSortsAscendingForTheListAndForTheUpdate() {

    final var third = reportTaskDue("2027-01-03T08:00:00Z");
    final var first = reportTaskDue("2027-01-01T08:00:00Z");
    final var second = reportTaskDue("2027-01-02T08:00:00Z");

    assertThat(taskIds(allTasksOf(token).sort("dueDate").sortAscending(null))).containsExactly(first, second, third);
    assertThat(tasklist(martin)
        .getUserTasksUpdate(new UserTasksUpdateRequest()
            .size(PAGE_SIZE)
            .knownUserTasksIds(List.of())
            .searchQueries(List.of(onlyRowsOf(token)))
            .mode(UserTaskRetrieveMode.ALL)
            .sort("dueDate"), null)
        .getBody()
        .getUserTasks()).extracting(UserTask::getId).containsExactly(first, second, third);

  }

  @Test
  void pageSizeHasNoDefaultAndAMissingOneIsAnswered400WhichNamesTheField() {

    final var refusal = refused(() -> tasklist(martin).getUserTasks(allTasksOf(token).pageSize(null), null));

    assertThat(refusal.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(refusal.getResponseBodyAsString()).isEqualTo("The request is not valid: 'pageSize' is missing.");
    assertThat(statusOf(() -> workflowlist(martin).getWorkflows(allCasesOf(token).pageSize(null), null, null)))
        .isEqualTo(HttpStatus.BAD_REQUEST);

  }

  @Test
  void aPageSizeBelowOneAndAPageBelowZeroAreRefusedWith400() {

    assertThat(statusOf(() -> tasklist(martin).getUserTasks(allTasksOf(token).pageSize(0), null)))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(statusOf(() -> tasklist(martin).getUserTasks(allTasksOf(token).pageNumber(-1), null)))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(statusOf(() -> workflowlist(martin).getWorkflows(allCasesOf(token).pageSize(0), null, null)))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(statusOf(() -> workflowlist(martin).getWorkflows(allCasesOf(token).pageNumber(-1), null, null)))
        .isEqualTo(HttpStatus.BAD_REQUEST);

  }

  @Test
  void thereIsNoUpperLimitOfThePageSizeNotEvenAt100000Rows() {

    assertThat(tasklist(martin).getUserTasks(allTasksOf(token).pageSize(100_000), null).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(workflowlist(martin).getWorkflows(allCasesOf(token).pageSize(100_000), null, null).getStatusCode())
        .isEqualTo(HttpStatus.OK);

  }

  @Test
  void theAnswerCarriesAPageWithNumberSizeTotalPagesAndTotalElementsCountedExactly() {

    IntStream.range(0, 3).forEach(i -> reportTaskWith(""));
    IntStream.range(0, 3).forEach(i -> reportCaseWith(""));

    final var tasks = tasklist(martin).getUserTasks(allTasksOf(token).pageSize(2).pageNumber(1), null).getBody();
    assertThat(tasks.getUserTasks()).hasSize(1);
    assertThat(tasks.getPage().getNumber()).isEqualTo(1);
    assertThat(tasks.getPage().getSize()).isEqualTo(2);
    assertThat(tasks.getPage().getTotalPages()).isEqualTo(2);
    assertThat(tasks.getPage().getTotalElements()).isEqualTo(3);

    final var cases = workflowlist(martin).getWorkflows(allCasesOf(token).pageSize(2).pageNumber(1), null, null)
        .getBody();
    assertThat(cases.getWorkflows()).hasSize(1);
    assertThat(cases.getPage().getTotalElements()).isEqualTo(3);
    assertThat(cases.getPage().getTotalPages()).isEqualTo(2);

  }

  @Test
  void theUserTasksOfACaseComeWithAPageSizeOf100ByDefault() {

    final var workflowId = reportCaseWith("");
    IntStream.range(0, 101).forEach(i -> reportTask(moduleId, workflowId, """
        "detailsFulltextSearch": "%s", "candidateUsers": [ "martin" ]
        """.formatted(token)));

    final var userTasks = workflowlist(martin)
        .getUserTasksOfWorkflow(workflowId, false, new UserTasksRequest().mode(UserTaskRetrieveMode.ALL))
        .getBody();

    assertThat(userTasks).hasSize(100);

  }

  // Sorting

  @Test
  void aSortPathNamesAFieldOfTheListOrAKeyBelowDetailsWhereTheHyphenIsAllowedToo() {

    for (final var sort : List.of("dueDate", "title.de", "assignee.sort", "details.order-id", "details.customer.name",
        "dueDate,createdAt")) {
      assertThat(statusOfATaskListSortedBy(sort)).as(sort).isEqualTo(HttpStatus.OK);
    }
    for (final var sort : List.of("createdAt", "title.en", "details.order-id")) {
      assertThat(workflowlist(martin).getWorkflows(allCasesOf(token).sort(sort), null, null).getStatusCode())
          .as(sort)
          .isEqualTo(HttpStatus.OK);
    }

  }

  @Test
  void uiUriWorkflowModuleUriAndReadAreNoFieldsOfTheListAndAreRefusedWith400AndTheMessage() {

    for (final var sort : List.of("uiUri", "workflowModuleUri", "read", "notAField")) {
      assertThat(refusalOfATaskListSortedBy(sort)).as(sort).isEqualTo(REFUSED_PATH);
    }
    for (final var sort : List.of("uiUri", "workflowModuleUri")) {
      assertThat(statusOf(() -> workflowlist(martin).getWorkflows(allCasesOf(token).sort(sort), null, null)))
          .as(sort)
          .isEqualTo(HttpStatus.BAD_REQUEST);
    }

  }

  @Test
  void aSpaceOrADollarIsAllowedNowhereAndTheHyphenOnlyBelowDetails() {

    for (final var sort : List.of("details.order id", "details.$where", "$where", "due-Date", "title.d-e")) {
      assertThat(refusalOfATaskListSortedBy(sort)).as(sort).isEqualTo(REFUSED_PATH);
    }

  }

  @Test
  void theRuleOfTheSortHoldsForTheUpdateAsWell() {

    assertThat(statusOf(() -> tasklist(martin).getUserTasksUpdate(new UserTasksUpdateRequest()
        .size(PAGE_SIZE)
        .knownUserTasksIds(List.of())
        .sort("read"), null))).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(statusOf(() -> workflowlist(martin).getWorkflowsUpdate(new WorkflowsUpdateRequest()
        .size(PAGE_SIZE)
        .knownWorkflowsIds(List.of())
        .sort("uiUri"), null, null))).isEqualTo(HttpStatus.BAD_REQUEST);

  }

  @Test
  void aSortNamesAtMostFivePathsInAtMost500Characters() {

    assertThat(statusOfATaskListSortedBy("dueDate,createdAt,title.de,title.en,taskDefinition"))
        .isEqualTo(HttpStatus.OK);
    assertThat(statusOf(() -> tasklist(martin).getUserTasks(allTasksOf(token)
        .sort("dueDate,createdAt,title.de,title.en,taskDefinition,bpmnProcessId"), null)))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(statusOf(() -> tasklist(martin).getUserTasks(allTasksOf(token)
        .sort("details."
            + "k".repeat(493)),
        null)))
        .isEqualTo(HttpStatus.BAD_REQUEST);

  }

  @Test
  void aSortWhichNamesTwoFieldsHoldingAListIsRefusedWith400AndTheMessage() {

    assertThat(refusalOfATaskListSortedBy("candidateUsers.sort,candidateGroups.sort")).isEqualTo(
        "The request is not valid: 'sort' may name only one of the fields 'candidateGroups' and 'candidateUsers' at a time, because each of them holds a list.");

    final var refusal = refused(() -> workflowlist(martin).getWorkflows(allCasesOf(token)
        .sort("accessibleToUsers.id,accessibleToGroups.id"), null, null));
    assertThat(refusal.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(refusal.getResponseBodyAsString()).contains("'accessibleToGroups' and 'accessibleToUsers'");

  }

  @Test
  void severalPathsIntoTheSameFieldHoldingAListAreSorted() {

    assertThat(statusOfATaskListSortedBy("candidateUsers.sort,candidateUsers.id")).isEqualTo(HttpStatus.OK);

  }

  @Test
  void theServerAddsDueDateCreatedAtAndIdToTheSortOfUserTasksSoTheSameQueryGivesTheSameOrder() {

    final var third = reportTaskDue("2027-01-03T08:00:00Z");
    final var first = reportTaskDue("2027-01-01T08:00:00Z");
    final var second = reportTaskDue("2027-01-02T08:00:00Z");
    final var alsoSecond = reportTaskDue("2027-01-02T08:00:00Z");

    final var sorted = taskIds(allTasksOf(token).sort("details.rank"));

    assertThat(sorted).containsExactly(first, second, alsoSecond, third);
    assertThat(taskIds(allTasksOf(token).sort("details.rank"))).containsExactlyElementsOf(sorted);

  }

  @Test
  void theServerAddsCreatedAtAndIdToTheSortOfCases() {

    final var first = reportCaseWith("\"details\": { \"rank\": 1 }");
    final var second = reportCaseWith("\"details\": { \"rank\": 1 }");
    final var third = reportCaseWith("\"details\": { \"rank\": 1 }");

    assertThat(
        workflowlist(martin).getWorkflows(allCasesOf(token).sort("details.rank"), null, null).getBody().getWorkflows())
        .extracting(Workflow::getId)
        .containsExactly(first, second, third);

  }

  @Test
  void withoutSortUserTasksComeByDueDateAndCasesByCreatedAt() {

    final var third = reportTaskDue("2027-01-03T08:00:00Z");
    final var first = reportTaskDue("2027-01-01T08:00:00Z");
    final var second = reportTaskDue("2027-01-02T08:00:00Z");
    final var firstCase = reportCaseWith("");
    final var secondCase = reportCaseWith("");

    assertThat(taskIds(allTasksOf(token))).containsExactly(first, second, third);
    assertThat(workflowlist(martin).getWorkflows(allCasesOf(token), null, null).getBody().getWorkflows())
        .extracting(Workflow::getId)
        .containsExactly(firstCase, secondCase);

  }

  @Test
  void aUserTaskWithoutADueDateAnswersNullAndComesLastWhenSortedByDueDate() {

    final var withoutDueDate = reportTaskWith("");
    final var due = reportTaskDue("2099-01-01T08:00:00Z");

    final var tasks = tasklist(martin).getUserTasks(allTasksOf(token).sort("dueDate"), null).getBody().getUserTasks();

    assertThat(tasks).extracting(UserTask::getId).containsExactly(due, withoutDueDate);
    assertThat(tasks.get(1).getDueDate()).isNull();

  }

  @Test
  void aRowWithoutAValueInAnotherFieldComesFirstWhenSortingAscending() {

    final var withAmount = reportTaskWith("\"details\": { \"amount\": 5 }");
    final var withoutAmount = reportTaskWith("");

    assertThat(taskIds(allTasksOf(token).sort("details.amount"))).containsExactly(withoutAmount, withAmount);

  }

  // Counting

  @Test
  void theCountTakesTheConditionsOfTheListAndAnswersANumberWithoutRows() {

    reportTaskWith("");
    final var endsLater = reportTaskWith("");
    final var ended = reportTaskWith("");
    endTask(moduleId, token, ended, "completed");

    final var first = tasklist(martin)
        .getUserTasks(allTasksOf(token).mode(UserTaskRetrieveMode.OPENTASKSWITHFOLLOWUP), null)
        .getBody();
    endTask(moduleId, token, endsLater, "completed");

    final var counts = tasklist(martin).countUserTasks(new UserTaskCountsRequest().filters(List.of(
        new UserTaskCountFilter()
            .key("open")
            .mode(UserTaskRetrieveMode.OPENTASKSWITHFOLLOWUP)
            .searchQueries(List.of(onlyRowsOf(token))),
        new UserTaskCountFilter()
            .key("all")
            .mode(UserTaskRetrieveMode.ALL)
            .searchQueries(List.of(onlyRowsOf(token))),
        new UserTaskCountFilter()
            .key("another module")
            .mode(UserTaskRetrieveMode.ALL)
            .searchQueries(List.of(onlyRowsOf(token)))
            .workflowModuleIds(List.of(unique("another-module"))))),
        first.getServerTimestamp()).getBody().getCounts();

    assertThat(first.getPage().getTotalElements()).isEqualTo(2);
    assertThat(counts).extracting(count -> count.getKey()
        + "="
        + count.getCount()).containsExactly("open=2", "all=3", "another module=0");

  }

}
