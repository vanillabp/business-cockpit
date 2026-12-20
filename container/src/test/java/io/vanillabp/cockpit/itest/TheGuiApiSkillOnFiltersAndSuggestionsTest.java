package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpStatus;

import io.vanillabp.cockpit.gui.api.v1.client.model.KwicRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.KwicResult;
import io.vanillabp.cockpit.gui.api.v1.client.model.NoteRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.SearchQuery;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTask;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskCountFilter;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskCountsRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskRetrieveMode;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksUpdateRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.Workflow;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowCountFilter;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowCountsRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowRetrieveMode;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowsRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowsUpdateRequest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the skill {@code business-cockpit-creator} promises about filters and the suggestions of a
 * search field, in {@code references/gui-api.md}, sections "Filtering over reported business
 * data" and "Suggestions for a search field". Each test names the sentence it checks.
 * <p>
 * The tests of this class isolate their rows by a workflow module of their own instead of a
 * token, because two filters without a path are joined with OR.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheGuiApiSkillOnFiltersAndSuggestionsTest extends GuiApiSkillTestBase {

  private String moduleId;
  private String martin;

  @BeforeEach
  void registerModuleAndLogin() {
    moduleId = unique("skill-filters");
    registerWorkflowModule(moduleId, "http://localhost:65000/module");
    martin = loginToGui(USER_MARTIN);
  }

  /** A word no other test reports, of letters only, so the suggestions find it as one word. */
  private static String uniqueWord() {
    final var letters = new StringBuilder("w");
    UUID
        .randomUUID()
        .toString()
        .replace("-", "")
        .chars()
        .limit(10)
        .map(hexDigit -> 'a' + Character.digit(hexDigit, 16))
        .forEach(letter -> letters.append((char) letter));
    return letters.toString();
  }

  private String reportTaskWith(
      final String fulltext,
      final String fields) {
    return reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%s", "candidateUsers": [ "martin" ]%s
        """.formatted(fulltext, fields.isEmpty() ? "" : ", "
        + fields));
  }

  private static SearchQuery on(
      final String path,
      final String query) {
    return new SearchQuery().path(path).query(query);
  }

  private static SearchQuery inTheFullText(
      final String query) {
    return new SearchQuery().query(query);
  }

  private UserTasksRequest tasksOfTheModule(
      final SearchQuery... filters) {

    return new UserTasksRequest()
        .pageNumber(0)
        .pageSize(PAGE_SIZE)
        .mode(UserTaskRetrieveMode.ALL)
        .workflowModuleIds(List.of(moduleId))
        .searchQueries(List.of(filters));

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

  private List<String> suggestions(
      final String query,
      final String path,
      final SearchQuery... filters) {

    return tasklist(martin)
        .getUserTaskKwicResults(new KwicRequest().searchQueries(List.of(filters)), null, path, query)
        .getBody()
        .getResult()
        .stream()
        .map(result -> result.getItem()
            + "="
            + result.getCount())
        .toList();

  }

  // Filtering over reported business data

  @Test
  void aFilterWithoutPathSearchesTheFullTextAndTheNoteAndNothingElse() {

    final var word = uniqueWord();
    final var inTheFullText = reportTaskWith("first "
        + word, "");
    final var inTheNote = reportTaskWith("second", "");
    tasklist(martin).setUserTaskNote(inTheNote, new NoteRequest().text("about "
        + word));
    reportTaskWith("third", "\"details\": { \"remark\": \"%s\" }".formatted(word));

    assertThat(taskIds(tasksOfTheModule(inTheFullText(word)))).containsExactlyInAnyOrder(inTheFullText, inTheNote);

  }

  @Test
  void aFilterPathOutsideTheRuleOfTheSortIsRefusedWith400AndTheMessage() {

    final var refusal = refused(() -> tasklist(martin).getUserTasks(tasksOfTheModule(on("uiUri", "x")), null));

    assertThat(refusal.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(refusal.getResponseBodyAsString()).isEqualTo(
        "The request is not valid: 'searchQueries.path' may only name fields of the list or keys below 'details.'. A part of a path holds letters, digits and '_', and below 'details.' also '-'.");

  }

  @Test
  void theQueryIsPlainTextSoADotOrAParenthesisFindsExactlyThatCharacterAnywhereInAValue() {

    final var withDot = reportTaskWith("version 1.5", "");
    reportTaskWith("version 125", "");
    final var withParenthesis = reportTaskWith("note (draft)", "");
    final var ordinary = reportTaskWith("ordinary", "");

    assertThat(taskIds(tasksOfTheModule(inTheFullText(".")))).containsExactly(withDot);
    assertThat(taskIds(tasksOfTheModule(inTheFullText("(")))).containsExactly(withParenthesis);
    assertThat(taskIds(tasksOfTheModule(inTheFullText("rdina")))).containsExactly(ordinary);

  }

  @Test
  void caseInsensitiveSwitchesOnTheOptionIAndOtherwiseUpperAndLowerCaseAreToldApart() {

    final var meier = reportTaskWith("Meier", "");

    assertThat(taskIds(tasksOfTheModule(inTheFullText("meier")))).isEmpty();
    assertThat(taskIds(tasksOfTheModule(inTheFullText("meier").caseInsensitive(true)))).containsExactly(meier);
    assertThat(taskIds(tasksOfTheModule(inTheFullText("Meier")))).containsExactly(meier);

  }

  @Test
  void entriesWithDifferentPathsAreJoinedWithAndAndEntriesWithTheSamePathOrWithoutPathWithOrInTheListTheUpdateTheCountAndTheSuggestions() {

    final var annaInWien = reportTaskWith("alpha", "\"details\": { \"name\": \"Anna\", \"city\": \"Wien\" }");
    final var bertInGraz = reportTaskWith("beta", "\"details\": { \"name\": \"Bert\", \"city\": \"Graz\" }");
    final var carlInWien = reportTaskWith("gamma", "\"details\": { \"name\": \"Carl\", \"city\": \"Wien\" }");
    final var filters = new SearchQuery[]{
        on("details.name", "Anna"), on("details.name", "Bert"), on("details.city", "Wien")
    };

    assertThat(taskIds(tasksOfTheModule(filters))).containsExactly(annaInWien);
    assertThat(taskIds(tasksOfTheModule(on("details.name", "Anna"), on("details.name", "Bert"))))
        .containsExactlyInAnyOrder(annaInWien, bertInGraz);
    assertThat(taskIds(tasksOfTheModule(inTheFullText("alpha"), inTheFullText("gamma"))))
        .containsExactlyInAnyOrder(annaInWien, carlInWien);

    assertThat(tasklist(martin)
        .getUserTasksUpdate(new UserTasksUpdateRequest()
            .size(PAGE_SIZE)
            .knownUserTasksIds(List.of())
            .mode(UserTaskRetrieveMode.ALL)
            .workflowModuleIds(List.of(moduleId))
            .searchQueries(List.of(filters)), null)
        .getBody()
        .getUserTasks()).extracting(UserTask::getId).containsExactly(annaInWien);
    assertThat(tasklist(martin)
        .countUserTasks(new UserTaskCountsRequest().filters(List.of(new UserTaskCountFilter()
            .key("filtered")
            .mode(UserTaskRetrieveMode.ALL)
            .workflowModuleIds(List.of(moduleId))
            .searchQueries(List.of(filters)))), null)
        .getBody()
        .getCounts()
        .get(0)
        .getCount()).isEqualTo(1);
    assertThat(tasklist(martin)
        .getUserTaskKwicResults(new KwicRequest()
            .workflowModuleIds(List.of(moduleId))
            .searchQueries(List.of(filters)), null, "details.city", "Wien")
        .getBody()
        .getResult()).extracting(KwicResult::getCount).containsExactly(1);

  }

  @Test
  void businessIdsIsAnExactMatchOnTheBusinessIdInTheListTheUpdateAndTheCount() {

    final var businessId = unique("B");
    final var exact = reportCase(moduleId,
        "\"detailsFulltextSearch\": \"x\", \"businessId\": \"%s\"".formatted(businessId));
    reportCase(moduleId, "\"detailsFulltextSearch\": \"x\", \"businessId\": \"%s0\"".formatted(businessId));
    final var businessIds = List.of(businessId);

    assertThat(workflowlist(martin)
        .getWorkflows(new WorkflowsRequest()
            .pageNumber(0)
            .pageSize(PAGE_SIZE)
            .mode(WorkflowRetrieveMode.ALL)
            .businessIds(businessIds), null, null)
        .getBody()
        .getWorkflows()).extracting(Workflow::getId).containsExactly(exact);
    assertThat(workflowlist(martin)
        .getWorkflowsUpdate(new WorkflowsUpdateRequest()
            .size(PAGE_SIZE)
            .knownWorkflowsIds(List.of())
            .mode(WorkflowRetrieveMode.ALL)
            .businessIds(businessIds), null, null)
        .getBody()
        .getWorkflows()).extracting(Workflow::getId).containsExactly(exact);
    assertThat(workflowlist(martin)
        .countWorkflows(new WorkflowCountsRequest().filters(List.of(new WorkflowCountFilter()
            .key("exact")
            .mode(WorkflowRetrieveMode.ALL)
            .businessIds(businessIds))), null)
        .getBody()
        .getCounts()
        .get(0)
        .getCount()).isEqualTo(1);

  }

  @Test
  void workflowModuleIdsLimitsTheListsAnEmptyListLimitsNothingAndTheTasksOfACaseIgnoreIt() {

    final var token = unique("token");
    final var otherModuleId = unique("skill-filters-other");
    registerWorkflowModule(otherModuleId, "http://localhost:65000/other");
    final var workflowId = reportCase(moduleId, "\"detailsFulltextSearch\": \"%s\"".formatted(token));
    final var inThisModule = reportTask(moduleId, workflowId, """
        "detailsFulltextSearch": "%s", "candidateUsers": [ "martin" ]
        """.formatted(token));
    final var inTheOtherModule = reportTask(otherModuleId, unique("case"), """
        "detailsFulltextSearch": "%s", "candidateUsers": [ "martin" ]
        """.formatted(token));

    assertThat(taskIds(allTasksOf(token).workflowModuleIds(List.of(otherModuleId)))).containsExactly(inTheOtherModule);
    assertThat(taskIds(allTasksOf(token).workflowModuleIds(List.of())))
        .containsExactlyInAnyOrder(inThisModule, inTheOtherModule);
    assertThat(workflowlist(martin)
        .getWorkflows(allCasesOf(token).workflowModuleIds(List.of(otherModuleId)), null, null)
        .getBody()
        .getWorkflows()).isEmpty();
    assertThat(workflowlist(martin)
        .getUserTasksOfWorkflow(workflowId, false, new UserTasksRequest()
            .mode(UserTaskRetrieveMode.ALL)
            .workflowModuleIds(List.of(otherModuleId)))
        .getBody()).extracting(UserTask::getId).containsExactly(inThisModule);

  }

  // Suggestions for a search field

  @Test
  void belowThreeCharactersTheAnswerIsEmptyAndNoError() {

    final var word = uniqueWord();
    reportTaskWith(word, "");

    assertThat(suggestions(word.substring(0, 2), null)).isEmpty();
    assertThat(suggestions(word.substring(0, 3), null)).contains(word
        + "=1");

  }

  @Test
  void theSuggestionsAreAlwaysCaseInsensitive() {

    final var word = uniqueWord();
    reportTaskWith(word, "");

    assertThat(suggestions(word.toUpperCase(Locale.ROOT), null)).containsExactly(word
        + "=1");

  }

  @Test
  void theAnswerHasAtMost21EntriesTheMostFrequentFirstAndForTheSameCountAlphabeticalWithUpperCaseFirst() {

    final var prefix = uniqueWord();
    final var words = new ArrayList<String>();
    words.add(String.join(" ", prefix
        + "often",
        prefix
            + "often",
        prefix
            + "often"));
    words.add(prefix
        + "twice "
        + prefix
        + "twice");
    IntStream.range(10, 35).forEach(i -> words.add(prefix
        + "once"
        + i));
    final var upperCase = prefix.toUpperCase(Locale.ROOT)
        + "once";
    words.add(upperCase);
    reportTaskWith(String.join(" ", words), "");

    final var found = suggestions(prefix, null);

    assertThat(found).hasSize(21);
    assertThat(found.subList(0, 4)).containsExactly(
        prefix
            + "often=3",
        prefix
            + "twice=2",
        upperCase
            + "=1",
        prefix
            + "once10=1");
    assertThat(found.subList(3, 21)).isSorted();

  }

  @Test
  void theCountCountsOccurrencesOfTheWordNotRows() {

    final var word = uniqueWord();
    reportTaskWith(word
        + " "
        + word, "");
    reportTaskWith(word, "");

    assertThat(suggestions(word, null)).containsExactly(word
        + "=3");

  }

  @Test
  void theSuggestionsKeepToTheVisibilityAndTheSearchQueriesAndLookAtOpenTasksAndActiveCasesOnly() {

    final var prefix = uniqueWord();
    reportTaskWith(prefix
        + "open", "\"details\": { \"kind\": \"loan\" }");
    reportTaskWith(prefix
        + "filtered", "\"details\": { \"kind\": \"lease\" }");
    reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%shidden", "candidateUsers": [ "petra" ], "details": { "kind": "loan" }
        """.formatted(prefix));
    final var ended = reportTaskWith(prefix
        + "ended", "\"details\": { \"kind\": \"loan\" }");
    endTask(moduleId, prefix
        + "ended", ended, "completed");
    reportCase(moduleId, "\"detailsFulltextSearch\": \"%sactive\"".formatted(prefix));
    final var done = reportCase(moduleId, "\"detailsFulltextSearch\": \"%sdone\"".formatted(prefix));
    endCase(moduleId, prefix
        + "done", done, "completed");

    assertThat(suggestions(prefix, null, on("details.kind", "loan"))).containsExactly(prefix
        + "open=1");
    assertThat(workflowlist(martin)
        .getKwicResults(new KwicRequest(), null, null, prefix)
        .getBody()
        .getResult()
        .stream()
        .map(KwicResult::getItem)
        .collect(Collectors.toList())).containsExactly(prefix
            + "active");

  }

  @Test
  void aPathOutsideTheRuleOfTheSortIsAnswered400AndTheMessageNamesPath() {

    final var refusal = refused(() -> suggestions("abc", "uiUri"));

    assertThat(refusal.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(refusal.getResponseBodyAsString()).contains("'path'");
    assertThat(statusOf(() -> suggestions("abc", null, on("uiUri", "x")))).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(statusOf(() -> workflowlist(martin).getKwicResults(new KwicRequest(), null, "uiUri", "abc")))
        .isEqualTo(HttpStatus.BAD_REQUEST);

  }

}
