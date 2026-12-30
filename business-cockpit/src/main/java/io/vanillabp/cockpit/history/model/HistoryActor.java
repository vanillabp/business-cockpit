package io.vanillabp.cockpit.history.model;

import org.springframework.data.mongodb.core.mapping.Field;

import io.vanillabp.cockpit.mongo.updateinfo.UpdateInformationAware;

/**
 * Who an entry of the history is by.
 *
 * @param kind Whether a user, a workflow module or the cockpit itself did it
 * @param id The id of the user or of the workflow module, or {@code null} for the cockpit. The
 *        field is named, because Spring Data would store it as {@code _id} otherwise.
 * @param initiator The user who caused what a workflow module reports, as the module named them,
 *        or {@code null}
 */
public record HistoryActor(
                           Kind kind,
                           @Field("id") String id,
                           String initiator) {

  /** Who can write an entry. The names are stored, so none of them is renamed. */
  public enum Kind {
    /** A user of the cockpit. */
    USER,
    /** A workflow module, by a report. */
    WORKFLOW_MODULE,
    /** The cockpit itself, where no user is signed in. */
    SYSTEM
  }

  /**
   * Who made a change in the cockpit.
   *
   * @param initiator The id of the user, or {@code UpdateInformationAware.COCKPIT_USER} where no
   *        user made the change
   * @return The user, or the cockpit itself
   */
  public static HistoryActor inTheCockpit(
      final String initiator) {

    return UpdateInformationAware.COCKPIT_USER.equals(initiator)
        ? new HistoryActor(Kind.SYSTEM, null, null)
        : new HistoryActor(Kind.USER, initiator, null);

  }

  /**
   * A workflow module which sent a report.
   *
   * @param workflowModuleId The id of the workflow module
   * @param initiator The user who caused it. {@code null} or
   *        {@code UpdateInformationAware.SYSTEM_USER} where no user did
   * @return The workflow module
   */
  public static HistoryActor workflowModule(
      final String workflowModuleId,
      final String initiator) {

    // a workflow module names 'system' where no user caused something. That is no id of a user
    return new HistoryActor(
        Kind.WORKFLOW_MODULE, workflowModuleId, UpdateInformationAware.SYSTEM_USER.equals(initiator)
            ? null
            : initiator);

  }

}
