package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import io.vanillabp.cockpit.gui.api.v1.client.OfficialTasklistApi;
import io.vanillabp.cockpit.gui.api.v1.client.model.Group;
import io.vanillabp.cockpit.gui.api.v1.client.model.NoteRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.Person;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTask;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskIds;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksNoteRequest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the skill {@code business-cockpit-creator} promises about the OpenAPI files, the login and
 * the endpoints, in {@code references/gui-api.md}, sections "Generating the client", "Protection
 * and login" and "The endpoints". Each test names the sentence it checks.
 * <p>
 * The section "Staying logged in" is checked by {@link ALoginIsRenewedWhileItIsUsedTest}, which
 * needs a short lifetime of the login and so a context of its own.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheGuiApiSkillOnLoginAndEndpointsTest extends GuiApiSkillTestBase {

  private String moduleId;
  private String token;
  private String martin;

  @BeforeEach
  void registerModuleAndLogin() {
    moduleId = unique("skill-login");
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

  private List<String> idsOfTheList(
      final OfficialTasklistApi list) {

    return list
        .getUserTasks(allTasksOf(token), null)
        .getBody()
        .getUserTasks()
        .stream()
        .map(UserTask::getId)
        .toList();

  }

  @Test
  void theOfficialGuiApiShipsAsV1YamlInItsServerJarAndTheCockpitsOwnFileAsApiGuiV1YamlInTheJarOfTheLibrary() throws Exception {

    final var classLoader = getClass().getClassLoader();

    assertThat(Collections.list(classLoader.getResources("v1.yaml")))
        .anyMatch(file -> file.toString().contains("official-gui-api"));
    assertThat(Collections.list(classLoader.getResources("api/gui/v1.yaml")))
        .anyMatch(file -> file.toString().contains("business-cockpit"));

  }

  @Test
  void theFilesBelowAssetsAndStaticStayOpenWithoutALogin() {

    for (final var path : List.of("/assets/index-1a2b3c.js", "/static/logo.svg")) {
      final var answer = send(HttpRequest.newBuilder(URI.create(url(path))).GET().build());
      assertThat(answer.statusCode()).as(path).isNotEqualTo(HttpStatus.UNAUTHORIZED.value());
    }

  }

  @Test
  void appInfoNeedsNoUser() {

    final var answer = send(HttpRequest
        .newBuilder(URI.create(url(ALL_TASKS
            + "/app/info")))
        .GET()
        .build());

    assertThat(answer.statusCode()).isEqualTo(HttpStatus.OK.value());
    assertThat(json(answer).read("$.titleShort", String.class)).isNotBlank();

  }

  @Test
  void currentUserAnswersTheUserWithTheirGroups() {

    final var user = currentUser(martin).currentUser().getBody();

    assertThat(user.getId()).isEqualTo(USER_MARTIN);
    assertThat(user.getGroups()).extracting(Group::getId).contains(GROUP_OF_MARTIN);

  }

  @Test
  void theRequestWhichLogsInIsAnsweredWithoutAUserAndOnlyItsAnswerCarriesTheCookie() {

    final var answer = send(HttpRequest
        .newBuilder(URI.create(url(ALL_TASKS
            + "/app/current-user")))
        .header(HttpHeaders.AUTHORIZATION, basicAuth(USER_MARTIN, GUI_PASSWORD))
        .GET()
        .build());

    assertThat(answer.statusCode()).isEqualTo(HttpStatus.OK.value());
    assertThat(answer.body()).isEmpty();
    assertThat(answer.headers().allValues(HttpHeaders.SET_COOKIE)).anyMatch(cookie -> cookie.startsWith("bc="));

  }

  @Test
  void aRequestOfTheGuiApiWithoutALoginIsAnswered401AndNotRedirected() {

    final var refusal = refused(() -> tasklist(null).getUserTasks(allTasksOf(token), null));

    assertThat(refusal.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(refusal.getResponseHeaders().getLocation()).isNull();

  }

  @Test
  void aRequestBelowWmWithoutALoginIsAnswered401AndNotRedirected() {

    final var answer = send(HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + "/remoteEntry.js")))
        .GET()
        .build());

    assertThat(answer.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
    assertThat(answer.headers().firstValue(HttpHeaders.LOCATION)).isEmpty();

  }

  @Test
  void logoutDeletesTheCookie() {

    final var answer = send(HttpRequest
        .newBuilder(URI.create(url("/logout")))
        .header(HttpHeaders.COOKIE, martin)
        .GET()
        .build());

    assertThat(answer.headers().allValues(HttpHeaders.SET_COOKIE))
        .anyMatch(cookie -> cookie
            .startsWith("bc=;") && (cookie.contains("Max-Age=0") || cookie.contains("Expires=Thu, 01 Jan 1970")));

  }

  @Test
  void theBasePathCurrentUserReturnsTheTasksAssignedToTheUserAndTheTasksNamingTheUserAsCandidate() {

    final var assigned = reportTaskFor("\"assignee\": \"martin\"");
    final var candidate = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var ofTheGroup = reportTaskFor("\"candidateGroups\": [ \"%s\" ]".formatted(GROUP_OF_MARTIN));

    final var own = idsOfTheList(client(martin, OWN_TASKS, OfficialTasklistApi.class));

    assertThat(own).containsExactlyInAnyOrder(assigned, candidate);
    assertThat(idsOfTheList(tasklist(martin))).contains(ofTheGroup);

  }

  @Test
  void theBasePathUserRolesReturnsWhatTheGroupsMayClaimAndNobodyIsAssignedTo() {

    final var free = reportTaskFor("\"candidateGroups\": [ \"%s\" ]".formatted(GROUP_OF_MARTIN));
    reportTaskFor("\"candidateGroups\": [ \"%s\" ], \"assignee\": \"martin\"".formatted(GROUP_OF_MARTIN));
    reportTaskFor("\"candidateUsers\": [ \"martin\" ]");

    final var ofTheGroups = idsOfTheList(client(martin, GROUP_TASKS, OfficialTasklistApi.class));

    assertThat(ofTheGroups).containsExactly(free);

  }

  @Test
  void theEndpointsOfTheCockpitsOwnFileExistOnlyBelowTheFirstBasePath() {

    for (final var basePath : List.of(OWN_TASKS, GROUP_TASKS)) {
      for (final var path : List.of("/app/info", "/app/current-user/group-hierarchy", "/app/current-user/settings/x",
          "/updates")) {
        final var answer = send(HttpRequest
            .newBuilder(URI.create(url(basePath + path)))
            .header(HttpHeaders.COOKIE, martin)
            .GET()
            .build());
        assertThat(answer.statusCode()).as(basePath + path).isEqualTo(HttpStatus.NOT_FOUND.value());
      }
    }

  }

  @Test
  void postUserSearchesTheUsersToProposeATaskTo() {

    assertThat(tasklist(martin).findUsers("Huber", 10).getBody().getUsers())
        .extracting(Person::getId)
        .containsExactly(USER_PETRA);

  }

  @Test
  void theListFormNamesAtMost1000IdsAndMoreAreAnswered400() {

    final var ids = IntStream.rangeClosed(0, 1000).mapToObj(i -> unique("id")).toList();

    assertThat(statusOf(() -> tasklist(martin).claimTasks(new UserTaskIds().userTaskIds(ids), null)))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(tasklist(martin).claimTasks(new UserTaskIds().userTaskIds(ids.subList(0, 1000)), null).getStatusCode())
        .isEqualTo(HttpStatus.OK);

  }

  @Test
  void aNoteHoldsAtMost10000CharactersAndALongerOneIsAnswered400() {

    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var longest = "n".repeat(10_000);

    assertThat(statusOf(() -> tasklist(martin).setUserTaskNote(userTaskId, new NoteRequest().text(longest
        + "n")))).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(statusOf(() -> tasklist(martin).setUserTasksNote(new UserTasksNoteRequest()
        .userTaskIds(List.of(userTaskId))
        .text(longest
            + "n"))))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(tasklist(martin).setUserTaskNote(userTaskId, new NoteRequest().text(longest)).getBody().getNote())
        .isEqualTo(longest);

  }

  @Test
  void aRequestBodyLargerThanOneMegabyteIsAnswered413() {

    final var answer = send(HttpRequest
        .newBuilder(URI.create(url(ALL_TASKS
            + "/usertask")))
        .header(HttpHeaders.COOKIE, martin)
        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
        .POST(HttpRequest.BodyPublishers.ofString("""
            { "pageSize": 1, "searchQueries": [ { "query": "%s" } ] }
            """.formatted("q".repeat(1024 * 1024))))
        .build());

    assertThat(answer.statusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE.value());

  }

  @Test
  void aWorkflowModuleCarriesItsIdItsVersionAndThePathBehindTheProxy() {

    final var module = workflowModules(martin).getWorkflowModule(moduleId).getBody();

    assertThat(module.getId()).isEqualTo(moduleId);
    assertThat(module.getUri()).isEqualTo("/wm/"
        + moduleId);
    assertThat(module.getVersion()).isNotNull();
    assertThat(json(guiGet(martin, "/workflow-module/"
        + moduleId)).read("$", Map.class)).doesNotContainKey("uiUriType");
    assertThat(workflowModules(martin).getWorkflowModules().getBody().getModules())
        .anyMatch(listed -> listed.getId().equals(moduleId));

  }

}
