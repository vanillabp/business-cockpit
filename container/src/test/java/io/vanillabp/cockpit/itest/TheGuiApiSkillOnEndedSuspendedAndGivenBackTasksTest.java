package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import io.vanillabp.cockpit.gui.api.v1.client.OfficialTasklistApi;
import io.vanillabp.cockpit.gui.api.v1.client.model.FollowUpDateRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.NoteRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.Person;
import io.vanillabp.cockpit.gui.api.v1.client.model.SearchQuery;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTask;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskIds;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskRetrieveMode;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksNoteRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowRetrieveMode;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowsNoteRequest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the skill {@code business-cockpit-creator} promises about the changes the server refuses,
 * in {@code references/gui-api.md}, sections "Ended tasks", "Giving back" and "Suspended tasks
 * and cases", and the answers 409 and 400 of the table in "The endpoints". Each test names the
 * sentence it checks.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheGuiApiSkillOnEndedSuspendedAndGivenBackTasksTest extends GuiApiSkillTestBase {

  private String moduleId;
  private String token;
  private String martin;

  @BeforeEach
  void registerModuleAndLogin() {
    moduleId = unique("skill-refused");
    token = unique("token");
    registerWorkflowModule(moduleId, "http://localhost:65000/module");
    martin = loginToGui(USER_MARTIN);
  }

  private String reportTaskFor(
      final String whoSeesIt) {
    return reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%s", %s
        """.formatted(token, whoSeesIt));
  }

  private String reportEndedTaskFor(
      final String whoSeesIt) {

    final var userTaskId = reportTaskFor(whoSeesIt);
    endTask(moduleId, token, userTaskId, "completed");
    return userTaskId;

  }

  private OfficialTasklistApi tasks() {
    return tasklist(martin);
  }

  private UserTask stored(
      final String userTaskId) {
    return tasks().getUserTask(userTaskId, null).getBody();
  }

  private static String assigneeOf(
      final UserTask userTask) {
    return userTask.getAssignee() == null ? null : userTask.getAssignee().getId();
  }

  private static List<String> candidatesOf(
      final UserTask userTask) {
    return userTask.getCandidateUsers() == null
        ? List.of()
        : userTask.getCandidateUsers().stream().map(Person::getId).toList();
  }

  private static UserTaskIds ids(
      final String... userTaskIds) {
    return new UserTaskIds().userTaskIds(List.of(userTaskIds));
  }

  private static FollowUpDateRequest tomorrow() {
    return new FollowUpDateRequest()
        .timestamp(OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).truncatedTo(ChronoUnit.MINUTES));
  }

  // Ended tasks

  @Test
  void everyChangeOfAnEndedTaskIsAnswered409AndWritesNothing() {

    final var userTaskId = reportEndedTaskFor("\"assignee\": \"martin\", \"candidateUsers\": [ \"martin\" ]");

    final List<ThrowingCallable> changes = List.of(
        () -> tasks().claimTask(userTaskId, null),
        () -> tasks().claimTask(userTaskId, true),
        () -> tasks().assignTask(userTaskId, null, USER_PETRA),
        () -> tasks().assignTask(userTaskId, true, USER_MARTIN),
        () -> tasks().setFollowUpDate(userTaskId, tomorrow()),
        () -> tasks().setUserTaskNote(userTaskId, new NoteRequest().text("a note")));
    for (final var change : changes) {
      assertThat(statusOf(change)).isEqualTo(HttpStatus.CONFLICT);
    }

    final var userTask = stored(userTaskId);
    assertThat(assigneeOf(userTask)).isEqualTo(USER_MARTIN);
    assertThat(candidatesOf(userTask)).containsExactly(USER_MARTIN);
    assertThat(userTask.getFollowUpDate()).isNull();
    assertThat(userTask.getNote()).isNull();

  }

  @Test
  void theNoteOfACaseThatHasEndedIsRefusedWith409() {

    final var workflowId = reportCase(moduleId, "\"detailsFulltextSearch\": \"%s\"".formatted(token));
    endCase(moduleId, token, workflowId, "completed");

    assertThat(statusOf(() -> workflowlist(martin).setWorkflowNote(workflowId, new NoteRequest().text("a note"))))
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(statusOf(() -> workflowlist(martin).setWorkflowsNote(new WorkflowsNoteRequest()
        .workflowIds(List.of(workflowId))
        .text("a note")))).isEqualTo(HttpStatus.CONFLICT);
    assertThat(workflowlist(martin).getWorkflow(workflowId).getBody().getNote()).isNull();

  }

  @Test
  void theListFormIsAllOrNothingWhenOneOfTheTasksTheUserMaySeeHasEnded() {

    final var open = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var ended = reportEndedTaskFor("\"candidateUsers\": [ \"martin\" ]");

    assertThat(statusOf(() -> tasks().claimTasks(ids(open, ended), null))).isEqualTo(HttpStatus.CONFLICT);
    assertThat(statusOf(() -> tasks().setUserTasksNote(new UserTasksNoteRequest()
        .userTaskIds(List.of(open, ended))
        .text("a note")))).isEqualTo(HttpStatus.CONFLICT);

    final var userTask = stored(open);
    assertThat(assigneeOf(userTask)).isNull();
    assertThat(userTask.getNote()).isNull();

  }

  @Test
  void idsThisUserMayNotSeeAreLeftOutOfTheListFormWithoutAWord() {

    final var open = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var endedForPetra = reportEndedTaskFor("\"candidateUsers\": [ \"petra\" ]");

    assertThat(tasks().claimTasks(ids(open, endedForPetra), null).getStatusCode()).isEqualTo(HttpStatus.OK);

    assertThat(assigneeOf(stored(open))).isEqualTo(USER_MARTIN);

  }

  @Test
  void aTaskThisUserMayNotSeeOrWhichDoesNotExistGets404AndOnlyAVisibleEndedTaskGets409() {

    final var endedForPetra = reportEndedTaskFor("\"candidateUsers\": [ \"petra\" ]");
    final var ended = reportEndedTaskFor("\"candidateUsers\": [ \"martin\" ]");

    assertThat(statusOf(() -> tasks().claimTask(endedForPetra, null))).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(statusOf(() -> tasks().claimTask(unique("unknown"), null))).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(statusOf(() -> tasks().claimTask(ended, null))).isEqualTo(HttpStatus.CONFLICT);

  }

  @Test
  void markAsReadAndMarkAsUnreadStillWorkForAnEndedTaskForOneTaskAndForAList() {

    final var one = reportEndedTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var another = reportEndedTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var opened = reportEndedTaskFor("\"candidateUsers\": [ \"martin\" ]");

    assertThat(tasks().markTaskAsRead(one, null).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(tasks().markTasksAsRead(ids(another), null).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(tasks().getUserTask(opened, true).getBody().getRead()).isNotNull();
    assertThat(stored(one).getRead()).isNotNull();
    assertThat(stored(another).getRead()).isNotNull();

    assertThat(tasks().markTaskAsRead(one, true).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(tasks().markTasksAsRead(ids(another), true).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(stored(one).getRead()).isNull();
    assertThat(stored(another).getRead()).isNull();

  }

  @Test
  void the409OfClaimAndUnclaimCarriesAPlainTextBodyWhichSaysThatTheTaskHasEnded() {

    final var ended = reportEndedTaskFor("\"assignee\": \"martin\", \"candidateUsers\": [ \"martin\" ]");

    for (final var unclaim : new Boolean[]{
        null, true
    }) {
      final var refusal = refused(() -> tasks().claimTask(ended, unclaim));
      assertThat(refusal.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
      assertThat(refusal.getResponseHeaders().getContentType().isCompatibleWith(MediaType.TEXT_PLAIN)).isTrue();
      assertThat(refusal.getResponseBodyAsString()).contains("ended");
    }

  }

  @Test
  void assigningAUserTheCockpitDoesNotKnowIsAnswered400() {

    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");

    assertThat(statusOf(() -> tasks().assignTask(userTaskId, null, unique("nobody"))))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(statusOf(() -> tasks().assignTasks(ids(userTaskId), null, unique("nobody"))))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(candidatesOf(stored(userTaskId))).containsExactly(USER_MARTIN);

  }

  // Giving back

  @Test
  void givingBackATaskWhichAnotherUserClaimedIsAnswered400AndWritesNothing() {

    final var userTaskId = reportTaskFor("\"assignee\": \"petra\", \"candidateUsers\": [ \"martin\", \"petra\" ]");

    assertThat(statusOf(() -> tasks().claimTask(userTaskId, true))).isEqualTo(HttpStatus.BAD_REQUEST);

    assertThat(assigneeOf(stored(userTaskId))).isEqualTo(USER_PETRA);

  }

  @Test
  void theListFormOfGivingBackIsAllOrNothingAndLeavesOutIdsThisUserMayNotSee() {

    final var own = reportTaskFor("\"assignee\": \"martin\", \"candidateUsers\": [ \"martin\", \"petra\" ]");
    final var ofPetra = reportTaskFor("\"assignee\": \"petra\", \"candidateUsers\": [ \"martin\", \"petra\" ]");
    final var hiddenOfPetra = reportTaskFor("\"assignee\": \"petra\", \"candidateUsers\": [ \"petra\" ]");

    assertThat(statusOf(() -> tasks().claimTasks(ids(own, ofPetra), true))).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(assigneeOf(stored(own))).isEqualTo(USER_MARTIN);

    assertThat(tasks().claimTasks(ids(own, hiddenOfPetra), true).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(assigneeOf(stored(own))).isNull();

  }

  @Test
  void givingBackATaskWithoutAnAssigneeIsAnswered200AndChangesNothing() {

    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");

    assertThat(tasks().claimTask(userTaskId, true).getStatusCode()).isEqualTo(HttpStatus.OK);

    final var userTask = stored(userTaskId);
    assertThat(assigneeOf(userTask)).isNull();
    assertThat(candidatesOf(userTask)).containsExactly(USER_MARTIN);

  }

  @Test
  void givingBackAnswers404ThenThe409OfAnEndedTaskThen400() {

    final var hidden = reportTaskFor("\"assignee\": \"petra\", \"candidateUsers\": [ \"petra\" ]");
    final var ended = reportEndedTaskFor("\"assignee\": \"petra\", \"candidateUsers\": [ \"martin\", \"petra\" ]");
    final var claimed = reportTaskFor("\"assignee\": \"petra\", \"candidateUsers\": [ \"martin\", \"petra\" ]");

    assertThat(statusOf(() -> tasks().claimTask(hidden, true))).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(statusOf(() -> tasks().claimTask(ended, true))).isEqualTo(HttpStatus.CONFLICT);
    assertThat(statusOf(() -> tasks().claimTask(claimed, true))).isEqualTo(HttpStatus.BAD_REQUEST);

  }

  @Test
  void the400OfGivingBackCarriesAPlainTextBodyWhichSaysThatAnotherUserClaimedTheTaskAndNamesNoUser() {

    final var userTaskId = reportTaskFor("\"assignee\": \"petra\", \"candidateUsers\": [ \"martin\", \"petra\" ]");

    final var refusal = refused(() -> tasks().claimTask(userTaskId, true));

    assertThat(refusal.getResponseHeaders().getContentType().isCompatibleWith(MediaType.TEXT_PLAIN)).isTrue();
    assertThat(refusal.getResponseBodyAsString()).contains("another user").doesNotContain(USER_PETRA);

  }

  @Test
  void givingBackATaskWhichThenLeavesTheListItWasGivenBackFromIsStillAnswered200() {

    final var userTaskId = reportTaskFor(
        "\"assignee\": \"martin\", \"candidateGroups\": [ \"%s\" ]".formatted(GROUP_OF_MARTIN));
    final var own = client(martin, OWN_TASKS, OfficialTasklistApi.class);

    assertThat(own.claimTask(userTaskId, true).getStatusCode()).isEqualTo(HttpStatus.OK);

    assertThat(own.getUserTasks(allTasksOf(token), null).getBody().getUserTasks()).isEmpty();

  }

  // Suspended tasks and cases

  @Test
  void claimUnclaimAssignAndUnassignOfASuspendedTaskAreAnswered409AndWriteNothing() {

    final var userTaskId = reportTaskFor("\"assignee\": \"martin\", \"candidateUsers\": [ \"martin\" ]");
    suspensionOfTask(userTaskId, "suspended");

    final List<ThrowingCallable> changes = List.of(
        () -> tasks().claimTask(userTaskId, null),
        () -> tasks().claimTask(userTaskId, true),
        () -> tasks().assignTask(userTaskId, null, USER_PETRA),
        () -> tasks().assignTask(userTaskId, true, USER_MARTIN));
    for (final var change : changes) {
      assertThat(statusOf(change)).isEqualTo(HttpStatus.CONFLICT);
    }

    final var userTask = stored(userTaskId);
    assertThat(assigneeOf(userTask)).isEqualTo(USER_MARTIN);
    assertThat(candidatesOf(userTask)).containsExactly(USER_MARTIN);

  }

  @Test
  void theListFormChangesNoTaskWhenOneOfThemIsSuspended() {

    final var open = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var suspended = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    suspensionOfTask(suspended, "suspended");

    assertThat(statusOf(() -> tasks().claimTasks(ids(open, suspended), null))).isEqualTo(HttpStatus.CONFLICT);
    assertThat(statusOf(() -> tasks().assignTasks(ids(open, suspended), null, USER_PETRA)))
        .isEqualTo(HttpStatus.CONFLICT);

    final var userTask = stored(open);
    assertThat(assigneeOf(userTask)).isNull();
    assertThat(candidatesOf(userTask)).containsExactly(USER_MARTIN);

  }

  @Test
  void theFollowUpDateTheNoteAndMarkAsReadAndUnreadStillWorkForASuspendedTask() {

    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    suspensionOfTask(userTaskId, "suspended");
    final var followUp = tomorrow();

    assertThat(tasks().setFollowUpDate(userTaskId, followUp).getBody().getFollowUpDate())
        .isAtSameInstantAs(followUp.getTimestamp());
    assertThat(tasks().setUserTaskNote(userTaskId, new NoteRequest().text("a note")).getBody().getNote())
        .isEqualTo("a note");
    assertThat(tasks().markTaskAsRead(userTaskId, null).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(stored(userTaskId).getRead()).isNotNull();
    assertThat(tasks().markTaskAsRead(userTaskId, true).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(stored(userTaskId).getRead()).isNull();

  }

  @Test
  void aSuspendedTaskAndCaseCarrySuspendedAtAndSuspendedByAndSuspendedAtIsGoneAfterTheActivation() {

    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var workflowId = reportCase(moduleId, "\"detailsFulltextSearch\": \"%s\"".formatted(token));

    suspensionOfTask(userTaskId, "suspended");
    suspensionOfCase(workflowId, "suspended");
    assertThat(stored(userTaskId).getSuspendedAt()).isNotNull();
    assertThat(stored(userTaskId).getSuspendedBy()).isEqualTo("olivia");
    final var suspendedCase = workflowlist(martin).getWorkflow(workflowId).getBody();
    assertThat(suspendedCase.getSuspendedAt()).isNotNull();
    assertThat(suspendedCase.getSuspendedBy()).isEqualTo("olivia");

    suspensionOfTask(userTaskId, "activated");
    suspensionOfCase(workflowId, "activated");
    assertThat(stored(userTaskId).getSuspendedAt()).isNull();
    assertThat(workflowlist(martin).getWorkflow(workflowId).getBody().getSuspendedAt()).isNull();

  }

  @Test
  void aSuspendedTaskStaysInTheListsAndASuspendedCaseIsInProgress() {

    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var workflowId = reportCase(moduleId, "\"detailsFulltextSearch\": \"%s\"".formatted(token));
    suspensionOfTask(userTaskId, "suspended");
    suspensionOfCase(workflowId, "suspended");

    for (final var mode : List.of(UserTaskRetrieveMode.ALL, UserTaskRetrieveMode.OPENTASKSWITHFOLLOWUP,
        UserTaskRetrieveMode.OPENTASKSWITHOUTFOLLOWUP)) {
      assertThat(tasks().getUserTasks(allTasksOf(token).mode(mode), null).getBody().getUserTasks())
          .as(mode.getValue())
          .extracting(UserTask::getId)
          .containsExactly(userTaskId);
    }
    assertThat(workflowlist(martin)
        .getWorkflows(allCasesOf(token).mode(WorkflowRetrieveMode.INPROGRESS), null, null)
        .getBody()
        .getWorkflows()).extracting(workflow -> workflow.getId()).containsExactly(workflowId);

  }

  @Test
  void bothListsCanBeSortedAndFilteredBySuspendedAt() {

    assertThat(tasks().getUserTasks(allTasksOf(token).sort("suspendedAt"), null).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(workflowlist(martin).getWorkflows(allCasesOf(token).sort("suspendedAt"), null, null).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    final var bySuspension = allTasksOf(token).searchQueries(List.of(onlyRowsOf(token), new SearchQuery()
        .path("suspendedAt")
        .query("2026")));
    assertThat(tasks().getUserTasks(bySuspension, null).getStatusCode()).isEqualTo(HttpStatus.OK);

  }

  @Test
  void aTaskCancelledWhileItWasSuspendedKeepsSuspendedAtAfterItsEnd() {

    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    suspensionOfTask(userTaskId, "suspended");
    endTask(moduleId, token, userTaskId, "cancelled");

    final var userTask = stored(userTaskId);
    assertThat(userTask.getEndedAt()).isNotNull();
    assertThat(userTask.getSuspendedAt()).isNotNull();

  }

}
