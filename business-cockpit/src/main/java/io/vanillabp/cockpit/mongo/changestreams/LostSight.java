package io.vanillabp.cockpit.mongo.changestreams;

import java.util.UUID;

import org.bson.Document;
import org.springframework.data.mongodb.core.query.Update;

import com.mongodb.client.model.changestream.ChangeStreamDocument;

/**
 * The mark of a write by which somebody lost the sight of a user task or a case. The change event
 * of MongoDB carries it, so every instance of the cockpit can tell the browsers which may still
 * show the entity. The event does not carry the state before the change, and nobody can tell from
 * the state after it that somebody was taken off.
 *
 * <p>The mark belongs to one write. A save of the whole entity drops the mark of an earlier write,
 * because the entities do not map the field. An update clears it, see
 * {@link LatestChange#recordIn(Update, String)}. MongoDB would not need that, because an update
 * only reports the fields it changed. Azure Cosmos DB reports the whole document after every
 * update, and without the clearing a later note would look like another loss.
 */
public final class LostSight {

  /** The field of a user task or a case which holds the mark. It is missing or null without one. */
  public static final String FIELD = "lostSight";

  /** Only static methods, so nobody needs an instance. */
  private LostSight() {
  }

  /**
   * Marks a save of the whole entity.
   *
   * @param document The document about to be written
   */
  public static void markIn(
      final Document document) {

    document.put(FIELD, newMark());

  }

  /**
   * Marks an update.
   *
   * @param update The update about to be sent
   * @return The same update, for chaining
   */
  public static Update markIn(
      final Update update) {

    return update.set(FIELD, newMark());

  }

  /** New for every write. MongoDB leaves a field which keeps its value out of the change event. */
  private static String newMark() {

    return UUID.randomUUID().toString();

  }

  /**
   * Whether the change of this event carries the mark.
   *
   * @param event The change event of MongoDB
   * @return {@code true} if somebody lost the sight of the entity by this change
   */
  public static boolean isMarkedIn(
      final ChangeStreamDocument<Document> event) {

    if (event.getUpdateDescription() != null) {
      final var updatedFields = event.getUpdateDescription().getUpdatedFields();
      return (updatedFields != null) && updatedFields.containsKey(FIELD) && !updatedFields.get(FIELD).isNull();
    }
    return (event.getFullDocument() != null) && (event.getFullDocument().get(FIELD) != null);

  }

}
