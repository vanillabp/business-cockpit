package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import com.sun.net.httpserver.HttpServer;

import io.vanillabp.cockpit.gui.api.v1.client.OfficialCurrentUserApi;
import io.vanillabp.cockpit.gui.api.v1.client.OfficialGuiApiPath;
import io.vanillabp.cockpit.gui.api.v1.client.OfficialTasklistApi;
import io.vanillabp.cockpit.gui.api.v1.client.OfficialWorkflowModulesApi;
import io.vanillabp.cockpit.gui.api.v1.client.OfficialWorkflowlistApi;
import io.vanillabp.cockpit.gui.api.v1.client.model.SearchQuery;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskRetrieveMode;
import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksRequest;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowRetrieveMode;
import io.vanillabp.cockpit.gui.api.v1.client.model.WorkflowsRequest;

/**
 * Base of the tests which check what the skill {@code business-cockpit-creator} promises about
 * the server. A user interface the skill generates calls the cockpit with a client generated from
 * the OpenAPI file of the official GUI API. So these tests call the running cockpit with the
 * client generated from the same file, and send a request by hand only where the client cannot
 * express it, like a field which is missing or a value no enum knows.
 * <p>
 * Each test names the sentence of the skill it checks. When a test turns red, the skill says
 * something the server no longer does, and one of the two has to change.
 */
public abstract class GuiApiSkillTestBase extends ItestBase {

  /** The base path of everything the user may work on. */
  protected static final String ALL_TASKS = OfficialGuiApiPath.PATH;

  /** The base path of what is the user's own. */
  protected static final String OWN_TASKS = OfficialGuiApiPath.PATH
      + "/current-user";

  /** The base path of what the user's groups may claim. */
  protected static final String GROUP_TASKS = OfficialGuiApiPath.PATH
      + "/user-roles";

  /** The page size of the lists of these tests, large enough for every test's own rows. */
  protected static final int PAGE_SIZE = 50;

  /**
   * Creates a client of the official GUI API, as the user interface does.
   *
   * @param <T> the interface of the client
   * @param cookie the login cookie, or {@code null} for a request without a login
   * @param basePath the base path the client calls
   * @param api the interface of the client
   * @return the client
   */
  protected <T> T client(
      final String cookie,
      final String basePath,
      final Class<T> api) {

    final var builder = RestClient
        .builder()
        .baseUrl(url(basePath));
    if (cookie != null) {
      builder.defaultHeader(HttpHeaders.COOKIE, cookie);
    }
    return HttpServiceProxyFactory
        .builderFor(RestClientAdapter.create(builder.build()))
        .build()
        .createClient(api);

  }

  /**
   * The task lists below the base path of everything the user may work on.
   *
   * @param cookie the login cookie
   * @return the client
   */
  protected OfficialTasklistApi tasklist(
      final String cookie) {
    return client(cookie, ALL_TASKS, OfficialTasklistApi.class);
  }

  /**
   * The case lists.
   *
   * @param cookie the login cookie
   * @return the client
   */
  protected OfficialWorkflowlistApi workflowlist(
      final String cookie) {
    return client(cookie, ALL_TASKS, OfficialWorkflowlistApi.class);
  }

  /**
   * The user signed in.
   *
   * @param cookie the login cookie, or {@code null}
   * @return the client
   */
  protected OfficialCurrentUserApi currentUser(
      final String cookie) {
    return client(cookie, ALL_TASKS, OfficialCurrentUserApi.class);
  }

  /**
   * The workflow modules.
   *
   * @param cookie the login cookie
   * @return the client
   */
  protected OfficialWorkflowModulesApi workflowModules(
      final String cookie) {
    return client(cookie, ALL_TASKS, OfficialWorkflowModulesApi.class);
  }

  /**
   * The answer of a call the server refuses.
   *
   * @param call the call
   * @return what the client threw
   */
  protected static HttpClientErrorException refused(
      final ThrowingCallable call) {

    final var refusal = catchThrowableOfType(HttpClientErrorException.class, call);
    if (refusal == null) {
      throw new AssertionError("The server answered the call, and the skill says it refuses it");
    }
    return refusal;

  }

  /**
   * The status of a call the server refuses.
   *
   * @param call the call
   * @return the status
   */
  protected static HttpStatus statusOf(
      final ThrowingCallable call) {
    return HttpStatus.valueOf(refused(call).getStatusCode().value());
  }

  /**
   * A full-text filter on the token of a test, so a list holds that test's own rows only.
   *
   * @param token the token
   * @return the filter
   */
  protected static SearchQuery onlyRowsOf(
      final String token) {
    return new SearchQuery().query(token);
  }

  /**
   * The first page of a task list with every task of a test, open and ended.
   *
   * @param token the token of the test
   * @return the request
   */
  protected static UserTasksRequest allTasksOf(
      final String token) {

    return new UserTasksRequest()
        .pageNumber(0)
        .pageSize(PAGE_SIZE)
        .mode(UserTaskRetrieveMode.ALL)
        .searchQueries(List.of(onlyRowsOf(token)));

  }

  /**
   * The first page of a case list with every case of a test, active and ended.
   *
   * @param token the token of the test
   * @return the request
   */
  protected static WorkflowsRequest allCasesOf(
      final String token) {

    return new WorkflowsRequest()
        .pageNumber(0)
        .pageSize(PAGE_SIZE)
        .mode(WorkflowRetrieveMode.ALL)
        .searchQueries(List.of(onlyRowsOf(token)));

  }

  /**
   * Reports a user task with the fields a test chooses, the way a workflow module does.
   *
   * @param moduleId the workflow module, registered already
   * @param workflowId the case of the task
   * @param fields more fields of the report, in JSON, like the full text and who sees the task
   * @return the id of the task
   */
  protected String reportTask(
      final String moduleId,
      final String workflowId,
      final String fields) {

    final var userTaskId = unique("task");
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
          "uiUriPath": "/remoteEntry.js",
          "uiUriType": "WEBPACK_MF_REACT",
          %s
        }
        """.formatted(unique("event"), userTaskId, isoNow(), moduleId, workflowId, fields));
    if (response.statusCode() != HttpStatus.OK.value()) {
      throw new IllegalStateException("Could not report the user task: HTTP "
          + response.statusCode()
          + " "
          + response.body());
    }
    return userTaskId;

  }

  /**
   * Reports a case with the fields a test chooses, the way a workflow module does.
   *
   * @param moduleId the workflow module, registered already
   * @param fields more fields of the report, in JSON, like the full text and the business data
   * @return the id of the case
   */
  protected String reportCase(
      final String moduleId,
      final String fields) {

    final var workflowId = unique("case");
    final var response = bpmsV1_1("/workflow/created", """
        {
          "id": "%s",
          "workflowId": "%s",
          "timestamp": "%s",
          "workflowModuleId": "%s",
          "bpmnProcessId": "loan-approval",
          "bpmnProcessVersion": "1",
          "title": { "en": "Loan approval" },
          "uiUriPath": "/remoteEntry.js",
          "uiUriType": "WEBPACK_MF_REACT",
          %s
        }
        """.formatted(unique("event"), workflowId, isoNow(), moduleId, fields));
    if (response.statusCode() != HttpStatus.OK.value()) {
      throw new IllegalStateException("Could not report the case: HTTP "
          + response.statusCode()
          + " "
          + response.body());
    }
    return workflowId;

  }

  /**
   * Reports that a user task ended, the way a workflow module does. The report carries the full
   * text again, so the task stays in the lists of its test.
   *
   * @param moduleId the workflow module of the task
   * @param fulltext the full text of the task
   * @param userTaskId the task
   * @param how {@code completed} or {@code cancelled}
   */
  protected void endTask(
      final String moduleId,
      final String fulltext,
      final String userTaskId,
      final String how) {

    report("/usertask/"
        + userTaskId
        + "/"
        + how, """
            {
              "id": "%s",
              "userTaskId": "%s",
              "timestamp": "%s",
              "initiator": "olivia",
              "workflowModuleId": "%s",
              "bpmnProcessId": "loan-approval",
              "title": { "en": "Assess the risk" },
              "taskDefinition": "assess-risk",
              "uiUriPath": "/remoteEntry.js",
              "uiUriType": "WEBPACK_MF_REACT",
              "detailsFulltextSearch": "%s"
            }
            """.formatted(unique("event"), userTaskId, isoNow(), moduleId, fulltext));

  }

  /**
   * Reports that a case ended, the way a workflow module does. The report carries the full text
   * again, so the case stays in the lists of its test.
   *
   * @param moduleId the workflow module of the case
   * @param fulltext the full text of the case
   * @param workflowId the case
   * @param how {@code completed} or {@code cancelled}
   */
  protected void endCase(
      final String moduleId,
      final String fulltext,
      final String workflowId,
      final String how) {

    report("/workflow/"
        + workflowId
        + "/"
        + how, """
            {
              "id": "%s",
              "workflowId": "%s",
              "timestamp": "%s",
              "initiator": "olivia",
              "workflowModuleId": "%s",
              "bpmnProcessId": "loan-approval",
              "bpmnProcessVersion": "1",
              "title": { "en": "Loan approval" },
              "uiUriPath": "/remoteEntry.js",
              "uiUriType": "WEBPACK_MF_REACT",
              "detailsFulltextSearch": "%s"
            }
            """.formatted(unique("event"), workflowId, isoNow(), moduleId, fulltext));

  }

  /**
   * Reports that the process instance of a user task was suspended or activated again.
   *
   * @param userTaskId the task
   * @param what {@code suspended} or {@code activated}
   */
  protected void suspensionOfTask(
      final String userTaskId,
      final String what) {

    report("/usertask/"
        + userTaskId
        + "/"
        + what, """
            { "id": "%s", "userTaskId": "%s", "timestamp": "%s", "initiator": "olivia" }
            """.formatted(unique("event"), userTaskId, isoNow()));

  }

  /**
   * Reports that the process instance of a case was suspended or activated again.
   *
   * @param workflowId the case
   * @param what {@code suspended} or {@code activated}
   */
  protected void suspensionOfCase(
      final String workflowId,
      final String what) {

    report("/workflow/"
        + workflowId
        + "/"
        + what, """
            { "id": "%s", "workflowId": "%s", "timestamp": "%s", "initiator": "olivia" }
            """.formatted(unique("event"), workflowId, isoNow()));

  }

  private void report(
      final String path,
      final String body) {

    final var response = bpmsV1_1(path, body);
    if (response.statusCode() != HttpStatus.OK.value()) {
      throw new IllegalStateException("Could not report "
          + path
          + ": HTTP "
          + response.statusCode()
          + " "
          + response.body());
    }

  }

  /**
   * A workflow module behind the cockpit's proxy. It answers every request and remembers the
   * cookie of the last one.
   *
   * @param server the server of the module
   * @param requests how many requests reached the module
   * @param cookie the cookie of the last request which reached the module
   */
  protected record ModuleStub(
                              HttpServer server,
                              AtomicInteger requests,
                              AtomicReference<String> cookie) {

    /**
     * The address the module registers.
     *
     * @return the address
     */
    public String uri() {
      return "http://localhost:"
          + server.getAddress().getPort();
    }

    /** Stops the module. */
    public void stop() {
      server.stop(0);
    }

  }

  /**
   * Starts a workflow module behind the cockpit's proxy.
   *
   * @return the module, to be stopped by the test
   */
  protected static ModuleStub startModuleStub() {

    try {
      final var server = HttpServer.create(new InetSocketAddress(0), 0);
      final var stub = new ModuleStub(server, new AtomicInteger(), new AtomicReference<>());
      server.createContext("/", exchange -> {
        stub.requests().incrementAndGet();
        stub.cookie().set(exchange.getRequestHeaders().getFirst(HttpHeaders.COOKIE));
        final var body = "from the module".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(HttpStatus.OK.value(), body.length);
        try (var out = exchange.getResponseBody()) {
          out.write(body);
        }
      });
      server.start();
      return stub;
    } catch (IOException e) {
      throw new IllegalStateException("Could not start the workflow module", e);
    }

  }

}
