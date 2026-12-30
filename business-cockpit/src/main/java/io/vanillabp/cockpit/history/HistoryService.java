package io.vanillabp.cockpit.history;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import io.vanillabp.cockpit.bpms.OutcomeOfStoring;
import io.vanillabp.cockpit.config.CockpitMongoTemplate;
import io.vanillabp.cockpit.exceptions.BcInvalidRequestException;
import io.vanillabp.cockpit.history.model.HistoryActor;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.mongo.CockpitTransactions;
import io.vanillabp.cockpit.mongo.MongoDbProperties;
import io.vanillabp.cockpit.mongo.MongoDbProperties.Mode;
import io.vanillabp.cockpit.tasklist.model.UserTask;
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

  /** The most entries one page holds. The history has no other limit. */
  private static final int LARGEST_PAGE = 1_000;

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
   * Stores an entry a workflow module added itself. Whether the cockpit knows the user task or the
   * case already does not matter. Its creation may still be on the way, and until it is there nobody
   * can read the entry.
   * <p>
   * The case of a user task the cockpit holds is the one stored with the task, whatever the report
   * says. A workflow module cannot always tell it: the BPMS may have forgotten a task which ended.
   *
   * @param idWithinTheModule The id the workflow module gave the entry. An entry of the same module
   *        and id which is there already stays as it is.
   * @param userTaskId The user task it is about, or {@code null} for one about the case
   * @param workflowId The id of the case, as the workflow module reports it
   * @param by The workflow module, and the user it names
   * @param at When it happened
   * @param texts What happened, as a text per language. A blank text is left out.
   * @return Whether the cockpit has the entry now, and if not, whether the same report can go through
   *         when it comes again
   * @throws BcInvalidRequestException if there is no text in any language, or if one of the ids is
   *         missing
   */
  public OutcomeOfStoring add(
      final String idWithinTheModule,
      final String userTaskId,
      final String workflowId,
      final HistoryActor by,
      final OffsetDateTime at,
      final Map<String, String> texts) {

    // without the two ids, two entries would share one id here, and the second would be lost
    refuseWithout("id", idWithinTheModule);
    refuseWithout("workflowModuleId", by.id());
    refuseWithout("workflowId", workflowId);
    final var written = new LinkedHashMap<String, String>();
    if (texts != null) {
      texts.forEach((
          language,
          text) -> {
        if (StringUtils.hasText(text)) {
          written.put(language, text);
        }
      });
    }
    if (written.isEmpty()) {
      throw new BcInvalidRequestException("'texts' holds no text");
    }

    try {
      mongoTemplate.insert(HistoryEntry.addedByAWorkflowModule(
          idWithinTheModule, userTaskId, storedCaseOr(workflowId, userTaskId), by, at, written));
      return OutcomeOfStoring.upToDate();
    } catch (DuplicateKeyException e) {
      log.debug("Entry '{}' of workflow module '{}' is in the history already", idWithinTheModule, by.id());
      return OutcomeOfStoring.upToDate();
    } catch (Exception e) {
      return OutcomeOfStoring.saveFailed("entry '"
          + idWithinTheModule
          + "' of workflow module '"
          + by.id()
          + "' for the history", e);
    }

  }

  private String storedCaseOr(
      final String reported,
      final String userTaskId) {

    if (userTaskId == null) {
      return reported;
    }
    final var query = new Query(Criteria.where("id").is(userTaskId));
    query.fields().include("workflowId");
    final var userTask = mongoTemplate.findOne(query, UserTask.class);
    return (userTask == null) || (userTask.getWorkflowId() == null) ? reported : userTask.getWorkflowId();

  }

  private static void refuseWithout(
      final String field,
      final String value) {

    if (!StringUtils.hasText(value)) {
      throw new BcInvalidRequestException("'"
          + field
          + "' is missing");
    }

  }

  /**
   * One page of the history of a user task, the newest entry first. Nobody is asked here whether
   * the caller may see the task. That is the caller's to do before.
   *
   * @param userTaskId The id of the user task
   * @param pageNumber The number of the page, starting at 0
   * @param pageSize How many entries a page holds
   * @return The page
   * @throws BcInvalidRequestException if the number of the page is negative, or if the page holds
   *         none or more than 1000 entries
   */
  public Page<HistoryEntry> historyOfUserTask(
      final String userTaskId,
      final int pageNumber,
      final int pageSize) {

    return pageOf(
        Criteria.where("entity").is(HistoryEntry.USER_TASK).and("entityId").is(userTaskId), pageNumber, pageSize);

  }

  /**
   * One page of the history of a case, the newest entry first. Nobody is asked here whether the
   * caller may see the case or its user tasks. That is the caller's to do before.
   * <p>
   * The caller names the user tasks, and an entry is found by its task alone. The case stored with the
   * entry is not asked. It can be the wrong one for an entry which came before its task, see
   * {@link #add}.
   *
   * @param workflowId The id of the case
   * @param userTaskIds The user tasks of the case whose entries are wanted as well
   * @param pageNumber The number of the page, starting at 0
   * @param pageSize How many entries a page holds
   * @return The page
   * @throws BcInvalidRequestException if the number of the page is negative, or if the page holds
   *         none or more than 1000 entries
   */
  public Page<HistoryEntry> historyOfWorkflow(
      final String workflowId,
      final Collection<String> userTaskIds,
      final int pageNumber,
      final int pageSize) {

    final var itsOwn = Criteria.where("entity").is(HistoryEntry.WORKFLOW);
    return pageOf(
        userTaskIds.isEmpty()
            ? itsOwn.and("entityId").is(workflowId)
            : new Criteria().orOperator(
                itsOwn.and("entityId").is(workflowId),
                Criteria.where("entity").is(HistoryEntry.USER_TASK).and("entityId").in(userTaskIds)),
        pageNumber,
        pageSize);

  }

  /**
   * Sorted by the exact time, whatever kind of entry it is. Only entries of the same microsecond are
   * left to the id, so that they stay on their pages.
   * <p>
   * The two numbers come from the query of a request. They are checked here and not by a constraint
   * in the OpenAPI file. The generated interface would throw a {@code ConstraintViolationException}
   * for it, which is answered with 500, see decision 39 in the repository's DECISIONS.md.
   */
  private Page<HistoryEntry> pageOf(
      final Criteria criteria,
      final int pageNumber,
      final int pageSize) {

    if (pageNumber < 0) {
      throw new BcInvalidRequestException("'pageNumber' is negative");
    }
    if ((pageSize < 1) || (pageSize > LARGEST_PAGE)) {
      throw new BcInvalidRequestException("'pageSize' is not between 1 and "
          + LARGEST_PAGE);
    }
    final var page = PageRequest.of(pageNumber, pageSize, Sort.by(Direction.DESC, "atMicros", "_id"));
    final var entries = mongoTemplate.find(new Query(criteria).with(page), HistoryEntry.class);
    return PageableExecutionUtils.getPage(
        entries, page, () -> mongoTemplate.count(new Query(criteria), HistoryEntry.class));

  }

  /**
   * Deletes the history of a user task or a case. The cockpit deletes neither today. Whoever adds
   * that calls this method as well, or the history of a deleted entry stays for good. It also adds an
   * index on {@code workflowId}, because the entries of a case are found by it here and nowhere else.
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
