package io.vanillabp.cockpit.history;

import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import io.vanillabp.cockpit.config.CockpitMongoTemplate;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.mongo.CockpitTransactions;
import io.vanillabp.cockpit.mongo.MongoDbProperties;
import io.vanillabp.cockpit.mongo.MongoDbProperties.Mode;
import lombok.extern.slf4j.Slf4j;

/**
 * Writes the history of the user tasks and the cases: who did what and when. Entries are only ever
 * added.
 * <p>
 * A change and its entry are stored in one transaction, so there is no change without an entry and
 * no entry without a change. Azure Cosmos DB for MongoDB has no transaction over two collections.
 * There the change is stored first and the entry after it. If the entry fails, a warning says so and
 * the change stays.
 * <p>
 * The note texts and the texts of a workflow module are personal data. No log line of this class
 * holds one, and none holds the message of an exception, because MongoDB may repeat a value in it.
 */
@Service
@Slf4j
public class HistoryService {

  private final MongoTemplate mongoTemplate;

  /** {@code null} where the database has no transaction over two collections. */
  private final CockpitTransactions transactions;

  /**
   * Creates the service.
   *
   * @param mongoTemplate The template of the cockpit
   * @param properties The MongoDB settings, which say whether the database has transactions over
   *        two collections
   */
  public HistoryService(
      final MongoTemplate mongoTemplate,
      final MongoDbProperties properties) {

    this.mongoTemplate = mongoTemplate;
    if (properties.getMode() == Mode.AZURE_COSMOS_MONGO_4_2) {
      this.transactions = null;
      log.info(
          "Azure Cosmos DB for MongoDB has no transaction over two collections. So an entry of the "
              + "history is written after the change it is about, and a warning says if that fails.");
    } else {
      this.transactions = new CockpitTransactions(
          mongoTemplate.getMongoDatabaseFactory(), mongoTemplate instanceof CockpitMongoTemplate cockpit
              ? cockpit.writeConcernApplied() : null);
    }

  }

  /**
   * Makes a change and writes its entries, in one transaction where the database has one.
   *
   * @param <R> The type of the result
   * @param change Writes the change
   * @param entries Builds the entries from what the change returned, none if it changed nothing
   * @return What the change returned
   * @throws io.vanillabp.cockpit.mongo.WriteConflictException if somebody else changed the same
   *         document at the same time, see {@link #againOnAWriteConflict(Supplier)}
   */
  public <R> R writeWithItsEntries(
      final Supplier<R> change,
      final Function<R, List<HistoryEntry>> entries) {

    if (transactions != null) {
      return transactions.inOneTransaction(() -> {
        final var changed = change.get();
        insert(entries.apply(changed));
        return changed;
      });
    }

    final var changed = change.get();
    final var toBeWritten = entries.apply(changed);
    try {
      insert(toBeWritten);
    } catch (Exception e) {
      toBeWritten.forEach(entry -> log.warn(
          "The history of {} '{}' misses an entry: '{}' is stored, but its entry could not be written ({}).",
          entry.getEntity(), entry.getEntityId(), entry.getWhat(), e.getClass().getSimpleName()));
    }
    return changed;

  }

  /**
   * Makes a whole change again if its transaction met another writer of the same document. The
   * change has to read what it changes, so each attempt works on what is stored by then.
   *
   * @param <R> The type of the result
   * @param readChangeAndWrite The change
   * @return What the change returned
   */
  public <R> R againOnAWriteConflict(
      final Supplier<R> readChangeAndWrite) {

    return transactions == null
        ? readChangeAndWrite.get()
        : transactions.againOnAWriteConflict(readChangeAndWrite);

  }

  private void insert(
      final Collection<HistoryEntry> entries) {

    if (entries.size() == 1) {
      mongoTemplate.insert(entries.iterator().next());
    } else if (!entries.isEmpty()) {
      mongoTemplate.insert(entries, HistoryEntry.class);
    }

  }

  /**
   * Deletes the history of a user task or a case. The cockpit deletes neither today. Whoever adds
   * that calls this method as well, or the history of a deleted entry stays for good.
   *
   * @param entity {@link HistoryEntry#USER_TASK} or {@link HistoryEntry#WORKFLOW}
   * @param entityId The id of the user task or the case. For a case the entries of its user tasks go
   *        as well.
   * @return How many entries were deleted
   */
  public long deleteFor(
      final String entity,
      final String entityId) {

    final var itsOwn = Criteria.where("entity").is(entity).and("entityId").is(entityId);
    final var criteria = HistoryEntry.WORKFLOW.equals(entity)
        ? new Criteria().orOperator(itsOwn, Criteria.where("workflowId").is(entityId))
        : itsOwn;
    return mongoTemplate.remove(new Query(criteria), HistoryEntry.class).getDeletedCount();

  }

}
