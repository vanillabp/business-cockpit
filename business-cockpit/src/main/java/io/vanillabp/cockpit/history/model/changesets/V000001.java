package io.vanillabp.cockpit.history.model.changesets;

import org.springframework.data.domain.Sort.Direction;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Component;

import com.phactum.mongodb.changesets.DbChangeset;
import com.phactum.mongodb.changesets.DbChangesetConfiguration;

import io.vanillabp.cockpit.history.model.HistoryEntry;

/**
 * Creates the collection of the history. A user task or a case which exists already starts with an
 * empty history, because nobody knows what happened to it before.
 */
@Component("V100_History")
@DbChangesetConfiguration(author = "stephanpelikan")
public class V000001 {

  private static final String INDEX_OF_THE_ENTITY = "_entityAndEntityIdAndAtMicros";

  /** Creates the changeset. The changeset runner finds it as a Spring bean. */
  public V000001() {
  }

  /**
   * Creates the collection and the one index every page of the history is read with. The history of
   * a case together with its user tasks names the ids of those tasks, so it uses this index as well.
   * It ends with the id, because a page is sorted by the time and then by the id. The time is the one
   * in microseconds, see {@code HistoryEntry.getAt()}.
   *
   * @param mongo The template to change the database with
   * @return The command which undoes the changeset
   */
  @DbChangeset(order = 5000)
  public String createHistoryCollection(
      final MongoTemplate mongo) {

    mongo.createCollection(HistoryEntry.COLLECTION_NAME);

    mongo.indexOps(HistoryEntry.COLLECTION_NAME).createIndex(new Index()
        .on("entity", Direction.ASC)
        .on("entityId", Direction.ASC)
        .on("atMicros", Direction.ASC)
        .on("_id", Direction.ASC)
        .named(INDEX_OF_THE_ENTITY));

    return "{ drop: '"
        + HistoryEntry.COLLECTION_NAME
        + "' }";

  }

}
