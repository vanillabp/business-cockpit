package io.vanillabp.cockpit.extension.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sun.net.httpserver.HttpServer;

import io.vanillabp.cockpit.extension.config.RestTransportConfiguration;
import io.vanillabp.cockpit.extension.event.RegisterWorkflowModuleEvent;
import io.vanillabp.cockpit.extension.event.UserTaskEvent;
import io.vanillabp.cockpit.extension.event.WorkflowEvent;
import io.vanillabp.cockpit.extension.spi.UserTaskEventKind;
import io.vanillabp.cockpit.extension.spi.WorkflowEventKind;
import io.vanillabp.cockpit.extension.transport.BusinessCockpitTransport;
import io.vanillabp.cockpit.extension.transport.RestTransport;
import io.vanillabp.integration.spi.PhaseTwoPermanentFailure;
import io.vanillabp.integration.spi.PhaseTwoRetryLater;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the cockpit server receives over REST, asserted against a server of the test's own.
 * <p>
 * The tests read the request the server received, not a mock of the client. That is what makes
 * them worth having. Payload, path and method are what both sides agreed on, and a generated
 * client is exactly where such an agreement breaks easily by accident.
 */
@ExtendWith(SuppressOutputExtension.class)
public class RestTransportTest {

  /** One request the test server received. */
  record Request(
                 String method,
                 String path,
                 String body) {
  }

  private HttpServer server;

  private final List<Request> received = new LinkedList<>();

  private RestTransport transport;

  private int status = 200;

  private String retryAfter;

  private String responseBody;

  private String contentType;

  @BeforeEach
  public void startTheCockpitServer() throws IOException {

    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server
        .createContext(
            "/",
            exchange -> {
              final var body = new String(
                  exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
              received
                  .add(
                      new Request(
                          exchange.getRequestMethod(), exchange.getRequestURI().getPath(), body));
              if (retryAfter != null) {
                exchange.getResponseHeaders().add("Retry-After", retryAfter);
              }
              if (contentType != null) {
                exchange.getResponseHeaders().add("Content-Type", contentType);
              }
              if (responseBody == null) {
                exchange.sendResponseHeaders(status, -1);
              } else {
                final var bytes = responseBody.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
              }
              exchange.close();
            });
    server.start();
    transport = new RestTransport(aCockpitServerAt(server.getAddress().getPort()));

  }

  /**
   * @param port Where the test's own server listens
   * @return The plainest configuration there is, an address and nothing else
   */
  static RestTransportConfiguration aCockpitServerAt(
      final int port) {

    return new RestTransportConfiguration(
        "http://localhost:%d".formatted(port), null, null, null, null, null, true, null, null, null);

  }

  @AfterEach
  public void stopTheCockpitServer() {

    server.stop(0);

  }

  private Request theRequest() {

    assertEquals(1, received.size(), "expected exactly one request");
    return received.getFirst();

  }

  @Test
  @DisplayName("A created user task is posted with everything the details provider filled")
  public void createdUserTaskCarriesEverything() {

    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CREATED));

    final var request = theRequest();
    assertEquals("POST", request.method());
    assertEquals("/bpms/api/v1_1/usertask/created", request.path());
    assertTrue(request.body().contains("\"id\":\"event-1\""), request.body());
    assertTrue(request.body().contains("\"userTaskId\":\"task-1\""), request.body());
    assertTrue(request.body().contains("\"updated\":false"), request.body());
    assertTrue(request.body().contains("\"taskDefinition\":\"approve\""), request.body());
    assertTrue(request.body().contains("\"assignee\":\"anna\""), request.body());
    assertTrue(request.body().contains("\"candidateGroups\":[\"approvers\"]"), request.body());
    assertTrue(
        request.body().contains("\"excludedCandidateUsers\":[\"carl\"]"), request.body());
    assertTrue(
        request.body().contains("\"admittedUsers\":[\"dora\"]"), request.body());
    assertTrue(request.body().contains("\"uiUriType\":\"WEBPACK_MF_REACT\""), request.body());
    assertTrue(request.body().contains("\"notificationDelivery\":\"FORCE\""), request.body());
    assertTrue(request.body().contains("\"amount\":250"), request.body());

  }

  @Test
  @DisplayName("The address of a task shown by another application travels as it was set")
  public void anExternalUserTaskCarriesItsOwnAddress() {

    final var event = EventFixture.userTask(UserTaskEventKind.CREATED);
    event.setUiUriType("EXTERNAL");
    event.setUiUriPath("https://tickets.example.com/ticket/4711");

    transport.publishUserTaskEvent(event);

    final var body = theRequest().body();
    assertTrue(body.contains("\"uiUriType\":\"EXTERNAL\""), body);
    assertTrue(
        body.contains("\"uiUriPath\":\"https://tickets.example.com/ticket/4711\""), body);

  }

  @Test
  @DisplayName("The address of a case shown by another application travels as it was set")
  public void anExternalWorkflowCarriesItsOwnAddress() {

    final var event = EventFixture.workflow(WorkflowEventKind.CREATED);
    event.setUiUriType("EXTERNAL");
    event.setUiUriPath("https://orders.example.com/order/4711");

    transport.publishWorkflowEvent(event);

    final var body = theRequest().body();
    assertTrue(body.contains("\"uiUriType\":\"EXTERNAL\""), body);
    assertTrue(
        body.contains("\"uiUriPath\":\"https://orders.example.com/order/4711\""), body);

  }

  @Test
  @DisplayName("The other three kinds of user-task event go to their own endpoints")
  public void userTaskLifecycleGoesToItsOwnEndpoints() {

    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.UPDATED));
    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.COMPLETED));
    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CANCELED));

    assertEquals(
        List
            .of(
                "/bpms/api/v1_1/usertask/task-1/updated",
                "/bpms/api/v1_1/usertask/task-1/completed",
                "/bpms/api/v1_1/usertask/task-1/cancelled"),
        received.stream().map(Request::path).toList());
    assertTrue(received.getFirst().body().contains("\"updated\":true"));

  }

  @Test
  @DisplayName("A field without a value is sent as null, the way version 1 sent it")
  public void aFieldWithoutAValueIsSentAsNull() {

    final var cancelledTask = EventFixture.userTask(UserTaskEventKind.CANCELED);
    cancelledTask.setComment(null);
    transport.publishUserTaskEvent(cancelledTask);
    final var completedWorkflow = EventFixture.workflow(WorkflowEventKind.COMPLETED);
    completedWorkflow.setCreatedAt(null);
    transport.publishWorkflowEvent(completedWorkflow);
    final var cancelledWorkflow = EventFixture.workflow(WorkflowEventKind.CANCELLED);
    cancelledWorkflow.setCreatedAt(null);
    transport.publishWorkflowEvent(cancelledWorkflow);

    assertEquals(3, received.size(), "expected one request per report");
    final var taskCancellation = received.get(0).body();
    assertTrue(taskCancellation.contains("\"comment\":null"), taskCancellation);
    final var workflowCompletion = received.get(1).body();
    assertTrue(workflowCompletion.contains("\"createdAt\":null"), workflowCompletion);
    final var workflowCancellation = received.get(2).body();
    assertTrue(workflowCancellation.contains("\"createdAt\":null"), workflowCancellation);

  }

  @Test
  @DisplayName("A suspension and an activation go to their own endpoints and carry no business data")
  public void aSuspensionAndAnActivationGoToTheirOwnEndpoints() {

    final var suspended = EventFixture.userTask(UserTaskEventKind.SUSPENDED);
    suspended.setInitiator("olivia");
    transport.publishUserTaskEvent(suspended);
    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.ACTIVATED));
    transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.SUSPENDED));
    transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.ACTIVATED));

    assertEquals(
        List
            .of(
                "/bpms/api/v1_1/usertask/task-1/suspended",
                "/bpms/api/v1_1/usertask/task-1/activated",
                "/bpms/api/v1_1/workflow/workflow-1/suspended",
                "/bpms/api/v1_1/workflow/workflow-1/activated"),
        received.stream().map(Request::path).toList());
    final var suspension = received.getFirst().body();
    assertTrue(suspension.contains("\"userTaskId\":\"task-1\""), suspension);
    assertTrue(suspension.contains("\"timestamp\""), suspension);
    assertTrue(suspension.contains("\"initiator\":\"olivia\""), suspension);
    assertFalse(suspension.contains("\"details\""), suspension);
    assertFalse(suspension.contains("\"title\""), suspension);

  }

  @Test
  @DisplayName("Workflow events go to their four endpoints")
  public void workflowEventsGoToTheirEndpoints() {

    transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.CREATED));
    transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.UPDATED));
    transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.COMPLETED));
    transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.CANCELLED));

    assertEquals(
        List
            .of(
                "/bpms/api/v1_1/workflow/created",
                "/bpms/api/v1_1/workflow/workflow-1/updated",
                "/bpms/api/v1_1/workflow/workflow-1/completed",
                "/bpms/api/v1_1/workflow/workflow-1/cancelled"),
        received.stream().map(Request::path).toList());
    assertTrue(received.getFirst().body().contains("\"businessId\":\"4711\""));
    assertTrue(received.getFirst().body().contains("\"accessibleToGroups\":[\"approvers\"]"));

  }

  @Test
  @DisplayName("The path of the API follows a path of the address, with or without a slash at its end")
  public void thePathOfTheApiFollowsThePathOfTheAddress() {

    for (final var path : List.of("/cockpit", "/cockpit/")) {
      received.clear();
      final var address = "http://localhost:%d%s".formatted(server.getAddress().getPort(), path);
      new RestTransport(
          new RestTransportConfiguration(address, null, null, null, null, null, true, null, null, null))
          .registerWorkflowModule(EventFixture.workflowModule());

      assertEquals("/cockpit/bpms/api/v1_1/workflow-module/test-module", theRequest().path());
    }

  }

  @Test
  @DisplayName("A workflow module is registered under its own id")
  public void workflowModuleIsRegistered() {

    transport.registerWorkflowModule(EventFixture.workflowModule());

    final var request = theRequest();
    assertEquals("/bpms/api/v1_1/workflow-module/test-module", request.path());
    assertTrue(request.body().contains("\"uri\":\"http://localhost:8081\""), request.body());
    assertTrue(request.body().contains("\"group\":\"TEAM_LEAD\""), request.body());
    assertTrue(request.body().contains("\"targets\":[\"TEAM_MEMBER\"]"), request.body());
    assertTrue(request.body().contains("/task-provider"), request.body());

  }

  @Test
  @DisplayName("A cockpit server which is not taking reports has the entry given back to it")
  public void anUnavailableServerHasTheReportRepeated() {

    status = 503;
    retryAfter = "7";

    final var failure = assertThrows(
        RuntimeException.class,
        () -> transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CREATED)));

    assertFalse(
        PhaseTwoPermanentFailure.isPermanent(failure),
        "an unavailable server ended the report instead of having it repeated");
    final var waiting = PhaseTwoRetryLater.retryAfter(failure);
    assertNotNull(waiting, "the server named a moment to come back and nobody read it");
    assertTrue(
        (waiting.getSeconds() > 0) && (waiting.getSeconds() <= 7),
        "the report waits %s, which is not the seven seconds the server asked for"
            .formatted(waiting));

  }

  @Test
  @DisplayName("An entry of the history is posted to its user task or to its workflow")
  public void anEntryOfTheHistoryIsPosted() {

    transport.addHistoryEntry(EventFixture.historyEntry("task-1"));
    transport.addHistoryEntry(EventFixture.historyEntry(null));

    assertEquals("/bpms/api/v1_1/usertask/task-1/history", received.get(0).path());
    assertTrue(received.get(0).body().contains("\"id\":\"entry-1\""), received.get(0).body());
    assertTrue(received.get(0).body().contains("\"userTaskId\":\"task-1\""), received.get(0).body());
    assertTrue(received.get(0).body().contains("\"workflowId\":\"workflow-1\""), received.get(0).body());
    assertTrue(received.get(0).body().contains("\"en\":\"Credit check done\""), received.get(0).body());
    assertTrue(received.get(0).body().contains("\"initiator\":\"anna\""), received.get(0).body());
    assertTrue(received.get(0).body().contains("2026-12-01T08:00:00.123456Z"), received.get(0).body());
    assertEquals("/bpms/api/v1_1/workflow/workflow-1/history", received.get(1).path());
    assertTrue(received.get(1).body().contains("\"userTaskId\":null"), received.get(1).body());

  }

  /** A cockpit of version 1.0 has no such path. Nothing is thrown, so the outbox entry is done. */
  @ParameterizedTest
  @ValueSource(ints = {
      404, 405, 501
  })
  @DisplayName("A cockpit server which does not know the history has the entry dropped with one warning")
  public void anOlderServerHasTheEntryDropped(
      final int answer,
      final CapturedOutput output) {

    status = answer;

    transport.addHistoryEntry(EventFixture.historyEntry("task-1"));

    final var warnings = output.getAllOfThisTest().lines().filter(line -> line.contains("WARN")).toList();
    assertEquals(1, warnings.size(), warnings.toString());
    assertTrue(warnings.getFirst().contains("Dropping an entry of the history of user task 'task-1'"));
    assertTrue(warnings.getFirst().contains("version 1.1"), warnings.getFirst());
    assertFalse(output.getAll().contains("Credit check"), "the text of an entry went into the log");

  }

  /**
   * A cockpit of version 1.0 which knows the shell of a user interface answers an unknown path with
   * that page and 200, whatever the method of the request is.
   */
  @Test
  @DisplayName("An older cockpit server which answers with its user interface has the entry dropped as well")
  public void anOlderServerWhichAnswersWithAPage(
      final CapturedOutput output) {

    contentType = "text/html;charset=UTF-8";
    responseBody = "<html></html>";

    transport.addHistoryEntry(EventFixture.historyEntry(null));

    final var warnings = output.getAllOfThisTest().lines().filter(line -> line.contains("WARN")).toList();
    assertEquals(1, warnings.size(), warnings.toString());
    assertTrue(warnings.getFirst().contains("a page of its user interface"), warnings.getFirst());

  }

  @Test
  @DisplayName("An entry of the history a server cannot take right now is sent again, and a refused one is given up")
  public void anEntryOfTheHistoryFailsLikeEveryOtherReport() {

    status = 503;
    final var unavailable = assertThrows(
        RuntimeException.class, () -> transport.addHistoryEntry(EventFixture.historyEntry(null)));
    assertFalse(PhaseTwoPermanentFailure.isPermanent(unavailable));

    status = 400;
    final var refused = assertThrows(
        RuntimeException.class, () -> transport.addHistoryEntry(EventFixture.historyEntry(null)));
    assertTrue(PhaseTwoPermanentFailure.isPermanent(refused));
    assertFalse(refused.getMessage().contains("Credit check"), refused.getMessage());

  }

  /** A transport an application wrote for version 1.0. It must keep compiling and keep running. */
  @Test
  @DisplayName("A transport which cannot send an entry of the history drops it with a warning")
  public void aTransportOfVersionOneDropsTheEntry(
      final CapturedOutput output) {

    new BusinessCockpitTransport() {

      @Override
      public String describe() {
        return "a transport of the application";
      }

      @Override
      public void publishUserTaskEvent(
          final UserTaskEvent event) {
      }

      @Override
      public void publishWorkflowEvent(
          final WorkflowEvent event) {
      }

      @Override
      public void registerWorkflowModule(
          final RegisterWorkflowModuleEvent event) {
      }

    }.addHistoryEntry(EventFixture.historyEntry("task-1"));

    assertTrue(output.getAllOfThisTest().contains("Dropping an entry"), output.getAllOfThisTest());
    assertTrue(output.getAllOfThisTest().contains("addHistoryEntry"), output.getAllOfThisTest());
    assertFalse(output.getAll().contains("Credit check"));

  }

  @Test
  @DisplayName("A cockpit server which refuses the report itself ends the entry")
  public void aRefusedReportIsGivenUp() {

    status = 400;

    final var failure = assertThrows(
        RuntimeException.class,
        () -> transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CREATED)));

    assertTrue(
        PhaseTwoPermanentFailure.isPermanent(failure),
        "a report the server refuses would have been repeated forever");
    assertTrue(failure.getMessage().contains("REST API at"), failure.getMessage());

  }

  @Test
  @DisplayName("A refusal without a reason names every cause a 400 can have, one step at a time")
  public void aRefusalWithoutAReasonNamesTheCauses() {

    status = 400;

    final var message = assertThrows(
        RuntimeException.class,
        () -> transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.UPDATED)))
        .getMessage();

    assertTrue(message.contains("workflow 'workflow-1' as UPDATED"), message);
    assertTrue(message.contains("The server gave no reason."), message);
    assertTrue(message.contains("\n1. The workflow module and the cockpit server speak"), message);
    assertTrue(message.contains("\n2. The server could not read the report"), message);
    assertTrue(
        message.contains("\n3. The path and the body of the report name different"), message);
    assertTrue(message.contains("'Refusing a report about ...'"), message);
    assertTrue(message.contains("\n4. A required field of the report is missing"), message);
    assertTrue(
        message.contains("'Returning HTTP 400 Bad Request: The request is not valid: ...'"), message);
    assertFalse(
        message.contains("credentials"),
        "a 400 is no answer to credentials, so the message must not send anybody there");
    assertFalse(
        message.contains("Something other than the cockpit server answered"),
        "only a 501 points at something else answering instead of the cockpit server");

  }

  @Test
  @DisplayName("A refusal with a reason carries the reason, cut to one short line")
  public void aRefusalWithAReasonCarriesIt() {

    status = 400;
    responseBody = "{\"detail\":\n  \"workflowId must not be null\"}"
        + "x".repeat(1_000);

    final var message = assertThrows(
        RuntimeException.class,
        () -> transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.UPDATED)))
        .getMessage();

    assertTrue(
        message.contains("The server said: \"{\"detail\": \"workflowId must not be null\"}xxx"),
        message);
    assertTrue(message.contains("x...\"."), "a long reason is cut: "
        + message);
    assertFalse(message.contains("x".repeat(400)), "the whole body went into the message");
    assertTrue(message.contains("\n1. "), "the steps are still there: "
        + message);

  }

  @Test
  @DisplayName("A refusal of a report which misses a field quotes the field the server named")
  public void aRefusalOfAMissingFieldQuotesTheServer() {

    status = 400;
    responseBody = "The request is not valid: 'timestamp' is missing.";

    final var message = assertThrows(
        RuntimeException.class,
        () -> transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.UPDATED)))
        .getMessage();

    assertTrue(
        message.contains("The server said: \"The request is not valid: 'timestamp' is missing.\"."),
        message);
    assertTrue(message.contains("\n4. A required field of the report is missing"), message);

  }

  @Test
  @DisplayName("A refusal of the credentials names the keys they are configured with")
  public void aRefusalOfTheCredentialsNamesTheirKeys() {

    status = 401;

    final var message = assertThrows(
        RuntimeException.class,
        () -> transport.registerWorkflowModule(EventFixture.workflowModule()))
        .getMessage();

    assertTrue(message.contains("'vanillabp.cockpit.rest.authentication.username'"), message);
    assertTrue(
        message.contains("'vanillabp.cockpit.rest.authentication.oauth.client-id'"), message);
    assertFalse(message.contains("could not read"), message);

  }

  @Test
  @DisplayName("A refusal of the caller names the role the server asks for")
  public void aForbiddenCallerIsToldTheRole() {

    status = 403;

    final var message = assertThrows(
        RuntimeException.class,
        () -> transport.registerWorkflowModule(EventFixture.workflowModule()))
        .getMessage();

    assertTrue(message.contains("the role 'BPMS-API'"), message);

  }

  @Test
  @DisplayName("Any other refusal points at the versions of the API")
  public void anotherRefusalPointsAtTheVersions() {

    status = 422;

    final var failure = assertThrows(
        RuntimeException.class,
        () -> transport.registerWorkflowModule(EventFixture.workflowModule()));

    assertTrue(PhaseTwoPermanentFailure.isPermanent(failure));
    assertTrue(failure.getMessage().contains("Check this:\n1. The workflow module"), failure.getMessage());

  }

  @Test
  @DisplayName("A cockpit server which does not handle the report ends the entry and says why")
  public void aReportTheServerDoesNotHandleIsGivenUp() {

    status = 501;

    final var failure = assertThrows(
        RuntimeException.class,
        () -> transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.UPDATED)));

    assertTrue(
        PhaseTwoPermanentFailure.isPermanent(failure),
        "a report the server does not handle would have been repeated until the outbox blocked it");
    final var message = failure.getMessage();
    assertTrue(message.contains("was refused with 501"), message);
    assertTrue(message.contains("\n1. The workflow module and the cockpit server speak"), message);
    assertTrue(message.contains("\n2. Something other than the cockpit server answered"), message);
    assertTrue(message.contains("'vanillabp.cockpit.rest.base-url'"), message);

  }

  @Test
  @DisplayName("A cockpit server which failed on its own side has the entry repeated")
  public void aServerFailureHasTheReportRepeated() {

    status = 500;

    final var failure = assertThrows(
        RuntimeException.class,
        () -> transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CREATED)));

    assertFalse(
        PhaseTwoPermanentFailure.isPermanent(failure),
        "a server which failed on its own side ended the report");

  }

  @Test
  @DisplayName("A cockpit server which cannot be reached has the entry repeated and is named")
  public void anUnreachableServerHasTheReportRepeated() {

    final var port = server.getAddress().getPort();
    server.stop(0);

    final var failure = assertThrows(
        RuntimeException.class,
        () -> transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CREATED)));

    assertFalse(
        PhaseTwoPermanentFailure.isPermanent(failure),
        "a server which could not be reached ended the report");
    assertTrue(failure.getMessage().contains("got no answer"), failure.getMessage());
    assertTrue(failure.getMessage().contains("localhost:%d".formatted(port)), failure.getMessage());

  }

  @Test
  @DisplayName("The transport says where it sends, for a message about a failure")
  public void theTransportSaysWhereItSends() {

    assertTrue(transport.describe().contains("REST"), transport.describe());

  }

}
