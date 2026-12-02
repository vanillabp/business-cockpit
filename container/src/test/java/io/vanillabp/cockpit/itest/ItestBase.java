package io.vanillabp.cockpit.itest;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.errors.TopicExistsException;
import org.awaitility.Awaitility;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mongodb.MongoDBContainer;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import com.sun.net.httpserver.HttpServer;

import io.vanillabp.integration.test.utils.ContainerImages;

/**
 * Base for black-box integration tests. It boots the complete application on a random port and
 * talks to it over HTTP only, the way real clients do. Nothing here and nothing in the tests built
 * on it touches a type of the web stack. That is why the suite survived the move from WebFlux to
 * Spring MVC unchanged.
 *
 * <p>All test classes share the same infrastructure. That is one MongoDB replica set container,
 * one Apache Kafka container and one stub HTTP server. The MongoDB has to be a replica set,
 * because change streams and the changeset migration need one. The stub server plays the
 * dev-shell simulator which the 'local' profile loads its users from. The profile 'basic-auth'
 * lets the tests log in with a user name and a password, instead of the provider the profile
 * 'local' sends a browser to. {@link ALoginAtAnOpenIdConnectProviderTest} tests that login. The
 * containers live in
 * static fields which are initialized once per JVM, and every test class uses the same context
 * configuration, so Spring caches a single application context.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "workerId=itest-worker", "bpms-api.kafka.group-id-suffix=itest", "bpms-api.kafka.topics.user-task="
            + ItestBase.KAFKA_USER_TASK_TOPIC, "bpms-api.kafka.topics.workflow="
                + ItestBase.KAFKA_WORKFLOW_TOPIC, "bpms-api.kafka.topics.workflow-module="
                    + ItestBase.KAFKA_WORKFLOW_MODULE_TOPIC,
        // the consumer group is created while the tests already produce, so do not skip
        // records published before the group's first assignment
        "spring.kafka.consumer.auto-offset-reset=earliest"
    })
@ActiveProfiles({
    "local", "basic-auth"
})
public abstract class ItestBase {

  public static final String KAFKA_USER_TASK_TOPIC = "itest-user-tasks";
  public static final String KAFKA_WORKFLOW_TOPIC = "itest-workflows";
  public static final String KAFKA_WORKFLOW_MODULE_TOPIC = "itest-modules";

  /** Credentials of the BPMS API basic-auth client as configured in application-local.yaml. */
  protected static final String BPMS_API_USER = "abc";
  protected static final String BPMS_API_PASSWORD = "123";

  /** Users served by the dev-shell simulator stub. The GUI password is always "test". */
  protected static final String USER_MARTIN = "martin";
  protected static final String USER_PETRA = "petra";
  protected static final String GUI_PASSWORD = "test";
  protected static final String GROUP_OF_MARTIN = "accounting";
  protected static final String GROUP_OF_PETRA = "sales";

  private static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB).withReplicaSet();
  private static final KafkaBroker KAFKA = new KafkaBroker();
  private static final HttpServer USERS_STUB;

  protected static final HttpClient HTTP = HttpClient
      .newBuilder()
      .connectTimeout(Duration.ofSeconds(10))
      .build();

  static {
    Startables.deepStart(MONGODB, KAFKA).join();
    USERS_STUB = startUsersStub();
    createKafkaTopics();
    Awaitility.setDefaultTimeout(Duration.ofSeconds(30));
    Awaitility.setDefaultPollInterval(Duration.ofMillis(250));
  }

  @DynamicPropertySource
  static void wireSharedInfrastructure(
      final DynamicPropertyRegistry registry) {

    registry.add("spring.mongodb.uri", () -> MONGODB.getReplicaSetUrl("business-cockpit"));
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    registry.add("dev-shell-simulator.users-uri",
        () -> "http://localhost:"
            + USERS_STUB.getAddress().getPort()
            + "/dev-shell/user");

  }

  private static HttpServer startUsersStub() {

    final var users = """
        [
          { "id": "martin", "email": "martin@example.com", "firstName": "Martin",
            "lastName": "Meier", "groups": [ "accounting", "bc-users" ] },
          { "id": "petra", "email": "petra@example.com", "firstName": "Petra",
            "lastName": "Huber", "groups": [ "sales", "bc-users" ] }
        ]
        """;
    try {
      final var server = HttpServer.create(new InetSocketAddress(0), 0);
      server.createContext("/dev-shell/user/all", exchange -> {
        final var body = users.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (var out = exchange.getResponseBody()) {
          out.write(body);
        }
      });
      server.start();
      return server;
    } catch (IOException e) {
      throw new IllegalStateException("Could not start users stub", e);
    }

  }

  private static void createKafkaTopics() {

    try (var admin = Admin.create(java.util.Map.of(
        "bootstrap.servers", KAFKA.getBootstrapServers()))) {
      final var topics = List.of(
          new NewTopic(KAFKA_USER_TASK_TOPIC, 1, (short) 1),
          new NewTopic(KAFKA_WORKFLOW_TOPIC, 1, (short) 1),
          new NewTopic(KAFKA_WORKFLOW_MODULE_TOPIC, 1, (short) 1));
      admin.createTopics(topics).all().get();
    } catch (ExecutionException e) {
      if (!(e.getCause() instanceof TopicExistsException)) {
        throw new IllegalStateException("Could not create Kafka topics", e);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while creating Kafka topics", e);
    }

  }

  protected static String kafkaBootstrapServers() {
    return KAFKA.getBootstrapServers();
  }

  @LocalServerPort
  protected int port;

  protected String url(
      final String path) {
    return "http://localhost:"
        + port
        + path;
  }

  protected static String unique(
      final String prefix) {
    return prefix
        + "-"
        + UUID.randomUUID();
  }

  protected static String isoNow() {
    return OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
  }

  protected static String basicAuth(
      final String user,
      final String password) {
    return "Basic "
        + Base64
            .getEncoder()
            .encodeToString((user
                + ":"
                + password).getBytes(StandardCharsets.UTF_8));
  }

  protected HttpResponse<String> send(
      final HttpRequest request) {

    try {
      return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new IllegalStateException("HTTP request failed", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("HTTP request interrupted", e);
    }

  }

  /**
   * The server leaves null properties out, so a missing leaf reads as null instead of failing. A
   * test can then assert an absent field, an unset assignee for example, the same way as a null
   * one.
   */
  private static final Configuration JSON_PATH_CONFIGURATION = Configuration
      .builder()
      .options(Option.DEFAULT_PATH_LEAF_TO_NULL)
      .build();

  protected static DocumentContext json(
      final HttpResponse<String> response) {
    return JsonPath.parse(response.body(), JSON_PATH_CONFIGURATION);
  }

  // BPMS API (basic auth on every request, like a real reporting system)

  protected HttpResponse<String> bpmsV1_1(
      final String path,
      final String jsonBody) {

    return send(HttpRequest
        .newBuilder(URI.create(url("/bpms/api/v1_1"
            + path)))
        .header("Authorization", basicAuth(BPMS_API_USER, BPMS_API_PASSWORD))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
        .build());

  }

  /**
   * Registers a workflow module the way a module with a {@code WorkflowModuleDetailsProvider} does.
   * It names the groups of both users, so both see the module. A module which names no group is
   * hidden from every user, and the tests which are about that register on their own.
   */
  protected void registerWorkflowModule(
      final String workflowModuleId,
      final String uri) {

    final var response = bpmsV1_1(
        "/workflow-module/"
            + workflowModuleId,
        """
            {
              "id": "%s",
              "uri": "%s",
              "taskProviderApiUriPath": "/task-provider/v1",
              "workflowProviderApiUriPath": "/workflow-provider/v1",
              "accessibleToGroups": [ "%s", "%s" ]
            }
            """.formatted(workflowModuleId, uri, GROUP_OF_MARTIN, GROUP_OF_PETRA));
    if (response.statusCode() != 200) {
      throw new IllegalStateException(
          "Could not register workflow module '"
              + workflowModuleId
              + "': HTTP "
              + response.statusCode()
              + " "
              + response.body());
    }

  }

  // GUI API (login by basic auth once, then the JWT cookie like the SPA does)

  /**
   * Authenticates like the web app. The first request carries basic auth, and the response sets
   * the JWT cookie which authenticates every request after it.
   *
   * @return the cookie pair "bc=..." to be sent as Cookie header
   */
  protected String loginToGui(
      final String userId) {

    final var response = send(HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1/app/current-user")))
        .header("Authorization", basicAuth(userId, GUI_PASSWORD))
        .GET()
        .build());
    return response
        .headers()
        .allValues("set-cookie")
        .stream()
        .filter(cookie -> cookie.startsWith("bc="))
        .map(cookie -> cookie.substring(0, cookie.indexOf(';')))
        .findFirst()
        .orElseThrow(() -> new IllegalStateException(
            "Login of '"
                + userId
                + "' did not set the JWT cookie; HTTP "
                + response.statusCode()));

  }

  protected HttpResponse<String> guiGet(
      final String cookie,
      final String path) {

    return send(HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1"
            + path)))
        .header("Cookie", cookie)
        .GET()
        .build());

  }

  protected HttpResponse<String> guiPost(
      final String cookie,
      final String path,
      final String jsonBody) {

    return send(HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1"
            + path)))
        .header("Cookie", cookie)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
        .build());

  }

  protected HttpResponse<String> guiPatch(
      final String cookie,
      final String path,
      final String jsonBody) {

    final var builder = HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1"
            + path)))
        .header("Cookie", cookie);
    if (jsonBody == null) {
      builder.method("PATCH", HttpRequest.BodyPublishers.noBody());
    } else {
      builder
          .header("Content-Type", "application/json")
          .method("PATCH", HttpRequest.BodyPublishers.ofString(jsonBody));
    }
    return send(builder.build());

  }

  protected HttpResponse<String> guiPut(
      final String cookie,
      final String path,
      final String jsonBody) {

    return send(HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1"
            + path)))
        .header("Cookie", cookie)
        .header("Content-Type", "application/json")
        .PUT(HttpRequest.BodyPublishers.ofString(jsonBody))
        .build());

  }

  /**
   * Reports a user task the way a workflow module does. The full text carries the token, so a
   * list filtered by it shows only the test's own tasks.
   *
   * @param moduleId The workflow module, registered already
   * @param token The token the test filters its lists by
   * @param workflowId The workflow the task belongs to
   * @param whoSeesIt The fields which say who sees the task, like {@code "assignee": "martin"}
   * @return The id of the task
   */
  protected String reportUserTask(
      final String moduleId,
      final String token,
      final String workflowId,
      final String whoSeesIt) {

    final var userTaskId = unique("task");
    final var response = bpmsV1_1("/usertask/created", """
        {
          "id": "%s",
          "userTaskId": "%s",
          "timestamp": "%s",
          "workflowModuleId": "%s",
          "workflowId": "%s",
          "bpmnProcessId": "taxi-ride",
          "title": { "en": "Do ride" },
          "taskDefinition": "do-ride",
          "uiUriPath": "/remoteEntry.js",
          "uiUriType": "WEBPACK_MF_REACT",
          "detailsFulltextSearch": "%s",
          %s
        }
        """.formatted(unique("event"), userTaskId, isoNow(), moduleId, workflowId, token, whoSeesIt));
    if (response.statusCode() != 200) {
      throw new IllegalStateException("Could not report user task: HTTP "
          + response.statusCode()
          + " "
          + response.body());
    }
    return userTaskId;

  }

  /**
   * Reports that a user task was completed, the way a workflow module does.
   *
   * @param moduleId The workflow module of the task
   * @param token The token the test filters its lists by
   * @param userTaskId The task, reported already
   */
  protected void reportUserTaskCompleted(
      final String moduleId,
      final String token,
      final String userTaskId) {

    final var response = bpmsV1_1("/usertask/"
        + userTaskId
        + "/completed", """
            {
              "id": "%s",
              "userTaskId": "%s",
              "timestamp": "%s",
              "initiator": "martin",
              "workflowModuleId": "%s",
              "bpmnProcessId": "taxi-ride",
              "title": { "en": "Do ride" },
              "taskDefinition": "do-ride",
              "uiUriPath": "/remoteEntry.js",
              "uiUriType": "WEBPACK_MF_REACT",
              "detailsFulltextSearch": "%s"
            }
            """.formatted(unique("event"), userTaskId, isoNow(), moduleId, token));
    if (response.statusCode() != 200) {
      throw new IllegalStateException("Could not report the completion: HTTP "
          + response.statusCode()
          + " "
          + response.body());
    }

  }

  /**
   * Reports a workflow the way a workflow module does, or its completion.
   *
   * @param moduleId The workflow module, registered already
   * @param token The token the test filters its lists by
   * @param workflowId The id of the workflow
   * @param what {@code "created"} or {@code "completed"}
   */
  protected void reportWorkflow(
      final String moduleId,
      final String token,
      final String workflowId,
      final String what) {

    reportWorkflow(moduleId, token, workflowId, what, null);

  }

  /**
   * Reports a workflow the way a workflow module does, or its completion, with a business id.
   *
   * @param moduleId The workflow module, registered already
   * @param token The token the test filters its lists by
   * @param workflowId The id of the workflow
   * @param what {@code "created"} or {@code "completed"}
   * @param businessId The business id of the workflow, or {@code null} for none
   */
  protected void reportWorkflow(
      final String moduleId,
      final String token,
      final String workflowId,
      final String what,
      final String businessId) {

    final var response = bpmsV1_1("/workflow/"
        + ("created".equals(what) ? "" : workflowId
            + "/")
        + what,
        """
            {
              "id": "%s",
              "workflowId": "%s",
              "timestamp": "%s",
              "workflowModuleId": "%s",
              "bpmnProcessId": "taxi-ride",
              "bpmnProcessVersion": "1",
              "initiator": "martin",
              "title": { "en": "Ride request" },
              "uiUriPath": "/remoteEntry.js",
              "uiUriType": "WEBPACK_MF_REACT",
              "detailsFulltextSearch": "%s"%s
            }
            """.formatted(unique("event"), workflowId, isoNow(), moduleId, token,
            businessId == null ? "" : ", \"businessId\": \"%s\"".formatted(businessId)));
    if (response.statusCode() != 200) {
      throw new IllegalStateException("Could not report the workflow: HTTP "
          + response.statusCode()
          + " "
          + response.body());
    }

  }

  /**
   * Opens the update stream the way a browser does and collects its lines while it runs.
   *
   * @param cookie The login of the user the stream is opened for
   * @return The lines received so far, filled by a thread of its own
   */
  protected Queue<String> openEventStream(
      final String cookie) {

    final var request = HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1/updates")))
        .header("Cookie", cookie)
        .header("Accept", "text/event-stream")
        .GET()
        .build();
    final var response = HTTP
        .sendAsync(request, HttpResponse.BodyHandlers.ofLines())
        .join();
    if (response.statusCode() != 200) {
      throw new IllegalStateException("Could not open the update stream: HTTP "
          + response.statusCode());
    }

    final var lines = new ConcurrentLinkedQueue<String>();
    final var reader = new Thread(() -> {
      try {
        response.body().forEach(lines::add);
      } catch (RuntimeException e) {
        // the stream never completes. The read ends when the JVM shuts down
      }
    }, "sse-reader");
    reader.setDaemon(true);
    reader.start();
    return lines;

  }

  /**
   * How many update events the stream has delivered about one user task. The payload is written
   * as indented JSON, one {@code data:} line per property, so the id appears on a line of its own
   * and counting those lines counts the events.
   *
   * @param userTaskId The task
   * @param lines The lines of the stream
   * @return The number of events
   */
  protected static long eventsAbout(
      final String userTaskId,
      final Queue<String> lines) {

    return lines
        .stream()
        .filter(line -> line.startsWith("data:") && line.contains(userTaskId))
        .count();

  }

  /**
   * Fetches the current user's task list filtered by a fulltext token, which isolates the test's
   * own tasks from those created by other tests sharing the application context.
   */
  protected DocumentContext userTaskList(
      final String cookie,
      final String fulltextToken,
      final String mode) {

    final var response = guiPost(cookie, "/usertask", """
        {
          "pageNumber": 0,
          "pageSize": 50,
          "searchQueries": [ { "query": "%s" } ],
          "sortAscending": true,
          "mode": "%s"
        }
        """.formatted(fulltextToken, mode));
    if (response.statusCode() != 200) {
      throw new IllegalStateException(
          "Task list request failed: HTTP "
              + response.statusCode()
              + " "
              + response.body());
    }
    return json(response);

  }

  protected DocumentContext workflowList(
      final String cookie,
      final String fulltextToken,
      final String mode) {

    final var response = guiPost(cookie, "/workflow", """
        {
          "pageNumber": 0,
          "pageSize": 50,
          "searchQueries": [ { "query": "%s" } ],
          "sortAscending": true,
          "mode": "%s"
        }
        """.formatted(fulltextToken, mode));
    if (response.statusCode() != 200) {
      throw new IllegalStateException(
          "Workflow list request failed: HTTP "
              + response.statusCode()
              + " "
              + response.body());
    }
    return json(response);

  }

}
