package io.vanillabp.cockpit.extension.spi.observability;

import io.vanillabp.integration.spi.observability.TrailStep;

/**
 * The steps a report takes on its way to the Business Cockpit, as
 * {@link io.vanillabp.integration.spi.observability.DebugTrail} writes them. They are listed in the
 * order a report takes them. The neutral half of the extension writes them. A BPMS half adds the
 * steps between itself and its BPMS, see
 * {@link io.vanillabp.integration.spi.observability.BpmsStep}.
 * <p>
 * VanillaBP's core writes into the same trail. Where a step here means the same as one of the core,
 * it has the same name. What becomes of an outbox entry is not here. The store of the outbox says it,
 * see {@link io.vanillabp.integration.spi.observability.OutboxStep}: that the entry was planned, that it
 * comes again and when, and that it is blocked.
 * <p>
 * A line names ids, names, kinds and status codes. The texts of a report are personal data: titles,
 * notes, entries of the history and details. No line holds one of them, and no line holds the
 * message of an exception.
 */
public enum CockpitStep implements TrailStep {

  // from the event or the call to the outbox

  /**
   * The application called the <code>BusinessCockpitService</code>, or said that a group hierarchy
   * changed.
   */
  CALLED_BY_APPLICATION,

  /**
   * That call ends with an exception. Its transaction decides what remains of it.
   */
  CALL_FAILED,

  /**
   * Nothing is reported, and nothing was meant to be. The line says why.
   */
  REPORT_SKIPPED,

  /**
   * VanillaBP looks for the details provider of the application and calls it, if there is one.
   */
  ASKING_DETAILS_PROVIDER,

  /**
   * The details provider returned, or the application has none for this task or workflow.
   */
  DETAILS_PROVIDER_ANSWERED,

  /**
   * The details provider threw an exception.
   */
  DETAILS_PROVIDER_THREW,

  /**
   * The report is complete: what the BPMS says, what the details provider added, and the titles.
   */
  REPORT_BUILT,

  /**
   * The report could not be built or written. The exception goes back to whoever asked for the
   * report, so the BPMS or the application hears of it.
   */
  REPORT_FAILED,

  /**
   * The BPMS cannot say enough at this moment, so the entry carries no report. The report is built
   * when the entry is dispatched.
   */
  REPORT_LEFT_TO_THE_DISPATCH,

  /**
   * VanillaBP was told that the workflow ended, so it does not have to ask the BPMS.
   */
  WORKFLOW_END_TOLD,

  /**
   * VanillaBP was not told that the workflow ended, because the engine may still roll that end back.
   * It asks the BPMS once the row about the start of the workflow gets old.
   */
  WORKFLOW_END_NOT_TOLD,

  // while the outbox dispatches the entry

  /**
   * The election is asked which adapter holds the workflow, on a thread of its own.
   */
  ASKING_ELECTION,

  /**
   * The election answered. The next dispatch of the entry reads the answer.
   */
  ELECTION_ANSWERED,

  /**
   * It is known which adapter holds the workflow of an entry which named none.
   */
  BPMS_ELECTED,

  /**
   * The BPMS half named the workflows or the user tasks an entry without a report is about.
   */
  CHANGE_RESOLVED,

  /**
   * The BPMS half or the election named nothing yet. The entry waits.
   */
  CHANGE_NOT_RESOLVED_YET,

  /**
   * The report goes to the transport now.
   */
  SENDING_TO_COCKPIT,

  /**
   * The authorization server is asked for a token. A token is kept, so most reports need none.
   */
  ASKING_FOR_TOKEN,

  /**
   * The authorization server gave a token.
   */
  TOKEN_RECEIVED,

  /**
   * The authorization server gave no token, or did not answer.
   */
  TOKEN_NOT_RECEIVED,

  /**
   * The cockpit took the report. Only the REST transport knows this.
   */
  ACCEPTED_BY_COCKPIT,

  /**
   * The Kafka broker took the report. The cockpit reads it from there and answers nothing, so the
   * trail of the workflow module ends here.
   */
  ACCEPTED_BY_BROKER,

  /**
   * The cockpit refused the report and would refuse it again.
   */
  REFUSED_BY_COCKPIT,

  /**
   * The Kafka broker refused the report and would refuse it again.
   */
  REFUSED_BY_BROKER,

  /**
   * The cockpit answered that it cannot take the report now.
   */
  COCKPIT_NOT_READY,

  /**
   * Nobody answered: not the cockpit, and with Kafka not the broker.
   */
  COCKPIT_NOT_REACHED,

  /**
   * The report is given up, and its outbox entry is done. A warning says why.
   */
  REPORT_DROPPED

}
