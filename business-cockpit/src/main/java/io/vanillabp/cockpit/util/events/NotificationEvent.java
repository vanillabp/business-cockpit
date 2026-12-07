package io.vanillabp.cockpit.util.events;

import java.time.Clock;
import java.util.Collection;

import org.springframework.context.ApplicationEvent;

/**
 * An event which tells the open browsers about a change. It is only a wake-up call. Each update
 * stream decides with the visibility rules of the lists whether the change concerns its user, see
 * decision 48 in the repository's DECISIONS.md.
 */
public abstract class NotificationEvent extends ApplicationEvent {

  private static final long serialVersionUID = 1L;

  /** The kind of change. */
  public enum Type {
    /** Something new was stored. */
    INSERT,
    /** Something stored was changed. */
    UPDATE,
    /** Something stored was removed. */
    DELETE,
    /** The follow-up date of a user task was reached. */
    FOLLOWUP
  };

  /** The kind of change. */
  private final Type type;

  /**
   * The target groups of the changed entry, or {@code null} if it has none. They are not enough to
   * decide who may be told, because they do not know the users admitted by name.
   */
  private Collection<String> targetGroups;

  /**
   * Creates the event with a timestamp taken from the given clock.
   *
   * @param source What the event is about
   * @param clock The clock which gives the timestamp of the event
   * @param type The kind of change
   * @param targetGroups The target groups of the changed entry, or {@code null} if it has none
   */
  public NotificationEvent(
      final Object source,
      final Clock clock,
      final Type type,
      final Collection<String> targetGroups) {

    super(source, clock);
    this.type = type;
    this.targetGroups = targetGroups;

  }

  /**
   * Creates the event with the current time as its timestamp.
   *
   * @param source What the event is about
   * @param type The kind of change
   * @param targetGroups The target groups of the changed entry, or {@code null} if it has none
   */
  public NotificationEvent(
      final Object source,
      final Type type,
      Collection<String> targetGroups) {

    super(source);
    this.type = type;
    this.targetGroups = targetGroups;

  }

  /**
   * The kind of change.
   *
   * @return The kind of change
   */
  public Type getType() {
    return type;
  }

  /**
   * The target groups of the changed entry. Do not use them to decide who may be told: they do not
   * know the users admitted by name, and the visibility rules of the lists do.
   *
   * @return The target groups, or {@code null} if the entry has none
   */
  public Collection<String> getTargetGroups() {
    return targetGroups;
  }

}
