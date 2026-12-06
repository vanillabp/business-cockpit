package io.vanillabp.cockpit.devshell.simulator.businesscockpit;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.OffsetDateTime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;

import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.UserTaskRepository;
import io.vanillabp.cockpit.gui.api.v1.EndReason;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A workflow module may report a change or the end of a user task the simulator never heard of.
 * The creation may still wait in the outbox of the module, or the simulator was started after the
 * task was created. The simulator answers such a report like the cockpit does:
 * <ul>
 * <li>An update creates the task from what it reports. The task starts at the time of the
 * update.</li>
 * <li>A completion or a cancellation creates the task, ended. It starts at the time the end reports,
 * or else at the time of the end.</li>
 * <li>A suspension or an activation is left out. It names nothing but a moment and a person, so it
 * cannot create the task.</li>
 * </ul>
 * Every one of these reports is answered with 200, so the outbox of the module does not send it
 * again. The reports go over HTTP, like a workflow module sends them.
 */
@ExtendWith(SuppressOutputExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.datasource.url=jdbc:h2:mem:a-report-about-an-unknown-user-task",
    // the simulator does not start without a user to log in as
    "dev-shell-simulator.users[0].id=john"
})
class AReportAboutAnUnknownUserTaskIsTakenLikeTheCockpitTakesItTest {

  private static final String TIME_OF_THE_REPORT = "2026-12-06T10:00:00Z";

  private static final String START_THE_END_REPORTS = "2026-12-06T09:00:00Z";

  private final HttpClient client = HttpClient.newHttpClient();

  @Value("${local.server.port}")
  private int port;

  @Autowired
  private UserTaskRepository userTasks;

  @AfterEach
  void removeWhatWasReported() {

    userTasks.deleteAll();

  }

  /**
   * A report about the user task {@code unknown-task}, with the fields every report of a user task
   * may carry.
   *
   * @param extraFields further JSON fields, each with a comma in front, or an empty string
   */
  private static String userTaskReport(
      final String extraFields) {

    return """
        {
          "id": "event-1",
          "userTaskId": "unknown-task",
          "timestamp": "%s",
          "workflowModuleId": "loan-approval",
          "bpmnProcessId": "loan_approval",
          "taskDefinition": "assessRisk",
          "title": { "en": "Assess the risk" },
          "uiUriPath": "/ui",
          "uiUriType": "WEBCOMPONENT"
          %s
        }
        """.formatted(TIME_OF_THE_REPORT, extraFields);

  }

  private int post(
      final String kindOfReport,
      final String body) throws Exception {

    final var request = HttpRequest
        .newBuilder(URI.create("http://localhost:"
            + port
            + "/bpms/api/v1_1/usertask/unknown-task/"
            + kindOfReport))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build();
    return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();

  }

  @Test
  void anUpdateCreatesTheTask() throws Exception {

    assertThat(post("updated", userTaskReport(""))).isEqualTo(HttpStatus.OK.value());

    final var stored = userTasks.findById("unknown-task").orElseThrow();
    assertThat(stored.getTitle()).containsEntry("en", "Assess the risk");
    assertThat(stored.getCreatedAt()).isAtSameInstantAs(OffsetDateTime.parse(TIME_OF_THE_REPORT));
    assertThat(stored.getEndedAt()).isNull();

  }

  @Test
  void aCompletionCreatesTheTaskEndedWithTheStartItReports() throws Exception {

    assertThat(post("completed", userTaskReport(", \"createdAt\": \""
        + START_THE_END_REPORTS
        + "\""))).isEqualTo(HttpStatus.OK.value());

    final var stored = userTasks.findById("unknown-task").orElseThrow();
    assertThat(stored.getEndedAt()).isAtSameInstantAs(OffsetDateTime.parse(TIME_OF_THE_REPORT));
    assertThat(stored.getEndReason()).isEqualTo(EndReason.COMPLETED);
    assertThat(stored.getCreatedAt()).isAtSameInstantAs(OffsetDateTime.parse(START_THE_END_REPORTS));

  }

  @Test
  void aCancellationCreatesTheTaskEndedAtTheTimeOfTheEnd() throws Exception {

    assertThat(post("cancelled", userTaskReport(""))).isEqualTo(HttpStatus.OK.value());

    final var stored = userTasks.findById("unknown-task").orElseThrow();
    assertThat(stored.getEndedAt()).isAtSameInstantAs(OffsetDateTime.parse(TIME_OF_THE_REPORT));
    assertThat(stored.getEndReason()).isEqualTo(EndReason.CANCELLED);
    assertThat(stored.getCreatedAt()).isAtSameInstantAs(OffsetDateTime.parse(TIME_OF_THE_REPORT));

  }

  @Test
  void aSuspensionIsLeftOut() throws Exception {

    assertThat(post("suspended", """
        { "id": "event-1", "userTaskId": "unknown-task", "timestamp": "%s" }
        """.formatted(TIME_OF_THE_REPORT))).isEqualTo(HttpStatus.OK.value());

    assertThat(userTasks.findById("unknown-task")).isEmpty();

  }

  @Test
  void anActivationIsLeftOut() throws Exception {

    assertThat(post("activated", """
        { "id": "event-1", "userTaskId": "unknown-task", "timestamp": "%s" }
        """.formatted(TIME_OF_THE_REPORT))).isEqualTo(HttpStatus.OK.value());

    assertThat(userTasks.findById("unknown-task")).isEmpty();

  }

}
