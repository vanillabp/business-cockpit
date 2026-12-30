package io.vanillabp.cockpit.extension.transport;

import org.slf4j.LoggerFactory;

import io.vanillabp.cockpit.extension.event.HistoryEntryEvent;
import io.vanillabp.cockpit.extension.event.RegisterWorkflowModuleEvent;
import io.vanillabp.cockpit.extension.event.UserTaskEvent;
import io.vanillabp.cockpit.extension.event.WorkflowEvent;
import io.vanillabp.cockpit.extension.spi.observability.CockpitStep;
import io.vanillabp.integration.spi.observability.DebugTrail;

/**
 * How the extension reaches the cockpit server. Two of them ship with the extension, one over
 * REST and one over Kafka, and an application chooses by configuring one of them.
 * <p>
 * An application may also bring its own. Both platform modules provide the shipped transport as a
 * bean it can replace, which is the seam version 1 of the Business Cockpit had on its three
 * publishing beans. So this interface is a published contract, and
 * {@link io.vanillabp.cockpit.extension.BusinessCockpitAssembly#transportOf} is how an application
 * builds the shipped transport it wants to wrap. See decision 22 in the repository's DECISIONS.md.
 * <p>
 * Every method is called while an outbox entry is dispatched, so a failure is reported by
 * throwing. The entry stays and is retried with a backoff, and no event is lost because a
 * cockpit server was restarting.
 * <p>
 * Two failures are worth telling apart from that. A server which says how long it will be
 * unavailable is answered with <code>io.vanillabp.integration.spi.PhaseTwoRetryLater</code>,
 * which gives the entry back instead of holding the dispatching thread. A server which refuses
 * the report itself, because of a payload it does not accept or a credential it does not know,
 * ends the entry with <code>io.vanillabp.integration.spi.PhaseTwoPermanentFailure</code>,
 * because sending the same bytes again would be refused again. Everything else is repeated,
 * which is the safe choice when in doubt.
 * <p>
 * The extension writes into the trail (the logger <code>io.vanillabp.trail</code>) that a report goes
 * to the transport, and what a failure means for its outbox entry. Only the transport knows what the
 * other side answered. So a transport of your own writes
 * {@link CockpitStep#ACCEPTED_BY_COCKPIT} or one of its neighbours with {@link DebugTrail#step}, as the
 * two shipped ones do. It names ids and status codes only, never a text of the report.
 */
public interface BusinessCockpitTransport {

  /**
   * A short name of this transport, for log and error messages.
   *
   * @return How this transport is called in a message about it
   */
  String describe();

  /**
   * Sends one user-task event.
   *
   * @param event The event
   */
  void publishUserTaskEvent(
      UserTaskEvent event);

  /**
   * Sends one workflow event.
   *
   * @param event The event
   */
  void publishWorkflowEvent(
      WorkflowEvent event);

  /**
   * Registers one workflow module.
   *
   * @param event The registration
   */
  void registerWorkflowModule(
      RegisterWorkflowModuleEvent event);

  /**
   * Adds one entry to the history of a workflow or of a user task.
   * <p>
   * A transport an application wrote for version 1.0 does not have this method. Then the entry is
   * dropped with a warning, because an entry which nobody can send must not hold up anything. A
   * transport which wraps the shipped one passes the call on to it.
   *
   * @param event The entry
   */
  default void addHistoryEntry(
      final HistoryEntryEvent event) {

    LoggerFactory
        .getLogger(BusinessCockpitTransport.class)
        .warn(
            """
                Dropping an entry a workflow module added to the history of {}: the transport of \
                this application, {}, does not send entries of the history. Implement \
                'addHistoryEntry' in it. Where it wraps the shipped transport, pass the call on.""",
            event.describedSubject(),
            getClass().getName());
    DebugTrail
        .step(CockpitStep.REPORT_DROPPED, "'{}' does not send entries of the history", getClass().getName());

  }

  /**
   * Releases whatever the transport holds - a connection pool, a Kafka producer. Called when
   * the application shuts down.
   */
  default void close() {
  }

}
