package io.vanillabp.cockpit.extension.transport;

import java.util.Properties;
import java.util.concurrent.ExecutionException;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.RetriableException;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.vanillabp.cockpit.extension.config.KafkaTransportConfiguration;
import io.vanillabp.cockpit.extension.event.HistoryEntryEvent;
import io.vanillabp.cockpit.extension.event.RegisterWorkflowModuleEvent;
import io.vanillabp.cockpit.extension.event.UserTaskEvent;
import io.vanillabp.cockpit.extension.event.WorkflowEvent;
import io.vanillabp.cockpit.extension.spi.observability.CockpitStep;
import io.vanillabp.integration.spi.PhaseTwoPermanentFailure;
import io.vanillabp.integration.spi.observability.DebugTrail;

/**
 * Reports events to the cockpit server over Kafka, as protobuf.
 * <p>
 * The key of every record is the entity the event is about: the user task, the workflow, or the
 * workflow module. So everything about one entity lands in one partition, and the cockpit sees
 * it in the order it happened.
 * <p>
 * A send is awaited rather than fired and forgotten. What the outbox guarantees is that an
 * event reaches the cockpit or is retried, and a producer whose queue swallowed the record
 * without the broker acknowledging it would break that promise while looking green.
 */
public class KafkaTransport implements BusinessCockpitTransport {

  private final KafkaTransportConfiguration configuration;

  private final ProtobufMapper mapper;

  private final Producer<String, byte[]> producer;

  /**
   * Creates the transport and its own Kafka producer.
   *
   * @param configuration The brokers and topics
   * @param objectMapper The mapper turning business data into a tree
   */
  public KafkaTransport(
      final KafkaTransportConfiguration configuration,
      final ObjectMapper objectMapper) {

    this(configuration, objectMapper, new KafkaProducer<>(producerProperties(configuration)));

  }

  /**
   * Creates the transport on a producer which already exists.
   *
   * @param configuration The brokers and topics
   * @param objectMapper The mapper turning business data into a tree
   * @param producer A producer built elsewhere, which is what a test hands in
   */
  public KafkaTransport(
      final KafkaTransportConfiguration configuration,
      final ObjectMapper objectMapper,
      final Producer<String, byte[]> producer) {

    this.configuration = configuration;
    this.mapper = new ProtobufMapper(objectMapper);
    this.producer = producer;

  }

  private static Properties producerProperties(
      final KafkaTransportConfiguration configuration) {

    final var properties = new Properties();
    properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, configuration.bootstrapServers());
    properties
        .put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
    properties
        .put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
    configuration.producerProperties().forEach(properties::put);
    return properties;

  }

  @Override
  public String describe() {

    return "the cockpit server's Kafka topics at %s".formatted(configuration.bootstrapServers());

  }

  @Override
  public void publishUserTaskEvent(
      final UserTaskEvent event) {

    send(configuration.userTaskTopic(), event.getUserTaskId(), mapper.map(event).toByteArray());

  }

  @Override
  public void publishWorkflowEvent(
      final WorkflowEvent event) {

    send(configuration.workflowTopic(), event.getWorkflowId(), mapper.map(event).toByteArray());

  }

  @Override
  public void registerWorkflowModule(
      final RegisterWorkflowModuleEvent event) {

    send(
        configuration.workflowModuleTopic(), event.workflowModuleId(),
        mapper.map(event).toByteArray());

  }

  /**
   * Sent to the topic of what the entry is about, with its id as the key. So the entry stays in one
   * partition with the reports about the same user task or workflow.
   * <p>
   * A cockpit of version 1.0 does not know the message. It logs an error and goes on with the next
   * record. Nothing comes back over Kafka, so this side cannot tell.
   */
  @Override
  public void addHistoryEntry(
      final HistoryEntryEvent event) {

    final var ofAUserTask = event.userTaskId() != null;
    send(
        ofAUserTask ? configuration.userTaskTopic() : configuration.workflowTopic(), ofAUserTask
            ? event.userTaskId()
            : event.workflowId(),
        mapper.map(event).toByteArray());

  }

  @Override
  public void close() {

    producer.close();

  }

  private void send(
      final String topic,
      final String key,
      final byte[] value) {

    try {
      producer.send(new ProducerRecord<>(topic, key, value)).get();
      DebugTrail.step(CockpitStep.ACCEPTED_BY_BROKER, "over Kafka in topic '{}'", topic);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      DebugTrail
          .step(
              CockpitStep.COCKPIT_NOT_REACHED, "over Kafka with topic '{}': {}", topic, e.getClass().getName());
      throw new IllegalStateException(
          "Interrupted while sending a Business Cockpit event to the topic '%s' of %s"
              .formatted(topic, describe()), e);
    } catch (final ExecutionException e) {
      throw failureOf(topic, e.getCause());
    } catch (final RuntimeException e) {
      // what the client refuses before it ever reaches a broker arrives here instead of in the
      // future: a record it cannot serialize, or one larger than the configured maximum
      throw failureOf(topic, e);
    }

  }

  /**
   * What a failed send means for the outbox entry. See decision 11 in the repository's
   * DECISIONS.md.
   * <p>
   * The client's own verdict is taken. It knows which of its failures are temporary, and
   * repeating a send it marks as retriable is the whole point of the outbox. Anything else is about
   * the record and not about the moment, so the same bytes would be refused again.
   *
   * @param topic Where the record was to go
   * @param cause What the send failed with
   * @return The exception ending this dispatch
   */
  private RuntimeException failureOf(
      final String topic,
      final Throwable cause) {

    final var message = "Could not send a Business Cockpit event to the topic '%s' of %s"
        .formatted(topic, describe());
    final var repeatingHelps = cause instanceof RetriableException;
    DebugTrail
        .step(
            repeatingHelps ? CockpitStep.COCKPIT_NOT_REACHED : CockpitStep.REFUSED_BY_BROKER,
            "over Kafka with topic '{}': {}", topic, cause.getClass().getName());
    return repeatingHelps
        ? new IllegalStateException(message, cause)
        : new PhaseTwoPermanentFailure(
            """
                %s. The broker will refuse the same record again, so the report is given up. \
                Check that the topic exists and that this application may write to it."""
                .formatted(message), cause);

  }

}
