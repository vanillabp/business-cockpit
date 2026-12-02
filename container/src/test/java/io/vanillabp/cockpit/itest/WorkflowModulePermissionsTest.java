package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpStatus;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A workflow module hands permission data over when it registers, the groups it is accessible to
 * and the group hierarchy it contributes. That data has to take effect the moment the module
 * registers again, because a module announces changed permissions by registering again and nobody
 * restarts the cockpit for that.
 *
 * <p>Both users log in once at the start of each test and keep their JWT cookie across the second
 * registration. So a test which turns green afterwards proves that the change reached the running
 * application, and not only a fresh login.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class WorkflowModulePermissionsTest extends ItestBase {

  /** The one group both users of the stub share, which makes a task visible to either of them. */
  private static final String GROUP_OF_BOTH = "bc-users";

  /** Registrations need a URI, but no test here follows the proxy route to it. */
  private static final String SOME_MODULE_URI = "http://localhost:65001";

  private String cookieOfMartin;
  private String cookieOfPetra;

  @BeforeEach
  void logInBothUsers() {

    cookieOfMartin = loginToGui(USER_MARTIN);
    cookieOfPetra = loginToGui(USER_PETRA);

  }

  private void register(
      final String workflowModuleId,
      final String permissionMembers) {

    final var response = bpmsV1_1(
        "/workflow-module/"
            + workflowModuleId,
        """
            {
              "id": "%s",
              "uri": "%s",
              "taskProviderApiUriPath": "/task-provider/v1",
              "workflowProviderApiUriPath": "/workflow-provider/v1"%s
            }
            """.formatted(workflowModuleId, SOME_MODULE_URI, permissionMembers));
    assertThat(response.statusCode()).isEqualTo(HttpStatus.OK.value());

  }

  private void registerWithoutPermissions(
      final String workflowModuleId) {

    register(workflowModuleId, "");

  }

  private void registerWithAnEmptyListOfGroups(
      final String workflowModuleId) {

    register(workflowModuleId, ",\n  \"accessibleToGroups\": [ ]");

  }

  private void registerAccessibleToGroups(
      final String workflowModuleId,
      final String... groups) {

    register(workflowModuleId,
        ",\n  \"accessibleToGroups\": [ "
            + asJsonStrings(groups)
            + " ]");

  }

  private void registerWithGroupHierarchy(
      final String workflowModuleId,
      final String... hierarchyEntries) {

    register(workflowModuleId,
        ",\n  \"groupHierarchy\": [ "
            + String.join(", ", hierarchyEntries)
            + " ]");

  }

  /** One entry of the {@code groupHierarchy} array. Members of {@code group} also get the targets. */
  private static String granting(
      final String group,
      final String... targets) {

    return "{ \"group\": \""
        + group
        + "\", \"targets\": [ "
        + asJsonStrings(targets)
        + " ] }";

  }

  private static String asJsonStrings(
      final String... values) {

    return Arrays
        .stream(values)
        .map(value -> "\""
            + value
            + "\"")
        .collect(Collectors.joining(", "));

  }

  @SuppressWarnings("unchecked")
  private List<String> modulesListedFor(
      final String cookie) {

    final var response = guiGet(cookie, "/workflow-module");
    assertThat(response.statusCode()).isEqualTo(HttpStatus.OK.value());
    return json(response).read("$.modules[*].id", List.class);

  }

  /** What the request for the single module answers, which a loader of a user interface sends. */
  private HttpStatus moduleRequestedByIdFor(
      final String cookie,
      final String workflowModuleId) {

    return HttpStatus.valueOf(guiGet(cookie, "/workflow-module/"
        + workflowModuleId).statusCode());

  }

  @SuppressWarnings("unchecked")
  private List<String> tasksListedFor(
      final String cookie,
      final String fulltextToken) {

    return userTaskList(cookie, fulltextToken, "OpenTasksWithFollowUp")
        .read("$.userTasks[*].id", List.class);

  }

  /**
   * Reports a task addressed to a group only, with no assignee and no candidate users, so that
   * nothing but group membership can make it show up in somebody's task list.
   */
  private String createTaskForGroup(
      final String workflowModuleId,
      final String fulltextToken,
      final String candidateGroup) {

    final var userTaskId = unique("task");
    final var response = bpmsV1_1("/usertask/created", """
        {
          "id": "%s",
          "userTaskId": "%s",
          "timestamp": "%s",
          "workflowModuleId": "%s",
          "bpmnProcessId": "taxi-ride",
          "title": { "en": "Do ride" },
          "taskDefinition": "do-ride",
          "uiUriPath": "/remoteEntry.js",
          "uiUriType": "WEBPACK_MF_REACT",
          "candidateGroups": [ "%s" ],
          "detailsFulltextSearch": "%s"
        }
        """.formatted(
        unique("event"), userTaskId, isoNow(), workflowModuleId, candidateGroup,
        fulltextToken));
    assertThat(response.statusCode()).isEqualTo(HttpStatus.OK.value());
    return userTaskId;

  }

  // accessibleToGroups

  /**
   * A module which registered without accessibleToGroups is dangling: nobody said who may see it.
   * So it is in nobody's list, and nobody can fetch it by its id either.
   */
  @Test
  void aModuleRegisteredWithoutAccessibleToGroupsIsHiddenFromEveryUser() {

    final var moduleId = unique("dangling-module");
    final var visibleModuleId = unique("visible-module");
    registerWithoutPermissions(moduleId);
    registerAccessibleToGroups(visibleModuleId, GROUP_OF_MARTIN, GROUP_OF_PETRA);

    await().untilAsserted(() -> {
      assertThat(modulesListedFor(cookieOfMartin)).contains(visibleModuleId).doesNotContain(moduleId);
      assertThat(modulesListedFor(cookieOfPetra)).contains(visibleModuleId).doesNotContain(moduleId);
    });
    assertThat(moduleRequestedByIdFor(cookieOfMartin, moduleId)).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(moduleRequestedByIdFor(cookieOfPetra, moduleId)).isEqualTo(HttpStatus.NOT_FOUND);

  }

  /**
   * An empty list of groups counts the same as no list at all.
   */
  @Test
  void aModuleRegisteredWithAnEmptyListOfAccessibleToGroupsIsHiddenFromEveryUser() {

    final var moduleId = unique("empty-groups-module");
    final var visibleModuleId = unique("visible-module");
    registerWithAnEmptyListOfGroups(moduleId);
    registerAccessibleToGroups(visibleModuleId, GROUP_OF_MARTIN, GROUP_OF_PETRA);

    await().untilAsserted(() -> {
      assertThat(modulesListedFor(cookieOfMartin)).contains(visibleModuleId).doesNotContain(moduleId);
      assertThat(modulesListedFor(cookieOfPetra)).contains(visibleModuleId).doesNotContain(moduleId);
    });
    assertThat(moduleRequestedByIdFor(cookieOfMartin, moduleId)).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(moduleRequestedByIdFor(cookieOfPetra, moduleId)).isEqualTo(HttpStatus.NOT_FOUND);

  }

  /**
   * The restricting half of the same rule. With a group listed, only members of that group find
   * the module in their list.
   */
  @Test
  void aModuleIsListedOnlyForUsersOfItsAccessibleToGroups() {

    final var moduleId = unique("restricted-module");
    registerAccessibleToGroups(moduleId, GROUP_OF_MARTIN);

    await().untilAsserted(() -> {
      assertThat(modulesListedFor(cookieOfMartin)).contains(moduleId);
      assertThat(modulesListedFor(cookieOfPetra)).doesNotContain(moduleId);
    });
    assertThat(moduleRequestedByIdFor(cookieOfMartin, moduleId)).isEqualTo(HttpStatus.OK);
    assertThat(moduleRequestedByIdFor(cookieOfPetra, moduleId)).isEqualTo(HttpStatus.NOT_FOUND);

  }

  /**
   * The module list is answered from the stored module documents on every request, so handing
   * over another group on re-registration moves the module between the two users right away.
   */
  @Test
  void reRegistrationWithOtherAccessibleToGroupsMovesTheModuleToTheOtherUser() {

    final var moduleId = unique("handed-over-module");
    registerAccessibleToGroups(moduleId, GROUP_OF_MARTIN);
    await().untilAsserted(() -> {
      assertThat(modulesListedFor(cookieOfMartin)).contains(moduleId);
      assertThat(modulesListedFor(cookieOfPetra)).doesNotContain(moduleId);
    });

    registerAccessibleToGroups(moduleId, GROUP_OF_PETRA);

    await().untilAsserted(() -> {
      assertThat(modulesListedFor(cookieOfPetra)).contains(moduleId);
      assertThat(modulesListedFor(cookieOfMartin)).doesNotContain(moduleId);
    });

  }

  /**
   * Dropping the list again hides the module from every user, the same as never having sent one.
   * The request by id follows the list.
   */
  @Test
  void reRegistrationWithoutAccessibleToGroupsHidesTheModuleFromEveryUser() {

    final var moduleId = unique("dropped-groups-module");
    registerAccessibleToGroups(moduleId, GROUP_OF_MARTIN);
    await().untilAsserted(() -> assertThat(modulesListedFor(cookieOfMartin)).contains(moduleId));
    assertThat(moduleRequestedByIdFor(cookieOfMartin, moduleId)).isEqualTo(HttpStatus.OK);

    registerWithoutPermissions(moduleId);

    await().untilAsserted(() -> {
      assertThat(modulesListedFor(cookieOfMartin)).doesNotContain(moduleId);
      assertThat(modulesListedFor(cookieOfPetra)).doesNotContain(moduleId);
    });
    assertThat(moduleRequestedByIdFor(cookieOfMartin, moduleId)).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(moduleRequestedByIdFor(cookieOfPetra, moduleId)).isEqualTo(HttpStatus.NOT_FOUND);

  }

  /**
   * Hiding a dangling module changes the module list and nothing else. Its tasks are visible by
   * their own assignee and candidates, so they stay in the task list.
   */
  @Test
  void theTasksOfADanglingModuleKeepTheirOwnVisibility() {

    final var moduleId = unique("dangling-module-with-task");
    final var token = unique("token");
    registerWithoutPermissions(moduleId);
    final var userTaskId = createTaskForGroup(moduleId, token, GROUP_OF_BOTH);

    await().untilAsserted(() -> {
      assertThat(modulesListedFor(cookieOfMartin)).doesNotContain(moduleId);
      assertThat(tasksListedFor(cookieOfMartin, token)).containsExactly(userTaskId);
      assertThat(tasksListedFor(cookieOfPetra, token)).containsExactly(userTaskId);
    });

  }

  /**
   * Shows how far accessibleToGroups reaches, which is less than the name suggests. It decides
   * the module list and nothing else. A user task is visible by its own assignee and candidates,
   * so a user who is kept out of the module still finds that module's tasks in their task list.
   */
  @Test
  void accessibleToGroupsHidesTheModuleButNotItsTasks() {

    final var moduleId = unique("hidden-module");
    final var token = unique("token");
    registerAccessibleToGroups(moduleId, GROUP_OF_MARTIN);
    final var userTaskId = createTaskForGroup(moduleId, token, GROUP_OF_BOTH);

    await().untilAsserted(() -> {
      assertThat(modulesListedFor(cookieOfPetra)).doesNotContain(moduleId);
      assertThat(tasksListedFor(cookieOfPetra, token)).containsExactly(userTaskId);
    });

  }

  // groupHierarchy

  /**
   * A hierarchy entry maps a group to the groups its members get on top, and the resolution is
   * transitive. Martin is in accounting, accounting grants the dispatcher group and that one
   * grants the night-shift group, so a task addressed to night-shift reaches him.
   */
  @Test
  void aGroupHierarchyGrantsItsTargetGroupsTransitively() {

    final var moduleId = unique("hierarchy-module");
    final var dispatchers = unique("dispatchers");
    final var nightShift = unique("night-shift");
    final var token = unique("token");
    registerWithGroupHierarchy(moduleId,
        granting(GROUP_OF_MARTIN, dispatchers),
        granting(dispatchers, nightShift));
    final var userTaskId = createTaskForGroup(moduleId, token, nightShift);

    await().untilAsserted(() -> {
      assertThat(tasksListedFor(cookieOfMartin, token)).containsExactly(userTaskId);
      assertThat(tasksListedFor(cookieOfPetra, token)).isEmpty();
    });

  }

  /**
   * The hierarchies of all registered modules are merged into one, and the merged result is
   * applied while the JWT of a request is read. So a second registration reaches the next
   * request of a user who is already logged in. The cookie both users hold here is older than it.
   */
  @Test
  void reRegistrationWithAChangedHierarchyMovesTheTaskToTheOtherUser() {

    final var moduleId = unique("re-hierarchized-module");
    final var nightShift = unique("night-shift");
    final var token = unique("token");
    registerWithGroupHierarchy(moduleId, granting(GROUP_OF_MARTIN, nightShift));
    final var userTaskId = createTaskForGroup(moduleId, token, nightShift);
    await().untilAsserted(() -> {
      assertThat(tasksListedFor(cookieOfMartin, token)).containsExactly(userTaskId);
      assertThat(tasksListedFor(cookieOfPetra, token)).isEmpty();
    });

    registerWithGroupHierarchy(moduleId, granting(GROUP_OF_PETRA, nightShift));

    await().untilAsserted(() -> {
      assertThat(tasksListedFor(cookieOfPetra, token)).containsExactly(userTaskId);
      assertThat(tasksListedFor(cookieOfMartin, token)).isEmpty();
    });

  }

  /**
   * Registering without a hierarchy revokes what the module granted before, which is how a module
   * that dropped its hierarchy from its configuration takes the extra groups away again.
   */
  @Test
  void reRegistrationWithoutAHierarchyRevokesTheGrantedGroups() {

    final var moduleId = unique("de-hierarchized-module");
    final var nightShift = unique("night-shift");
    final var token = unique("token");
    registerWithGroupHierarchy(moduleId, granting(GROUP_OF_MARTIN, nightShift));
    final var userTaskId = createTaskForGroup(moduleId, token, nightShift);
    await().untilAsserted(() -> assertThat(tasksListedFor(cookieOfMartin, token)).containsExactly(userTaskId));

    registerWithoutPermissions(moduleId);

    await().untilAsserted(() -> assertThat(tasksListedFor(cookieOfMartin, token)).isEmpty());

  }

  /**
   * Because the hierarchies are merged across modules instead of being kept per module, a group
   * one module grants counts everywhere. It opens up another module whose accessibleToGroups
   * names it, although that module knows nothing about the hierarchy.
   */
  @Test
  void aHierarchyOfOneModuleWidensAccessToAnother() {

    final var grantingModuleId = unique("granting-module");
    final var guardedModuleId = unique("guarded-module");
    final var supervisors = unique("supervisors");
    registerAccessibleToGroups(guardedModuleId, supervisors);
    await().untilAsserted(() -> assertThat(modulesListedFor(cookieOfMartin)).doesNotContain(guardedModuleId));

    registerWithGroupHierarchy(grantingModuleId, granting(GROUP_OF_MARTIN, supervisors));

    await().untilAsserted(() -> {
      assertThat(modulesListedFor(cookieOfMartin)).contains(guardedModuleId);
      assertThat(modulesListedFor(cookieOfPetra)).doesNotContain(guardedModuleId);
    });

  }

}
