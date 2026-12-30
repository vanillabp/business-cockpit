package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import com.google.protobuf.Timestamp;

import io.vanillabp.cockpit.bpms.api.protobuf.v1.BcEvent;
import io.vanillabp.cockpit.bpms.api.protobuf.v1.DetailsArrayValue;
import io.vanillabp.cockpit.bpms.api.protobuf.v1.DetailsMap;
import io.vanillabp.cockpit.bpms.api.protobuf.v1.DetailsValue;
import io.vanillabp.cockpit.bpms.api.protobuf.v1.UserTaskActivatedEvent;
import io.vanillabp.cockpit.bpms.api.protobuf.v1.UserTaskCreatedOrUpdatedEvent;
import io.vanillabp.cockpit.bpms.api.protobuf.v1.UserTaskSuspendedEvent;
import io.vanillabp.cockpit.history.model.HistoryChange;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.history.model.WhatHappened;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The same life of a user task, reported once over REST and once over Kafka, leaves the same
 * history. The task is created, changed, changed again without anything the history records,
 * suspended, activated and completed, and one old report is dropped in between.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheHistoryOfReportsTest extends ItestBase {

  private static final OffsetDateTime STARTED_AT = OffsetDateTime.parse("2026-12-01T08:00:00Z");

  private static KafkaProducer<String, byte[]> producer;

  @Autowired
  private MongoTemplate mongoTemplate;

  private String moduleId;

  private String taskId;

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
  void aModuleAndATask() {
    moduleId = unique("history-module");
    taskId = unique("task");
    registerWorkflowModule(moduleId, "http://localhost:65000");
  }

  /** What a report says besides the ids. */
  private record Report(int minute, String title, String customer) {
  }

  private static final Report CREATED = new Report(0, "Assign a driver", "Anna");

  private static final Report CHANGED = new Report(10, "Find a driver", "Bert");

  private static final Report DROPPED = new Report(5, "Too late", "Anna");

  private static final Report THE_SAME_AGAIN = new Report(15, "Find a driver", "Bert");

  private static final Report ENDED = new Report(60, "Find a driver", "Bert");

  @Test
  void theHistoryOfATaskReportedOverRest() {

    rest("/usertask/created", CREATED);
    rest("/usertask/%s/updated".formatted(taskId), CHANGED);
    rest("/usertask/%s/updated".formatted(taskId), DROPPED);
    rest("/usertask/%s/updated".formatted(taskId), THE_SAME_AGAIN);
    restSuspension("suspended", 20);
    restSuspension("activated", 30);
    rest("/usertask/%s/completed".formatted(taskId), ENDED);

    assertThatTheHistoryIsComplete();

  }

  @Test
  void theHistoryOfATaskReportedOverKafka() {

    kafka(event -> event.setUserTaskCreatedV11(message(CREATED)));
    kafka(event -> event.setUserTaskUpdatedV11(message(CHANGED)));
    kafka(event -> event.setUserTaskUpdatedV11(message(DROPPED)));
    kafka(event -> event.setUserTaskUpdatedV11(message(THE_SAME_AGAIN)));
    kafka(event -> event.setUserTaskSuspended(UserTaskSuspendedEvent
        .newBuilder()
        .setId(unique("event"))
        .setUserTaskId(taskId)
        .setInitiator("olivia")
        .setTimestamp(at(20))));
    kafka(event -> event.setUserTaskActivated(UserTaskActivatedEvent
        .newBuilder()
        .setId(unique("event"))
        .setUserTaskId(taskId)
        .setInitiator("olivia")
        .setTimestamp(at(30))));
    kafka(event -> event.setUserTaskCompletedV11(message(ENDED)));
    await().until(() -> history().stream().anyMatch(entry -> entry.getWhat() == WhatHappened.ENDED));

    assertThatTheHistoryIsComplete();

  }

  private void assertThatTheHistoryIsComplete() {

    final var history = history();
    assertThat(history)
        .extracting(HistoryEntry::getWhat)
        .as("neither the dropped report nor the one which changed nothing is there")
        .containsExactly(
            WhatHappened.CREATED, WhatHappened.CHANGED, WhatHappened.SUSPENDED, WhatHappened.ACTIVATED,
            WhatHappened.ENDED);
    assertThat(history)
        .extracting(entry -> entry.getAt().withOffsetSameInstant(ZoneOffset.UTC).toLocalTime().toString())
        .containsExactly("08:00", "08:10", "08:20", "08:30", "09:00");
    assertThat(history).allSatisfy(entry -> {
      assertThat(entry.getBy().id()).isEqualTo(moduleId);
      assertThat(entry.getBy().initiator()).isEqualTo("olivia");
      assertThat(entry.getWorkflowId()).isEqualTo("case-of-"
          + taskId);
    });
    assertThat(history.getFirst().getChanges())
        .contains(
            HistoryChange.ofValue("title.en", null, "Assign a driver"),
            HistoryChange.ofList("candidateGroups", List.of(GROUP_OF_MARTIN), List.of()));
    assertThat(history.get(1).getChanges())
        .containsExactlyInAnyOrder(
            HistoryChange.ofValue("title.en", "Assign a driver", "Find a driver"),
            HistoryChange.withoutContent("details"));
    assertThat(history.getLast().getChanges())
        .containsExactly(HistoryChange.ofValue("endReason", null, "COMPLETED"));

  }

  private List<HistoryEntry> history() {

    return mongoTemplate.find(
        new Query(Criteria.where("entity").is(HistoryEntry.USER_TASK).and("entityId").is(taskId))
            .with(Sort.by("atMicros", "_id")),
        HistoryEntry.class);

  }

  private void rest(
      final String path,
      final Report report) {

    assertThat(bpmsV1_1(path, """
        {
          "id": "%s",
          "userTaskId": "%s",
          "timestamp": "%s",
          "initiator": "olivia",
          "workflowModuleId": "%s",
          "workflowId": "case-of-%s",
          "bpmnProcessId": "taxi-ride",
          "title": { "en": "%s" },
          "taskDefinition": "do-ride",
          "uiUriPath": "/remoteEntry.js",
          "uiUriType": "WEBPACK_MF_REACT",
          "candidateGroups": [ "%s" ],
          "details": { "customer": "%s", "amount": 120.50 },
          "detailsFulltextSearch": "%s"
        }
        """.formatted(
        unique("event"), taskId, STARTED_AT.plusMinutes(report.minute()), moduleId, taskId, report.title(),
        GROUP_OF_MARTIN, report.customer(), report.customer())).statusCode()).isEqualTo(200);

  }

  private void restSuspension(
      final String what,
      final int minute) {

    assertThat(bpmsV1_1("/usertask/%s/%s".formatted(taskId, what), """
        { "id": "%s", "userTaskId": "%s", "timestamp": "%s", "initiator": "olivia" }
        """.formatted(unique("event"), taskId, STARTED_AT.plusMinutes(minute))).statusCode()).isEqualTo(200);

  }

  private void kafka(
      final Consumer<BcEvent.Builder> report) {

    final var event = BcEvent.newBuilder();
    report.accept(event);
    try {
      producer.send(new ProducerRecord<>(KAFKA_USER_TASK_TOPIC, taskId, event.build().toByteArray())).get();
    } catch (Exception e) {
      throw new IllegalStateException("Could not produce Kafka event", e);
    }

  }

  private UserTaskCreatedOrUpdatedEvent message(
      final Report report) {

    return UserTaskCreatedOrUpdatedEvent
        .newBuilder()
        .setId(unique("event"))
        .setApiVersion("1.1")
        .setUserTaskId(taskId)
        .setTimestamp(at(report.minute()))
        .setInitiator("olivia")
        .setWorkflowModuleId(moduleId)
        .setWorkflowId("case-of-"
            + taskId)
        .setBpmnProcessId("taxi-ride")
        .putTitle("en", report.title())
        .setTaskDefinition("do-ride")
        .setUiUriPath("/remoteEntry.js")
        .setUiUriType("WEBPACK_MF_REACT")
        .addCandidateGroups(GROUP_OF_MARTIN)
        .setDetails(DetailsMap
            .newBuilder()
            .putDetails("customer", value(DetailsValue.newBuilder().setStringValue(report.customer())))
            .putDetails("amount", value(DetailsValue.newBuilder().setNumericValue("120.50"))))
        .setDetailsFulltextSearch(report.customer())
        .build();

  }

  private static DetailsArrayValue value(
      final DetailsValue.Builder value) {

    return DetailsArrayValue.newBuilder().addArrayValues(value).build();

  }

  private static Timestamp at(
      final int minute) {

    final Instant instant = STARTED_AT.plusMinutes(minute).toInstant();
    return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).build();

  }

}
