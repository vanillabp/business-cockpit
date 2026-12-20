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

import com.jayway.jsonpath.JsonPath;

import io.vanillabp.cockpit.gui.api.v1.client.model.EndReason;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the skill {@code business-cockpit-creator} promises about the rows, the user settings and
 * what the cockpit serves, in {@code references/gui-api.md}, sections "How a row ended", "User
 * settings" and "What the cockpit serves". Each test names the sentence it checks.
 * <p>
 * The refusal of {@code _class} in a recipient configuration is not checked here: it needs a
 * notification medium, and the shared context has none.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheGuiApiSkillOnRowsSettingsAndServedFilesTest extends GuiApiSkillTestBase {

  private static final String SETTINGS = "/app/current-user/settings/";

  private String moduleId;
  private String token;
  private String martin;

  @BeforeEach
  void registerModuleAndLogin() {
    moduleId = unique("skill-rows");
    token = unique("token");
    registerWorkflowModule(moduleId, "http://localhost:65000/module");
    martin = loginToGui(USER_MARTIN);
  }

  private String reportTaskOfTheTest() {
    return reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%s", "candidateUsers": [ "martin" ]
        """.formatted(token));
  }

  private String reportCaseOfTheTest() {
    return reportCase(moduleId, "\"detailsFulltextSearch\": \"%s\"".formatted(token));
  }

  // How a row ended

  @Test
  void anEndedRowCarriesEndedAtAndTheEndReasonCompletedOrCancelledAndAnOpenRowNeither() {

    final var open = reportTaskOfTheTest();
    final var completed = reportTaskOfTheTest();
    endTask(moduleId, token, completed, "completed");
    final var cancelled = reportTaskOfTheTest();
    endTask(moduleId, token, cancelled, "cancelled");
    final var active = reportCaseOfTheTest();
    final var completedCase = reportCaseOfTheTest();
    endCase(moduleId, token, completedCase, "completed");
    final var cancelledCase = reportCaseOfTheTest();
    endCase(moduleId, token, cancelledCase, "cancelled");

    final var tasks = tasklist(martin);
    assertThat(tasks.getUserTask(open, null).getBody().getEndedAt()).isNull();
    assertThat(tasks.getUserTask(open, null).getBody().getEndReason()).isNull();
    assertThat(tasks.getUserTask(completed, null).getBody().getEndedAt()).isNotNull();
    assertThat(tasks.getUserTask(completed, null).getBody().getEndReason()).isEqualTo(EndReason.COMPLETED);
    assertThat(tasks.getUserTask(cancelled, null).getBody().getEndReason()).isEqualTo(EndReason.CANCELLED);

    final var cases = workflowlist(martin);
    assertThat(cases.getWorkflow(active).getBody().getEndedAt()).isNull();
    assertThat(cases.getWorkflow(active).getBody().getEndReason()).isNull();
    assertThat(cases.getWorkflow(completedCase).getBody().getEndedAt()).isNotNull();
    assertThat(cases.getWorkflow(completedCase).getBody().getEndReason()).isEqualTo(EndReason.COMPLETED);
    assertThat(cases.getWorkflow(cancelledCase).getBody().getEndReason()).isEqualTo(EndReason.CANCELLED);

  }

  // User settings

  @Test
  void aSettingIsAnyJsonAndIsReadAsItWasWritten() {

    final var key = unique("setting");
    final var value = "{ \"columns\": [ \"title\", \"dueDate\" ], \"width\": { \"title\": 120 }, \"dense\": true }";

    assertThat(HttpStatus.valueOf(guiPut(martin, SETTINGS + key, value).statusCode()).is2xxSuccessful()).isTrue();

    final var read = guiGet(martin, SETTINGS + key);
    assertThat(read.statusCode()).isEqualTo(HttpStatus.OK.value());
    assertThat(JsonPath.<Object>read(read.body(), "$")).isEqualTo(JsonPath.read(value, "$"));

  }

  @Test
  void theKeyClassIsRefusedWith400AsTheNameOfASettingAndAtAnyDepthInsideAValue() {

    assertThat(guiPut(martin, SETTINGS
        + "_class", "1").statusCode()).isEqualTo(HttpStatus.BAD_REQUEST.value());
    assertThat(guiPut(martin, SETTINGS + unique("setting"), "[ { \"deep\": { \"_class\": 1 } } ]").statusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST.value());

  }

  @Test
  void theKeyClassIsRefusedInTheNotificationConfigurationAsWell() {

    final var configuration = guiPut(martin, "/notifications/config", """
        { "globalAllViaMedium": { "_class": true } }""");
    assertThat(configuration.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST.value());
    assertThat(configuration.body()).contains("'_class'");


  }

  // What the cockpit serves

  @Test
  void aRequestBelowWmReachesTheAddressTheModuleReportedAndTheCookieTravelsAlong() {

    final var module = startModuleStub();
    try {
      final var proxiedModuleId = unique("skill-proxied");
      registerWorkflowModule(proxiedModuleId, module.uri());

      await().untilAsserted(() -> assertThat(send(HttpRequest
          .newBuilder(URI.create(url("/wm/"
              + proxiedModuleId
              + "/manifest.json")))
          .header(HttpHeaders.COOKIE, martin)
          .GET()
          .build()).body()).isEqualTo("from the module"));

      assertThat(module.cookie().get()).contains(martin);
    } finally {
      module.stop();
    }

  }

  @Test
  void uiUriIsTheReportedPathUnchangedAndTheServerDoesNotReadUiUriType() {

    final var userTaskIds = List.of(unique("task"), unique("task"));
    final var paths = List.of("/forms/assess-risk", "https://forms.example.com/assess-risk");
    for (var i = 0; i < userTaskIds.size(); ++i) {
      final var response = bpmsV1_1("/usertask/created", """
          {
            "id": "%s",
            "userTaskId": "%s",
            "timestamp": "%s",
            "workflowModuleId": "%s",
            "workflowId": "%s",
            "bpmnProcessId": "loan-approval",
            "title": { "en": "Assess the risk" },
            "taskDefinition": "assess-risk",
            "uiUriPath": "%s",
            "uiUriType": "A_TYPE_THE_COCKPIT_DOES_NOT_KNOW",
            "detailsFulltextSearch": "%s",
            "candidateUsers": [ "martin" ]
          }
          """.formatted(unique("event"), userTaskIds.get(i), isoNow(), moduleId, unique("case"), paths.get(i), token));
      assertThat(response.statusCode()).isEqualTo(HttpStatus.OK.value());
    }

    for (var i = 0; i < userTaskIds.size(); ++i) {
      final var userTask = tasklist(martin).getUserTask(userTaskIds.get(i), null).getBody();
      assertThat(userTask.getUiUri()).isEqualTo(paths.get(i));
      assertThat(userTask.getUiUriType()).isEqualTo("A_TYPE_THE_COCKPIT_DOES_NOT_KNOW");
    }

  }

  @Test
  void workflowModuleUriIsThePathToTheModuleItselfWithoutAFile() {

    final var userTask = tasklist(martin).getUserTask(reportTaskOfTheTest(), null).getBody();
    final var workflow = workflowlist(martin).getWorkflow(reportCaseOfTheTest()).getBody();

    assertThat(userTask.getWorkflowModuleUri()).isEqualTo("/wm/"
        + moduleId);
    assertThat(workflow.getWorkflowModuleUri()).isEqualTo("/wm/"
        + moduleId);

  }

}
