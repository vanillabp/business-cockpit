package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.Timestamp;

import io.vanillabp.cockpit.bpms.api.protobuf.v1.BcEvent;
import io.vanillabp.cockpit.bpms.api.protobuf.v1.HistoryEntryAddedEvent;
import io.vanillabp.cockpit.bpms.api.protobuf.v1.WorkflowSuspendedEvent;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A workflow module adds entries of its own to the history of a case and of a user task, over REST
 * and over Kafka. Whoever sees the case or the task reads them over the GUI API.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class AWorkflowModuleAddsToTheHistoryTest extends ItestBase {

  private static KafkaProducer<String, byte[]> producer;

  private String moduleId;

  private String token;

  private String caseId;

  private String martin;

  private String petra;

  @BeforeAll
  static void createProducer() {
    producer = new KafkaProducer<>(Map.of(
        "bootstrap.servers", kafkaBootstrapServers(),
        "key.serializer", StringSerializer.class.getName(),
        "value.serializer", ByteArraySerializer.class.getName()));
  }

  @AfterAll
  static void closeProducer() {
    producer.close();
  }

  @BeforeEach
  void aCaseBothSee() {
    moduleId = unique("history-module");
    token = unique("token");
    caseId = unique("workflow");
    registerWorkflowModule(moduleId, "http://localhost:65000");
    martin = loginToGui(USER_MARTIN);
    petra = loginToGui(USER_PETRA);
    reportWorkflow(moduleId, token, caseId, "created");
  }

  private int addOverRest(
      final String path,
      final String id,
      final String userTaskId,
      final String text) {

    return bpmsV1_1(path, """
        {
          "id": "%s", "workflowModuleId": "%s", "workflowId": "%s", %s
          "timestamp": "2026-12-01T08:00:00.000Z", "initiator": "anna",
          "texts": { "en": "%s", "de": "%s (de)" }
        }
        """.formatted(id, moduleId, caseId, userTaskId == null
        ? ""
        : "\"userTaskId\": \"%s\",".formatted(userTaskId), text, text)).statusCode();

  }

  private static final String ADDED = "$.entries[?(@.what=='ADDED_BY_THE_WORKFLOW_MODULE')]";

  private List<String> textsReadBy(
      final String cookie,
      final String path) {

    final var response = guiGet(cookie, path);
    assertThat(response.statusCode()).isEqualTo(200);
    return json(response).read(ADDED
        + ".texts.en");

  }

  private enum WayIn {
    REST_1,
    REST_1_1,
    KAFKA
  }

  /**
   * A report and two added entries within one millisecond, on every way a report comes in. The report
   * arrives last, so neither the order of the arrival nor the kind of the entry can help.
   */
  @ParameterizedTest
  @EnumSource(WayIn.class)
  void aReportKeepsItsMicrosecondsBetweenTwoAddedEntries(
      final WayIn wayIn) throws Exception {

    final var time = "2027-01-04T08:00:00.123%sZ";
    for (final var entry : List.of("457", "455")) {
      assertThat(bpmsV1_1("/workflow/"
          + caseId
          + "/history",
          """
              { "id": "%s", "workflowModuleId": "%s", "workflowId": "%s", "timestamp": "%s", "texts": { "en": "added" } }
              """
              .formatted(entry, moduleId, caseId, time.formatted(entry)))
          .statusCode()).isEqualTo(200);
    }

    final var reported = time.formatted("456");
    if (wayIn == WayIn.KAFKA) {
      final var instant = Instant.parse(reported);
      produce(KAFKA_WORKFLOW_TOPIC, caseId, BcEvent
          .newBuilder()
          .setWorkflowSuspended(WorkflowSuspendedEvent
              .newBuilder()
              .setId(unique("event"))
              .setWorkflowId(caseId)
              .setTimestamp(Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano())))
          .build()
          .toByteArray());
    } else {
      final var end = """
          { "id": "%s", "workflowId": "%s", "timestamp": "%s" }
          """.formatted(unique("event"), caseId, reported);
      final var answer = wayIn == WayIn.REST_1_1
          ? bpmsV1_1("/workflow/"
              + caseId
              + "/suspended", end)
          : send(HttpRequest
              .newBuilder(URI.create(url("/bpms/api/v1/workflow/"
                  + caseId
                  + "/completed")))
              .header("Authorization", basicAuth(BPMS_API_USER, BPMS_API_PASSWORD))
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(end))
              .build());
      assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
    }

    await().untilAsserted(() -> assertThat(
        json(guiGet(martin, "/workflow/"
            + caseId
            + "/history?pageSize=3")).<List<String>>read("$.entries[*].at"))
        .as("the GUI API answers the exact time")
        .containsExactly(time.formatted("457"), reported, time.formatted("455")));

  }

  @Test
  void twoEntriesOfOneMomentAreShownOnceEachAndInOrder() {

    assertThat(addOverRest("/workflow/"
        + caseId
        + "/history", "0002", null, "second")).isEqualTo(200);
    assertThat(addOverRest("/workflow/"
        + caseId
        + "/history", "0001", null, "first")).isEqualTo(200);
    assertThat(addOverRest("/workflow/"
        + caseId
        + "/history", "0001", null, "first")).as("sent again").isEqualTo(200);

    final var history = json(guiGet(martin, "/workflow/"
        + caseId
        + "/history"));

    assertThat(history.<List<String>>read(ADDED
        + ".texts.en")).containsExactly("second", "first");
    assertThat(history.<List<String>>read(ADDED
        + ".texts.de")).containsExactly("second (de)", "first (de)");
    assertThat(history.<List<String>>read(ADDED
        + ".by.id")).containsOnly(moduleId);
    assertThat(history.<List<String>>read(ADDED
        + ".by.kind")).containsOnly("WORKFLOW_MODULE");
    assertThat(history.<List<String>>read(ADDED
        + ".by.initiator")).containsOnly("anna");

  }

  @Test
  void anEntryOfATaskIsReadByWhoeverSeesTheTask() {

    final var ofMartin = reportUserTask(moduleId, token, caseId, """
        "assignee": "%s"
        """.formatted(USER_MARTIN));

    assertThat(addOverRest("/usertask/"
        + ofMartin
        + "/history", "0001", ofMartin, "papers complete"))
        .isEqualTo(200);

    assertThat(textsReadBy(martin, "/usertask/"
        + ofMartin
        + "/history")).containsExactly("papers complete");
    assertThat(textsReadBy(martin, "/workflow/"
        + caseId
        + "/history")).containsExactly("papers complete");
    assertThat(textsReadBy(petra, "/workflow/"
        + caseId
        + "/history")).isEmpty();

  }

  @Test
  void anEntryWhichIsNotCompleteIsRefused() {

    assertThat(addOverRest("/workflow/another-case/history", "0001", null, "text")).as("path and body differ")
        .isEqualTo(400);
    assertThat(addOverRest("/usertask/task-1/history", "0001", null, "text")).as("no user task").isEqualTo(400);
    assertThat(addOverRest("/workflow/"
        + caseId
        + "/history", "0001", "task-1", "text"))
        .as("an entry of a task on the path of the case")
        .isEqualTo(400);
    final var withoutTexts = bpmsV1_1("/workflow/"
        + caseId
        + "/history", """
            { "id": "1", "workflowModuleId": "m", "workflowId": "%s", "timestamp": "2026-12-01T08:00:00Z", "texts": {} }
            """.formatted(caseId));
    assertThat(withoutTexts.statusCode()).isEqualTo(400);
    assertThat(withoutTexts.body()).contains("'texts'");

  }

  private static Timestamp aMoment() {

    return Timestamp.newBuilder().setSeconds(1_796_000_000L).build();

  }

  private HistoryEntryAddedEvent.Builder entry(
      final String id,
      final String text) {

    return HistoryEntryAddedEvent
        .newBuilder()
        .setId(id)
        .setApiVersion("1.1")
        .setWorkflowModuleId(moduleId)
        .setWorkflowId(caseId)
        .setTimestamp(aMoment())
        .putTexts("en", text);

  }

  private static void produce(
      final String topic,
      final String key,
      final byte[] event) throws Exception {

    producer.send(new ProducerRecord<>(topic, key, event)).get();

  }

  @Test
  void entriesComeOverKafkaAsWell() throws Exception {

    final var taskId = reportUserTask(moduleId, token, caseId, """
        "assignee": "%s"
        """.formatted(USER_MARTIN));
    final var second = BcEvent.newBuilder().setHistoryEntryAdded(entry("0002", "second")).build().toByteArray();

    produce(KAFKA_WORKFLOW_TOPIC, caseId, second);
    produce(KAFKA_WORKFLOW_TOPIC, caseId, second);
    produce(KAFKA_WORKFLOW_TOPIC, caseId, BcEvent.newBuilder().setHistoryEntryAdded(entry("0001", "first")).build()
        .toByteArray());
    produce(KAFKA_USER_TASK_TOPIC, taskId, BcEvent
        .newBuilder()
        .setHistoryEntryAdded(entry("0003", "about the task").setUserTaskId(taskId).setInitiator("anna"))
        .build()
        .toByteArray());

    await().untilAsserted(() -> assertThat(textsReadBy(martin, "/workflow/"
        + caseId
        + "/history"))
        .containsExactly("about the task", "second", "first"));
    assertThat(textsReadBy(martin, "/usertask/"
        + taskId
        + "/history")).containsExactly("about the task");

  }

  /**
   * What a cockpit of version 1.0 does with a report it does not know. The code which answers it is
   * the same since then, so a report of a version still to come shows it.
   * <p>
   * Over REST the answer is one the extension takes for "does not know this report", see
   * {@code RestTransport}. Over Kafka the record is passed over, and the next one is read.
   */
  @Test
  void aReportTheCockpitDoesNotKnowStopsNothing() throws Exception {

    assertThat(bpmsV1_1("/workflow/"
        + caseId
        + "/a-report-of-a-later-version", "{}").statusCode())
        .isEqualTo(404);

    for (final var topic : List.of(KAFKA_WORKFLOW_TOPIC, KAFKA_USER_TASK_TOPIC)) {
      produce(topic, caseId, anEventOfALaterVersion());
      produce(topic, caseId, BcEvent
          .newBuilder()
          .setHistoryEntryAdded(entry("after-it-on-"
              + topic,
              "read after it on "
                  + topic))
          .build()
          .toByteArray());
    }

    await().untilAsserted(() -> assertThat(textsReadBy(martin, "/workflow/"
        + caseId
        + "/history"))
        .containsExactlyInAnyOrder(
            "read after it on "
                + KAFKA_WORKFLOW_TOPIC,
            "read after it on "
                + KAFKA_USER_TASK_TOPIC));

  }

  /** An event in a field of {@code BcEvent} this version does not have. */
  private static byte[] anEventOfALaterVersion() throws Exception {

    final var bytes = new java.io.ByteArrayOutputStream();
    final var protobuf = CodedOutputStream.newInstance(bytes);
    protobuf.writeByteArray(99, new byte[]{
        10, 1, 49
    });
    protobuf.flush();
    return bytes.toByteArray();

  }

}
