package io.vanillabp.cockpit.history.model;

import java.util.List;

/**
 * What an entry of the history says about one field.
 * <p>
 * Every value is a text, so a user interface shows it without knowing the field. A person or a
 * group is its id, and a date is an ISO-8601 moment in UTC. A text per language has one change for
 * each language, and its field ends with the language, like {@code title.en}.
 *
 * @param field The name of the field, as the GUI API names it
 * @param before The value before the change, or {@code null} if there was none
 * @param after The value after the change, or {@code null} if there is none
 * @param added What was added to a field which holds a list, or {@code null}
 * @param removed What was taken off a field which holds a list, or {@code null}
 * @param changed {@code true} for a field whose content is not recorded, only that it changed.
 *        {@code null} for every other field
 */
public record HistoryChange(
                            String field,
                            String before,
                            String after,
                            List<String> added,
                            List<String> removed,
                            Boolean changed) {

  /**
   * The change of a field which holds one value.
   *
   * @param field The name of the field
   * @param before The value before, or {@code null}
   * @param after The value after, or {@code null}
   * @return The change
   */
  public static HistoryChange ofValue(
      final String field,
      final String before,
      final String after) {

    return new HistoryChange(field, before, after, null, null, null);

  }

  /**
   * The change of a field which holds a list. Only the difference is recorded.
   *
   * @param field The name of the field
   * @param added What is new in the list
   * @param removed What is gone from the list
   * @return The change
   */
  public static HistoryChange ofList(
      final String field,
      final List<String> added,
      final List<String> removed) {

    return new HistoryChange(
        field, null, null, added.isEmpty() ? null : added, removed.isEmpty() ? null : removed, null);

  }

  /**
   * The change of a field whose content stays out of the history.
   *
   * @param field The name of the field
   * @return The change
   */
  public static HistoryChange withoutContent(
      final String field) {

    return new HistoryChange(field, null, null, null, null, Boolean.TRUE);

  }

  /** The field alone. The values are personal data, so they must not reach a log. */
  @Override
  public String toString() {

    return "HistoryChange["
        + field
        + "]";

  }

}
