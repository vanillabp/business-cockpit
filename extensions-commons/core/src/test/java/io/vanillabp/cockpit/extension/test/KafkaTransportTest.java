package io.vanillabp.cockpit.extension.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.google.protobuf.InvalidProtocolBufferException;

import io.vanillabp.cockpit.bpms.api.protobuf.v1.BcEvent;
import io.vanillabp.cockpit.extension.BusinessCockpitAssembly;
import io.vanillabp.cockpit.extension.config.KafkaTransportConfiguration;
import io.vanillabp.cockpit.extension.spi.UserTaskEventKind;
import io.vanillabp.cockpit.extension.spi.WorkflowEventKind;
import io.vanillabp.cockpit.extension.transport.KafkaTransport;
import io.vanillabp.integration.spi.PhaseTwoPermanentFailure;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What lands on the Kafka topics: which topic, which key, and which slot of the envelope the
 * cockpit server reads the message from.
 * <p>
 * The producer is Kafka's own test double, not a broker in a container. What matters here is the
 * message. A broker would only carry the same bytes back, and it would cost a container per run.
 */
@ExtendWith(SuppressOutputExtension.class)
public class KafkaTransportTest {

  private static final KafkaTransportConfiguration CONFIGURATION = new KafkaTransportConfiguration(
      "broker:9092", "user-task", "workflow", "workflow-module", Map.of());

  private final MockProducer<String, byte[]> producer = new MockProducer<>(
      true, null, new StringSerializer(), new ByteArraySerializer());

  private final KafkaTransport transport = new KafkaTransport(
      CONFIGURATION, BusinessCockpitAssembly.objectMapper(), producer);

  private BcEvent theEnvelope(
      final String expectedTopic,
      final String expectedKey) throws InvalidProtocolBufferException {

    assertEquals(1, producer.history().size(), "expected exactly one record");
    final var record = producer.history().getFirst();
    assertEquals(expectedTopic, record.topic());
    assertEquals(expectedKey, record.key());
    return BcEvent.parseFrom(record.value());

  }

  @Test
  @DisplayName("A created user task lands on the user-task topic, keyed by the task")
  public void createdUserTaskIsSent() throws Exception {

    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CREATED));

    final var envelope = theEnvelope("user-task", "task-1");
    assertTrue(envelope.hasUserTaskCreatedV11());
    final var message = envelope.getUserTaskCreatedV11();
    assertEquals("event-1", message.getId());
    assertEquals("task-1", message.getUserTaskId());
    assertEquals("approve", message.getTaskDefinition());
    assertEquals("WEBPACK_MF_REACT", message.getUiUriType());
    assertEquals("anna", message.getAssignee());
    assertEquals(List.of("approvers"), message.getCandidateGroupsList());
    assertEquals(List.of("carl"), message.getExcludedCandidateUsersList());
    assertEquals(List.of("dora"), message.getAdmittedUsersList());
    assertEquals("Approve order 4711", message.getTitleMap().get("en"));
    assertFalse(message.getUpdated());
    assertEquals(
        EventFixture.TIMESTAMP.toEpochSecond(), message.getTimestamp().getSeconds());

  }

  @Test
  @DisplayName("The address of a task shown by another application travels as it was set")
  public void anExternalUserTaskCarriesItsOwnAddress() throws Exception {

    final var event = EventFixture.userTask(UserTaskEventKind.CREATED);
    event.setUiUriType("EXTERNAL");
    event.setUiUriPath("https://tickets.example.com/ticket/4711");

    transport.publishUserTaskEvent(event);

    final var message = theEnvelope("user-task", "task-1").getUserTaskCreatedV11();
    assertEquals("EXTERNAL", message.getUiUriType());
    assertEquals("https://tickets.example.com/ticket/4711", message.getUiUriPath());

  }

  @Test
  @DisplayName("The address of a case shown by another application travels as it was set")
  public void anExternalWorkflowCarriesItsOwnAddress() throws Exception {

    final var event = EventFixture.workflow(WorkflowEventKind.CREATED);
    event.setUiUriType("EXTERNAL");
    event.setUiUriPath("https://orders.example.com/order/4711");

    transport.publishWorkflowEvent(event);

    final var message = theEnvelope("workflow", "workflow-1").getWorkflowCreatedV11();
    assertEquals("EXTERNAL", message.getUiUriType());
    assertEquals("https://orders.example.com/order/4711", message.getUiUriPath());

  }

  @Test
  @DisplayName("An entry of the history lands beside the reports about its user task or its workflow")
  public void anEntryOfTheHistoryIsSent() throws Exception {

    transport.addHistoryEntry(EventFixture.historyEntry("task-1"));

    final var ofTheTask = theEnvelope("user-task", "task-1").getHistoryEntryAdded();
    assertEquals("entry-1", ofTheTask.getId());
    assertEquals("test-module", ofTheTask.getWorkflowModuleId());
    assertEquals("workflow-1", ofTheTask.getWorkflowId());
    assertEquals("task-1", ofTheTask.getUserTaskId());
    assertEquals("Credit check done", ofTheTask.getTextsMap().get("en"));
    assertEquals("anna", ofTheTask.getInitiator());
    assertEquals(123_456_000, ofTheTask.getTimestamp().getNanos());
    producer.clear();

    transport.addHistoryEntry(EventFixture.historyEntry(null));

    assertFalse(theEnvelope("workflow", "workflow-1").getHistoryEntryAdded().hasUserTaskId());

  }

  @Test
  @DisplayName("Each kind of user-task event uses its own slot of the envelope")
  public void everyKindHasItsSlot() throws Exception {

    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.UPDATED));
    assertTrue(BcEvent.parseFrom(producer.history().getFirst().value()).hasUserTaskUpdatedV11());
    producer.clear();

    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.COMPLETED));
    assertTrue(
        BcEvent.parseFrom(producer.history().getFirst().value()).hasUserTaskCompletedV11());
    producer.clear();

    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CANCELED));
    assertTrue(
        BcEvent.parseFrom(producer.history().getFirst().value()).hasUserTaskCancelledV11());

  }

  @Test
  @DisplayName("A suspension and an activation use slots of their own and carry the moment")
  public void aSuspensionAndAnActivationHaveTheirSlots() throws Exception {

    final var suspended = EventFixture.userTask(UserTaskEventKind.SUSPENDED);
    suspended.setInitiator("olivia");
    transport.publishUserTaskEvent(suspended);
    final var taskSuspended = BcEvent.parseFrom(producer.history().getFirst().value());
    assertTrue(taskSuspended.hasUserTaskSuspended());
    assertEquals("task-1", taskSuspended.getUserTaskSuspended().getUserTaskId());
    assertEquals(
        suspended.getTimestamp().toEpochSecond(),
        taskSuspended.getUserTaskSuspended().getTimestamp().getSeconds());
    assertEquals("olivia", taskSuspended.getUserTaskSuspended().getInitiator());
    producer.clear();

    // an activation which names nobody leaves the field out
    final var activated = EventFixture.userTask(UserTaskEventKind.ACTIVATED);
    activated.setInitiator(null);
    transport.publishUserTaskEvent(activated);
    final var taskActivated = BcEvent.parseFrom(producer.history().getFirst().value());
    assertTrue(taskActivated.hasUserTaskActivated());
    assertFalse(taskActivated.getUserTaskActivated().hasInitiator());
    producer.clear();

    final var caseSuspended = EventFixture.workflow(WorkflowEventKind.SUSPENDED);
    caseSuspended.setInitiator("olivia");
    transport.publishWorkflowEvent(caseSuspended);
    final var workflowSuspended = BcEvent.parseFrom(producer.history().getFirst().value());
    assertTrue(workflowSuspended.hasWorkflowSuspended());
    assertEquals("workflow-1", workflowSuspended.getWorkflowSuspended().getWorkflowId());
    assertEquals("olivia", workflowSuspended.getWorkflowSuspended().getInitiator());
    producer.clear();

    transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.ACTIVATED));
    assertTrue(BcEvent.parseFrom(producer.history().getFirst().value()).hasWorkflowActivated());

  }

  @Test
  @DisplayName("A completed task carries the business data it was completed with")
  public void aCompletionCarriesItsBusinessData() throws Exception {

    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.COMPLETED));

    final var details = theEnvelope("user-task", "task-1")
        .getUserTaskCompletedV11()
        .getDetails()
        .getDetailsMap();
    assertEquals("250", details.get("amount").getArrayValues(0).getNumericValue());
    assertEquals("EUR", details.get("currency").getArrayValues(0).getStringValue());

  }

  @Test
  @DisplayName("Only an end carries the time the task was created")
  public void onlyAnEndCarriesTheStart() throws Exception {

    final var createdAt = OffsetDateTime.parse("2026-10-01T08:00:00Z");
    final var completed = EventFixture.userTask(UserTaskEventKind.COMPLETED);
    completed.setCreatedAt(createdAt);
    transport.publishUserTaskEvent(completed);

    final var message = theEnvelope("user-task", "task-1").getUserTaskCompletedV11();
    assertTrue(message.hasCreatedAt());
    assertEquals(createdAt.toEpochSecond(), message.getCreatedAt().getSeconds());
    producer.clear();

    final var created = EventFixture.userTask(UserTaskEventKind.CREATED);
    created.setCreatedAt(createdAt);
    transport.publishUserTaskEvent(created);
    assertFalse(theEnvelope("user-task", "task-1").getUserTaskCreatedV11().hasCreatedAt());
    producer.clear();

    final var cancelled = EventFixture.workflow(WorkflowEventKind.CANCELLED);
    cancelled.setCreatedAt(createdAt);
    transport.publishWorkflowEvent(cancelled);
    assertEquals(
        createdAt.toEpochSecond(),
        theEnvelope("workflow", "workflow-1").getWorkflowCancelledV11().getCreatedAt().getSeconds());

  }

  @Test
  @DisplayName("Business data becomes the nested shape the cockpit reads")
  public void detailsBecomeTheNestedShape() throws Exception {

    transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CREATED));

    final var details = theEnvelope("user-task", "task-1")
        .getUserTaskCreatedV11()
        .getDetails()
        .getDetailsMap();
    assertFalse(details.get("amount").getIsArray());
    assertEquals("250", details.get("amount").getArrayValues(0).getNumericValue());
    assertEquals("EUR", details.get("currency").getArrayValues(0).getStringValue());
    assertTrue(details.get("urgent").getArrayValues(0).getBoolValue());
    assertTrue(details.get("tags").getIsArray());
    assertEquals(2, details.get("tags").getArrayValuesCount());
    assertEquals(
        "Anna",
        details
            .get("customer")
            .getArrayValues(0)
            .getMapValue()
            .getDetailsMap()
            .get("name")
            .getArrayValues(0)
            .getStringValue());
    // a detail whose value is null is not transported at all. The cockpit reads an absent
    // value and a null value the same way, and leaving it out keeps the message smaller
    assertFalse(details.containsKey("cancelledAt"));

  }

  @Test
  @DisplayName("A workflow event lands on the workflow topic, keyed by the workflow")
  public void workflowEventIsSent() throws Exception {

    transport.publishWorkflowEvent(EventFixture.workflow(WorkflowEventKind.COMPLETED));

    final var envelope = theEnvelope("workflow", "workflow-1");
    assertTrue(envelope.hasWorkflowCompletedV11());
    assertEquals("4711", envelope.getWorkflowCompletedV11().getBusinessId());
    assertEquals(
        List.of("approvers"), envelope.getWorkflowCompletedV11().getAccessibleToGroupsList());

  }

  @Test
  @DisplayName("A workflow module is registered on its topic, keyed by the module")
  public void workflowModuleIsRegistered() throws Exception {

    transport.registerWorkflowModule(EventFixture.workflowModule());

    final var envelope = theEnvelope("workflow-module", "test-module");
    assertTrue(envelope.hasRegisterWorkflowModule());
    final var message = envelope.getRegisterWorkflowModule();
    assertEquals("http://localhost:8081", message.getUri());
    assertEquals("TEAM_LEAD", message.getGroupHierarchy(0).getGroup());
    assertEquals(List.of("TEAM_MEMBER"), message.getGroupHierarchy(0).getTargetList());

  }

  @Test
  @DisplayName("A broker which is busy makes the transport throw, so the entry is retried")
  public void aRefusedRecordIsRetried() {

    producer.sendException = new TimeoutException("the broker did not answer in time");

    final var failure = assertThrows(
        RuntimeException.class,
        () -> transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CREATED)));

    assertFalse(
        PhaseTwoPermanentFailure.isPermanent(failure),
        "a busy broker ended the report instead of having it repeated");
    assertTrue(failure.getMessage().contains("broker:9092"), failure.getMessage());

  }

  @Test
  @DisplayName("A record the broker will never accept ends the report instead of being repeated")
  public void aRecordNobodyWillAcceptIsGivenUp() {

    producer.sendException = new RecordTooLargeException("the record is larger than allowed");

    final var failure = assertThrows(
        RuntimeException.class,
        () -> transport.publishUserTaskEvent(EventFixture.userTask(UserTaskEventKind.CREATED)));

    assertTrue(
        PhaseTwoPermanentFailure.isPermanent(failure),
        "a record which cannot be accepted would have been repeated forever");

  }

  @Test
  @DisplayName("The transport says where it sends, for a message about a failure")
  public void theTransportSaysWhereItSends() {

    assertTrue(transport.describe().contains("broker:9092"), transport.describe());

  }

}
