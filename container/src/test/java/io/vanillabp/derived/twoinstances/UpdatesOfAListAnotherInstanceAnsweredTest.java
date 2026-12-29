package io.vanillabp.derived.twoinstances;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.testcontainers.mongodb.MongoDBContainer;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;

import io.vanillabp.cockpit.BusinessCockpitStandaloneApplication;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.workflowlist.WorkflowVisibility;
import io.vanillabp.cockpit.workflowlist.api.v1.AbstractWorkflowListGuiApiController;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Two instances of the cockpit run on one database, and a load balancer sends each request to any
 * of them. Here the update stream is open at one instance, and every list and every change goes to
 * the other one. The browser still has to hear of everything which concerns its lists.
 *
 * <p>The test lives outside the packages the cockpit scans. Its own list, which shows more than the
 * default view, would otherwise become part of every other test of this module.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class UpdatesOfAListAnotherInstanceAnsweredTest {

  private static final String MARTIN = "martin";

  private static final String MODULE = "two-instances";

  private static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB)
      .withReplicaSet();

  private static final HttpClient HTTP = HttpClient
      .newBuilder()
      .connectTimeout(Duration.ofSeconds(10))
      .build();

  private static HttpServer usersStub;

  private static ConfigurableApplicationContext holdsTheStream;

  private static ConfigurableApplicationContext answersTheLists;

  /** Petra is the support team and sees every case. Everybody else sees what is addressed to them. */
  @RestController
  @RequestMapping(path = "/gui/api/v1/support")
  static class CasesOfTheSupportTeam extends AbstractWorkflowListGuiApiController {

    @Override
    protected WorkflowVisibility workflowsVisibleTo(
        final UserDetails currentUser) {

      return currentUser.getId().equals("petra")
          ? WorkflowVisibility.everyWorkflow()
          : WorkflowVisibility.workflowsAddressedTo(currentUser);

    }

  }

  /**
   * The cases of one team. The request names the team, so this list cannot say what it shows when an
   * update stream opens. A stream which would not open because of it fails every test here.
   */
  @RestController
  @RequestMapping(path = "/gui/api/v1/team")
  static class CasesOfATeam extends AbstractWorkflowListGuiApiController {

    @Override
    protected WorkflowVisibility workflowsVisibleTo(
        final UserDetails currentUser) {

      final var request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
      return new WorkflowVisibility(false, null, List.of(Objects.requireNonNull(request.getParameter("team"))));

    }

  }

  private String martin;

  private Queue<String> streamOfMartin;

  @BeforeAll
  static void startBothInstances() throws IOException {

    MONGODB.start();
    usersStub = startUsersStub();
    holdsTheStream = startAnInstance("holds-the-stream");
    answersTheLists = startAnInstance("answers-the-lists");
    assertThat(report("/workflow-module/"
        + MODULE, """
            { "id": "%s", "uri": "http://localhost:65000", "accessibleToGroups": [ "bc-users" ] }
            """.formatted(MODULE)).statusCode()).isEqualTo(HttpStatus.OK.value());

  }

  @AfterAll
  static void stopEverything() {

    for (final var instance : new ConfigurableApplicationContext[]{
        answersTheLists, holdsTheStream
    }) {
      if (instance != null) {
        instance.close();
      }
    }
    if (usersStub != null) {
      usersStub.stop(0);
    }
    MONGODB.stop();

  }

  @BeforeEach
  void martinOpensHisStream() {

    martin = login(MARTIN);
    streamOfMartin = openStream(martin);

  }

  @Test
  void aTaskWhichIsTakenAwayLeavesTheList() {

    final var task = createTask("\"assignee\": \"martin\", \"candidateGroups\": [ \"sales\" ]");
    await().untilAsserted(() -> assertThat(streamOfMartin).anyMatch(line -> line.contains(task)));
    final var rowHash = rowHashInTheTaskList(martin, task);

    final var linesBefore = streamOfMartin.size();
    changeInTheGui(martin, "/usertask/"
        + task
        + "/claim?unclaim=true");

    await().untilAsserted(() -> assertThat(hintsIn(streamOfMartin)).contains(rowHash));
    assertThat(streamOfMartin.stream().skip(linesBefore))
        .as("the stream does not name a task its person may not see")
        .noneMatch(line -> line.contains(task));
    assertThat(tasksOf(martin)).doesNotContain(task);

  }

  @Test
  void aCaseWhichIsTakenAwayLeavesTheList() {

    final var workflow = reportCase("created", id("case"), "accounting");
    await().untilAsserted(() -> assertThat(streamOfMartin).anyMatch(line -> line.contains(workflow)));
    final var rowHash = this.<List<String>>read(
        list(martin, "/workflow", "{ \"pageNumber\": 0, \"pageSize\": 100 }"),
        "$.workflows[?(@.id == '%s')].rowHash".formatted(workflow)).getFirst();

    final var linesBefore = streamOfMartin.size();
    reportCase("updated", workflow, "sales");

    await().untilAsserted(() -> assertThat(hintsIn(streamOfMartin)).contains(rowHash));
    assertThat(streamOfMartin.stream().skip(linesBefore)).noneMatch(line -> line.contains(workflow));

  }

  /**
   * The hint goes to people who never knew the entity as well. They must not learn its id, and two
   * people must not find out that they got a hint about the same one.
   */
  @Test
  void aHintTellsNobodyWhichEntityItIsAbout() {

    final var streamOfPaul = openStream(login("paul"));

    final var workflow = reportCase("created", id("case"), "sales");
    reportCase("updated", workflow, "purchasing");

    await().untilAsserted(() -> {
      assertThat(hintsIn(streamOfMartin)).isNotEmpty();
      assertThat(hintsIn(streamOfPaul)).isNotEmpty();
    });
    assertThat(streamOfMartin).noneMatch(line -> line.contains(workflow));
    assertThat(streamOfPaul).noneMatch(line -> line.contains(workflow));
    assertThat(hintsIn(streamOfPaul)).doesNotContainAnyElementsOf(hintsIn(streamOfMartin));

  }

  /**
   * Nobody loses the sight of the task by any of these changes, so no stream gets a hint. The last
   * step takes a case away. Its hint arrives after everything else would have.
   */
  @Test
  void noChangeSendsAHintWhileNobodyLosesTheSight() {

    final var streamOfPetra = openStream(login("petra"));
    final var task = createTask("\"candidateGroups\": [ \"accounting\" ]");
    changeInTheGui(martin, "/usertask/"
        + task
        + "/claim");
    changeInTheGui(martin, "/usertask/"
        + task
        + "/mark-as-read");
    assertThat(report("/usertask/"
        + task
        + "/updated", taskReport(task, "\"title\": { \"en\": \"Another title\" }")).statusCode())
        .isEqualTo(HttpStatus.OK.value());
    assertThat(report("/usertask/"
        + task
        + "/completed", taskReport(task, "\"title\": { \"en\": \"Done\" }")).statusCode())
        .isEqualTo(HttpStatus.OK.value());

    final var workflow = reportCase("created", id("case"), "purchasing");
    reportCase("updated", workflow, "warehouse");

    await().untilAsserted(() -> assertThat(hintsIn(streamOfMartin)).isNotEmpty());
    assertThat(hintsIn(streamOfMartin)).hasSize(1);
    // petra may see every case, so she gets the normal event and no hint at all
    await().untilAsserted(() -> assertThat(streamOfPetra).anyMatch(line -> line.contains(workflow)));
    assertThat(hintsIn(streamOfPetra)).isEmpty();

  }

  /** The list of the support team shows more than the default view of petra. */
  @Test
  void aListWithMoreThanTheDefaultViewHearsOfNewAndOfChangedEntries() {

    final var petra = login("petra");
    final var streamOfPetra = openStream(petra);
    list(petra, "/support/workflow", "{ \"pageNumber\": 0, \"pageSize\": 100 }");

    final var workflow = reportCase("created", id("case"), "accounting");
    await().untilAsserted(() -> assertThat(eventsAbout(workflow, streamOfPetra)).isEqualTo(1));

    reportCase("updated", workflow, "accounting");
    await().untilAsserted(() -> assertThat(eventsAbout(workflow, streamOfPetra)).isEqualTo(2));

  }

  /**
   * The stream does not know what this list shows, so it hears nothing of a new entry. That one of
   * its entries is taken away reaches it all the same, because the hint needs no view.
   */
  @Test
  void aListWhichReadsItsRequestStillLosesAnEntryWhichIsTakenAway() {

    final var workflow = reportCase("created", id("case"), "canteen");
    final var rowHash = this.<List<String>>read(
        list(martin, "/team/workflow?team=canteen", "{ \"pageNumber\": 0, \"pageSize\": 100 }"),
        "$.workflows[?(@.id == '%s')].rowHash".formatted(workflow)).getFirst();

    reportCase("updated", workflow, "sales");

    await().untilAsserted(() -> assertThat(hintsIn(streamOfMartin)).contains(rowHash));
    assertThat(eventsAbout(workflow, streamOfMartin)).isZero();

  }

  private static long eventsAbout(
      final String entityId,
      final Queue<String> stream) {

    return stream.stream().filter(line -> line.contains(entityId)).count();

  }

  /** The hashes of all hints the stream got. The events with an id carry none. */
  private static List<String> hintsIn(
      final Queue<String> stream) {

    return stream
        .stream()
        .filter(line -> line.contains("\"rowHash\""))
        .map(line -> line.replaceAll(".*\"rowHash\"\\s*:\\s*\"([^\"]+)\".*", "$1"))
        .toList();

  }

  private String rowHashInTheTaskList(
      final String cookie,
      final String task) {

    return this.<List<String>>read(
        list(cookie, "/usertask", "{ \"pageNumber\": 0, \"pageSize\": 100 }"),
        "$.userTasks[?(@.id == '%s')].rowHash".formatted(task)).getFirst();

  }

  private List<String> tasksOf(
      final String cookie) {

    return read(list(cookie, "/usertask", "{ \"pageNumber\": 0, \"pageSize\": 100 }"), "$.userTasks[*].id");

  }

  private <T> T read(
      final HttpResponse<String> answer,
      final String path) {

    return JsonPath.read(answer.body(), path);

  }

  private static String createTask(
      final String whoSeesIt) {

    final var task = id("task");
    assertThat(report("/usertask/created", taskReport(task, whoSeesIt)).statusCode())
        .isEqualTo(HttpStatus.OK.value());
    return task;

  }

  private static String taskReport(
      final String task,
      final String more) {

    return """
        { "id": "%s", "userTaskId": "%s", "timestamp": "%s", "workflowModuleId": "%s",
          "bpmnProcessId": "taxi-ride", "taskDefinition": "do-ride", "uiUriPath": "/remoteEntry.js",
          "uiUriType": "WEBPACK_MF_REACT", %s %s }
        """.formatted(id("event"), task, OffsetDateTime.now(), MODULE,
        more.contains("title") ? "" : "\"title\": { \"en\": \"Do ride\" },", more);

  }

  private static String reportCase(
      final String what,
      final String workflow,
      final String group) {

    assertThat(report("/workflow/"
        + ("created".equals(what) ? what : workflow
            + "/"
            + what),
        """
            { "id": "%s", "workflowId": "%s", "timestamp": "%s", "workflowModuleId": "%s",
              "bpmnProcessId": "taxi-ride", "bpmnProcessVersion": "1", "initiator": "martin",
              "title": { "en": "Ride" }, "uiUriPath": "/remoteEntry.js",
              "uiUriType": "WEBPACK_MF_REACT", "accessibleToGroups": [ "%s" ] }
            """.formatted(id("event"), workflow, OffsetDateTime.now(), MODULE, group)).statusCode())
        .isEqualTo(HttpStatus.OK.value());
    return workflow;

  }

  private static String id(
      final String prefix) {

    return prefix
        + "-"
        + UUID.randomUUID();

  }

  private static HttpResponse<String> report(
      final String path,
      final String body) {

    return send(HttpRequest
        .newBuilder(at(answersTheLists, "/bpms/api/v1_1"
            + path))
        .header(HttpHeaders.AUTHORIZATION, basic("abc", "123"))
        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build());

  }

  private static HttpResponse<String> list(
      final String cookie,
      final String path,
      final String body) {

    final var answer = send(HttpRequest
        .newBuilder(at(answersTheLists, "/gui/api/v1"
            + path))
        .header(HttpHeaders.COOKIE, cookie)
        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build());
    assertThat(answer.statusCode()).isEqualTo(HttpStatus.OK.value());
    return answer;

  }

  private static void changeInTheGui(
      final String cookie,
      final String path) {

    assertThat(send(HttpRequest
        .newBuilder(at(answersTheLists, "/gui/api/v1"
            + path))
        .header(HttpHeaders.COOKIE, cookie)
        .method("PATCH", HttpRequest.BodyPublishers.noBody())
        .build()).statusCode()).isEqualTo(HttpStatus.OK.value());

  }

  private static String login(
      final String user) {

    return send(HttpRequest
        .newBuilder(at(answersTheLists, "/gui/api/v1/app/current-user"))
        .header(HttpHeaders.AUTHORIZATION, basic(user, "test"))
        .GET()
        .build())
        .headers()
        .allValues(HttpHeaders.SET_COOKIE)
        .stream()
        .filter(cookie -> cookie.startsWith("bc="))
        .map(cookie -> cookie.substring(0, cookie.indexOf(';')))
        .findFirst()
        .orElseThrow();

  }

  private static Queue<String> openStream(
      final String cookie) {

    final var answer = HTTP
        .sendAsync(HttpRequest
            .newBuilder(at(holdsTheStream, "/gui/api/v1/updates"))
            .header(HttpHeaders.COOKIE, cookie)
            .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
            .GET()
            .build(), HttpResponse.BodyHandlers.ofLines())
        .join();
    assertThat(answer.statusCode()).isEqualTo(HttpStatus.OK.value());
    final var lines = new ConcurrentLinkedQueue<String>();
    Thread.ofPlatform().daemon().start(() -> {
      try {
        answer.body().forEach(lines::add);
      } catch (RuntimeException e) {
        // the stream ends with the cockpit
      }
    });
    await().untilAsserted(() -> assertThat(lines).anyMatch(line -> line.equals("event:ping")));
    return lines;

  }

  private static HttpResponse<String> send(
      final HttpRequest request) {

    try {
      return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new IllegalStateException("The request failed", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("The request was interrupted", e);
    }

  }

  private static String basic(
      final String user,
      final String password) {

    return "Basic "
        + Base64.getEncoder().encodeToString((user
            + ":"
            + password).getBytes(StandardCharsets.UTF_8));

  }

  private static URI at(
      final ConfigurableApplicationContext instance,
      final String path) {

    return URI.create("http://localhost:"
        + ((WebServerApplicationContext) instance).getWebServer().getPort()
        + path);

  }

  private static ConfigurableApplicationContext startAnInstance(
      final String workerId) {

    return new SpringApplicationBuilder(BusinessCockpitStandaloneApplication.class, CasesOfTheSupportTeam.class, CasesOfATeam.class)
        .run(
            "--server.port=0",
            "--spring.main.banner-mode=off",
            "--spring.profiles.active=local,basic-auth",
            "--workerId="
                + workerId,
            "--spring.mongodb.uri="
                + MONGODB.getReplicaSetUrl("business-cockpit"),
            "--dev-shell-simulator.users-uri=http://localhost:"
                + usersStub.getAddress().getPort()
                + "/dev-shell/user");

  }

  private static HttpServer startUsersStub() throws IOException {

    final var server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext("/dev-shell/user/all", exchange -> {
      final var users = """
          [
            { "id": "martin", "email": "martin@example.com", "firstName": "Martin",
              "lastName": "Meier", "groups": [ "accounting", "bc-users" ] },
            { "id": "petra", "email": "petra@example.com", "firstName": "Petra",
              "lastName": "Huber", "groups": [ "support", "bc-users" ] },
            { "id": "paul", "email": "paul@example.com", "firstName": "Paul",
              "lastName": "Moser", "groups": [ "canteen", "bc-users" ] }
          ]
          """.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
      exchange.sendResponseHeaders(HttpStatus.OK.value(), users.length);
      try (var out = exchange.getResponseBody()) {
        out.write(users);
      }
    });
    server.start();
    return server;

  }

}
