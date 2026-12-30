package io.vanillabp.cockpit.util;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;

import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.CriteriaDefinition;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.util.StringUtils;

import io.vanillabp.cockpit.history.model.HistoryChange;

/**
 * How the cockpit writes the note of a user task or a case. The note belongs to the cockpit, and
 * a report of a workflow module never carries it.
 * <p>
 * A report is stored by reading the document, laying the report onto it and saving it whole.
 * Writing the note the same way would lose it whenever a report arrives in between. So the note
 * is written by an update of its own, and the update raises {@code version}. A report which read
 * the document before is then refused by the version check and goes through again later, with
 * the note in it.
 */
public final class NotesOfTheCockpit {

  /** The field which holds the note, in a user task and in a case. */
  public static final String FIELD = "note";

  /** Only static methods, so nobody needs an instance. */
  private NotesOfTheCockpit() {
  }

  /**
   * The update which sets a note, or removes it where the text is empty.
   *
   * @param text The text of the note, or {@code null}
   * @param userId The user who writes it
   * @return The update
   */
  public static Update setTo(
      final String text,
      final String userId) {

    final var update = new Update();
    if (StringUtils.hasText(text)) {
      update.set(FIELD, text);
    } else {
      update.unset(FIELD);
    }
    update.inc("version", 1);
    update.set("updatedAt", OffsetDateTime.now());
    update.set("updatedBy", userId);
    return update;

  }

  /**
   * Whether a text changes the note. An empty text and no note are the same.
   *
   * @param before The note as it is stored, or {@code null}
   * @param text The new text, or {@code null}
   * @return Whether the note differs afterwards
   */
  public static boolean changes(
      final String before,
      final String text) {

    return !Objects.equals(before, noteOf(text));

  }

  /**
   * What the history records about a note.
   *
   * @param before The note as it was stored, or {@code null}
   * @param text The new text, or {@code null}
   * @return The change with the old and the new text
   */
  public static List<HistoryChange> change(
      final String before,
      final String text) {

    return List.of(HistoryChange.ofValue(FIELD, before, noteOf(text)));

  }

  private static String noteOf(
      final String text) {

    return StringUtils.hasText(text) ? text : null;

  }

  /**
   * The condition which keeps an entry out of the update once it has ended. It closes the gap
   * between the check for the end and the write.
   *
   * @return The condition
   */
  public static CriteriaDefinition notEnded() {
    return Criteria.where("endedAt").exists(false);
  }

}
