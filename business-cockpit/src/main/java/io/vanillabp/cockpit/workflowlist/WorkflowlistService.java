package io.vanillabp.cockpit.workflowlist;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.bson.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Order;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.messaging.Message;
import org.springframework.data.mongodb.core.messaging.Subscription;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.CriteriaDefinition;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.mongodb.client.model.changestream.ChangeStreamDocument;

import io.vanillabp.cockpit.bpms.OrderOfReports;
import io.vanillabp.cockpit.bpms.OutcomeOfStoring;
import io.vanillabp.cockpit.bpms.SuspensionOfARecord;
import io.vanillabp.cockpit.bpms.SuspensionRule;
import io.vanillabp.cockpit.bpms.WhatAnEndReports;
import io.vanillabp.cockpit.config.startup.CockpitConfiguration;
import io.vanillabp.cockpit.config.startup.MapKeyDotReplacement;
import io.vanillabp.cockpit.config.startup.SortIndexLimit;
import io.vanillabp.cockpit.history.HistoryService;
import io.vanillabp.cockpit.history.RecordedFields;
import io.vanillabp.cockpit.history.model.HistoryActor;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.history.model.WhatHappened;
import io.vanillabp.cockpit.mongo.WriteConflictException;
import io.vanillabp.cockpit.mongo.changestreams.ChangeStreamUtils;
import io.vanillabp.cockpit.mongo.changestreams.LatestChange;
import io.vanillabp.cockpit.mongo.updateinfo.UpdateInformationAware;
import io.vanillabp.cockpit.users.model.Person;
import io.vanillabp.cockpit.util.ListPaths;
import io.vanillabp.cockpit.util.NotesOfTheCockpit;
import io.vanillabp.cockpit.util.SearchCriteriaHelper;
import io.vanillabp.cockpit.util.SearchQuery;
import io.vanillabp.cockpit.util.SortIndexes;
import io.vanillabp.cockpit.util.kwic.KwicResult;
import io.vanillabp.cockpit.util.kwic.KwicService;
import io.vanillabp.cockpit.workflowlist.model.Workflow;
import io.vanillabp.cockpit.workflowlist.model.WorkflowEndReason;
import io.vanillabp.cockpit.workflowlist.model.WorkflowRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

/**
 * Reads and stores the workflows the cockpit holds. It has two kinds of callers: the GUI API, where
 * every call names a {@link WorkflowVisibility} which decides what the caller may reach, and the
 * reports of the workflow modules, which belong to no user.
 * <p>
 * It also watches the collection for changes and turns every change into a
 * {@link WorkflowChangedNotification} for the open browsers.
 */
@Service
@Slf4j
public class WorkflowlistService {

  /** Which workflows a list holds, depending on whether they ended. */
  public enum RetrieveItemsMode {
    /** Every workflow, ended or not. */
    All,
    /**
     * The workflows which have not ended, or ended after the user started to page. A suspended
     * workflow has not ended, so it belongs here.
     */
    InProgress,
    /**
     * The workflows which ended before the user started to page. A workflow is in this list or in
     * {@link #InProgress}, never in both.
     */
    Done
  }

  /**
   * The prefix of the name of every sort index of the workflows.
   * <p>
   * Released database changesets read this value. Changing it changes what they do on a new
   * database, without a line of them changing, so it stays as it is. {@code NamesTheReleasedChangesetsReadTest}
   * fails when it changes.
   */
  public static final String INDEX_CUSTOM_SORT_PREFIX = SortIndexes.INDEX_PREFIX;
  /** The field of the start of a workflow, which the list is sorted by first by default. */
  public static final String PROPERTY_CREATEDAT = "createdAt";
  /** The field of the id, which the list is sorted by last by default. */
  public static final String PROPERTY_ID = "id";

  private static final List<Sort.Order> DEFAULT_ORDER_ASC = List.of(
      Order.asc(PROPERTY_CREATEDAT),
      Order.asc(PROPERTY_ID)
  );
  private static final List<Sort.Order> DEFAULT_ORDER_DESC = List.of(
      Order.desc(PROPERTY_CREATEDAT),
      Order.desc(PROPERTY_ID)
  );

  /**
   * The top-level fields a list of workflows may be sorted and filtered by: every field of
   * {@code Workflow} in the GUI API which is stored under the same name. Keys of the business data
   * are allowed as well, see {@link ListPaths}.
   */
  public static final Set<String> FIELDS_OF_THE_LIST = Set.of(
      PROPERTY_ID, "version", "initiator", PROPERTY_CREATEDAT, "updatedAt", "endedAt",
      "workflowModuleId", "comment", "bpmnProcessId", "bpmnProcessVersion", "businessId", "title",
      "uiUriType", "accessibleToUsers", "accessibleToGroups", "detailsFulltextSearch", "endReason", "note",
      "suspendedAt", "suspendedBy");

  /**
   * The fields of {@link #FIELDS_OF_THE_LIST} which hold a list. A sort names at most one of them,
   * see {@link SortIndexes}.
   */
  public static final Set<String> LIST_FIELDS_OF_THE_LIST = Set.of("accessibleToUsers", "accessibleToGroups");

  @Autowired
  private ApplicationEventPublisher applicationEventPublisher;

  @Autowired
  private ChangeStreamUtils changeStreamUtils;

  @Autowired
  private WorkflowRepository workflowRepository;

  @Autowired
  private MongoTemplate mongoTemplate;

  @Autowired
  private KwicService kwicService;

  @Autowired
  private Environment environment;

  @Autowired
  private HistoryService history;

  private ListPaths listPaths;

  private SortIndexes sortIndexes;

  private Subscription dbChangesSubscription;

  /**
   * Called by Spring.
   */
  public WorkflowlistService() {

  }

  /**
   * Sets up the rule for the paths of a list request and learns the sort indexes which exist
   * already. Called by Spring once the fields are set.
   */
  @PostConstruct
  protected void initializeTrackingOfIndexes() {

    listPaths = new ListPaths(
        FIELDS_OF_THE_LIST, MapKeyDotReplacement.configuredIn(environment));
    sortIndexes = new SortIndexes(
        Workflow.COLLECTION_NAME, listPaths, LIST_FIELDS_OF_THE_LIST, SortIndexLimit.configuredIn(
            environment), CockpitConfiguration.MONGODB_SORT_INDEXES_PER_COLLECTION, mongoTemplate, log);
    sortIndexes.learnExistingIndexes();

  }

  /**
   * Stores what a workflow module reports about a case it has just started.
   * <p>
   * If the cockpit already holds the case, the creation stores nothing but its start. A creation
   * is the oldest report there is, so later reports have said everything else again. The start
   * is stored if it is earlier than the stored one. A change which created the case set the
   * stored start to the time of that change. There is one exception: if the cockpit learned
   * about the case from its end alone, it has been waiting for exactly this report.
   *
   * @param workflowId The case the report is about
   * @param eventTimestamp When the workflow module started the case, by its own clock
   * @param asReported The case as the report describes it
   * @return Whether the cockpit is up to date about the case, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportCreatedWorkflow(
      final String workflowId,
      final OffsetDateTime eventTimestamp,
      final Supplier<Workflow> asReported) {

    return againOnAWriteConflict(
        workflowId, () -> takeCreatedWorkflow(workflowId, eventTimestamp, asReported));

  }

  private OutcomeOfStoring takeCreatedWorkflow(
      final String workflowId,
      final OffsetDateTime eventTimestamp,
      final Supplier<Workflow> asReported) {

    final var stored = getWorkflow(workflowId);
    if (stored == null) {
      return storeReportedWorkflow(asReported.get(), WhatHappened.CREATED, eventTimestamp);
    }
    final var before = RecordedFields.of(stored);

    if (!stored.isKnownFromItsEndAlone()) {
      // a creation's timestamp is the moment the case began. A change which arrived first
      // and created the case gave it the time of that change as its start instead
      if (OrderOfReports.isEarlierThanTheStoredStart(eventTimestamp, stored.getCreatedAt())) {
        stored.setCreatedAt(eventTimestamp);
        return save(stored, entryOfAReport(
            stored, idOf(asReported.get().getInitiator()), WhatHappened.CREATED, eventTimestamp, before));
      }
      reportChangesNothing(workflowId, "creation", eventTimestamp, stored);
      return OutcomeOfStoring.upToDate();
    }

    // the creation's own start replaces the start the end gave the case. If the end
    // reported a start, both are the same. If not, the end used its own time
    final var workflow = asReported.get();
    final var initiatorOfTheCreation = idOf(workflow.getInitiator());
    // the end is the younger report of the two and stays untouched, as does everything the
    // cockpit itself has recorded about the case since the end arrived
    workflow.setVersion(stored.getVersion());
    workflow.replaces(stored);
    workflow.setEndedAt(stored.getEndedAt());
    workflow.setEndReason(stored.getEndReason());
    workflow.setComment(stored.getComment());
    workflow.setInitiator(stored.getInitiator());
    workflow.setNote(stored.getNote());
    workflow.setLatestEventAt(stored.getLatestEventAt());
    // this report fills in what the end could not say about the case. Where the end did say
    // something, the end is younger and wins. One rule decides both cases
    workflow.setDetails(
        WhatAnEndReports.whatToStore(stored.getDetails(), workflow.getDetails()));
    workflow.setDetailsFulltextSearch(
        WhatAnEndReports.whatToStore(stored.getDetailsFulltextSearch(), workflow.getDetailsFulltextSearch()));
    // the cockpit reported this case when the end arrived, so its own clock reading stands
    workflow.setReportedAt(stored.getReportedAt());
    return save(workflow, entryOfAReport(
        workflow, initiatorOfTheCreation, WhatHappened.CREATED, eventTimestamp, before));

  }

  /**
   * Stores what a workflow module reports about a change of a case.
   *
   * @param workflowId The case the report is about
   * @param eventTimestamp When the change happened, by the workflow module's clock
   * @param asReported The case as the report describes it, for a case the cockpit does not hold
   * @param ontoStored Lays the report onto the case the cockpit holds
   * @return Whether the cockpit is up to date about the case, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportChangedWorkflow(
      final String workflowId,
      final OffsetDateTime eventTimestamp,
      final Supplier<Workflow> asReported,
      final Consumer<Workflow> ontoStored) {

    return againOnAWriteConflict(
        workflowId, () -> takeChangedWorkflow(workflowId, eventTimestamp, asReported, ontoStored));

  }

  private OutcomeOfStoring takeChangedWorkflow(
      final String workflowId,
      final OffsetDateTime eventTimestamp,
      final Supplier<Workflow> asReported,
      final Consumer<Workflow> ontoStored) {

    final var stored = getWorkflow(workflowId);
    // reporting a change of a case the cockpit never saw creates it, so a cockpit added to a
    // running system does not stay blind to the cases that existed before
    if (stored == null) {
      return storeReportedWorkflow(asReported.get(), WhatHappened.CHANGED, eventTimestamp);
    }

    if (OrderOfReports.isOlderThanWhatIsStored(eventTimestamp, stored.getLatestEventAt())) {
      reportChangesNothing(workflowId, "change", eventTimestamp, stored);
      return OutcomeOfStoring.upToDate();
    }

    // a change never reopens a case: an end is mapped onto 'endedAt' by neither mapper
    final var before = RecordedFields.of(stored);
    ontoStored.accept(stored);
    stored.setLatestEventAt(eventTimestamp);
    return save(stored, entryOfAReport(
        stored, idOf(stored.getInitiator()), WhatHappened.CHANGED, eventTimestamp, before));

  }

  /**
   * Stores that a case has ended, completed or cancelled.
   * <p>
   * An end of a case the cockpit does not hold creates the case, ended. The creation may still
   * be waiting in the outbox of the workflow module. Dropping the end would leave the cockpit
   * showing that case as running for good once the creation arrives.
   * <p>
   * An end is recorded even where the cockpit holds something younger, because nothing which
   * comes after it undoes it. Whatever such an end reports besides the end itself is older than
   * what is stored, and it is left out.
   *
   * @param workflowId The case the report is about
   * @param eventTimestamp When the case ended, by the workflow module's clock
   * @param endReason Whether the case was completed or cancelled
   * @param reportedStart When the case was started, as the end reports it, or {@code null}
   *        where it does not. Read only where the end creates the case
   * @param ontoStored Lays the report onto the case the cockpit holds, or onto an empty one
   * @return Whether the cockpit is up to date about the case, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportEndedWorkflow(
      final String workflowId,
      final OffsetDateTime eventTimestamp,
      final WorkflowEndReason endReason,
      final OffsetDateTime reportedStart,
      final Consumer<Workflow> ontoStored) {

    return againOnAWriteConflict(
        workflowId, () -> takeEndedWorkflow(workflowId, eventTimestamp, endReason, reportedStart, ontoStored));

  }

  private OutcomeOfStoring takeEndedWorkflow(
      final String workflowId,
      final OffsetDateTime eventTimestamp,
      final WorkflowEndReason endReason,
      final OffsetDateTime reportedStart,
      final Consumer<Workflow> ontoStored) {

    final var stored = getWorkflow(workflowId);
    if (stored == null) {
      final var workflow = new Workflow();
      workflow.setId(workflowId);
      ontoStored.accept(workflow);
      // the user interface needs a start for every case. Where the end does not say when
      // the case began, the end is the earliest moment the cockpit knows of
      workflow.setCreatedAt(reportedStart != null ? reportedStart : eventTimestamp);
      workflow.setKnownFromItsEndAlone(true);
      endWorkflow(workflow, eventTimestamp, endReason);
      return storeReportedWorkflow(workflow, WhatHappened.ENDED, eventTimestamp);
    }

    if (stored.getEndedAt() != null) {
      reportChangesNothing(workflowId, "end", eventTimestamp, stored);
      return OutcomeOfStoring.upToDate();
    }

    final var before = RecordedFields.of(stored);
    if (!OrderOfReports.isOlderThanWhatIsStored(eventTimestamp, stored.getLatestEventAt())) {
      ontoStored.accept(stored);
      stored.setLatestEventAt(eventTimestamp);
    }
    endWorkflow(stored, eventTimestamp, endReason);
    // an end which names nobody keeps the initiator the case has, so the end itself is asked. That
    // also names who ended the case where the rest of the end is left out above
    final var theEndAlone = new Workflow();
    ontoStored.accept(theEndAlone);
    return save(stored, entryOfAReport(
        stored, idOf(theEndAlone.getInitiator()), WhatHappened.ENDED, eventTimestamp, before));

  }

  /**
   * Stores that the process instance which is a workflow was suspended. The case stays in every list
   * and carries the moment of the suspension in {@code suspendedAt}, see
   * {@link SuspensionOfARecord} for the rules.
   * <p>
   * A suspension of a case the cockpit does not hold is left out. The report names nothing but the
   * moment and a person, so it cannot create the case. The creation brings the case, and the next
   * report about the suspension marks it.
   *
   * @param workflowId The case the report is about
   * @param eventTimestamp When the process instance was suspended, by the workflow module's clock
   * @param suspendedBy Who suspended the process instance, or {@code null} where nobody is named
   * @return Whether the cockpit is up to date about the case, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportSuspendedWorkflow(
      final String workflowId,
      final OffsetDateTime eventTimestamp,
      final String suspendedBy) {

    return againOnAWriteConflict(workflowId, () -> reportSuspension(
        workflowId, "suspension", WhatHappened.SUSPENDED, eventTimestamp, suspendedBy, SuspensionOfARecord::suspend));

  }

  /**
   * Stores that the process instance which is a workflow was activated again after a suspension. It
   * is the counterpart of {@link #reportSuspendedWorkflow(String, OffsetDateTime, String)}.
   *
   * @param workflowId The case the report is about
   * @param eventTimestamp When the process instance was activated, by the workflow module's clock
   * @param suspendedBy Who activated the process instance, or {@code null} where nobody is named
   * @return Whether the cockpit is up to date about the case, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportActivatedWorkflow(
      final String workflowId,
      final OffsetDateTime eventTimestamp,
      final String suspendedBy) {

    return againOnAWriteConflict(workflowId, () -> reportSuspension(
        workflowId, "activation", WhatHappened.ACTIVATED, eventTimestamp, suspendedBy, SuspensionOfARecord::activate));

  }

  private OutcomeOfStoring reportSuspension(
      final String workflowId,
      final String kindOfReport,
      final WhatHappened what,
      final OffsetDateTime eventTimestamp,
      final String suspendedBy,
      final SuspensionRule<Workflow> rule) {

    final var stored = getWorkflow(workflowId);
    if (stored == null) {
      log.info(
          "Leaving out the reported {} of workflow '{}' at {}: the cockpit does not know the case. "
              + "Its creation brings it, and the next report about its suspension marks it.",
          kindOfReport,
          workflowId,
          eventTimestamp);
      return OutcomeOfStoring.upToDate();
    }

    final var before = RecordedFields.of(stored);
    final var outcome = rule.apply(stored, eventTimestamp, suspendedBy);
    if (outcome == SuspensionOfARecord.Outcome.CHANGED) {
      return save(stored, entryOfAReport(stored, suspendedBy, what, eventTimestamp, before));
    }
    if (outcome != SuspensionOfARecord.Outcome.REPEATED) {
      log.info(
          "Keeping workflow '{}' as it is: the reported {} happened at {}, and what is stored is about {}",
          workflowId,
          kindOfReport,
          eventTimestamp,
          "a younger suspension or activation");
    }
    return OutcomeOfStoring.upToDate();

  }

  private static void endWorkflow(
      final Workflow workflow,
      final OffsetDateTime timestamp,
      final WorkflowEndReason endReason) {

    workflow.setEndedAt(timestamp);
    workflow.setEndReason(endReason);

  }

  /**
   * Says that a report was read and stored nothing, because the cockpit already holds something
   * younger. It belongs in the log, because it explains a change a workflow module sent and
   * nobody finds in the cockpit.
   */
  private void reportChangesNothing(
      final String workflowId,
      final String kindOfReport,
      final OffsetDateTime eventTimestamp,
      final Workflow stored) {

    log.info(
        "Keeping workflow '{}' as it is: the reported {} happened at {}, and what is stored is about {}",
        workflowId,
        kindOfReport,
        eventTimestamp,
        stored.getEndedAt() != null
            ? "the end of the case"
            : stored.getLatestEventAt());

  }

  /** A case the cockpit stores for the first time. */
  private OutcomeOfStoring storeReportedWorkflow(
      final Workflow workflow,
      final WhatHappened what,
      final OffsetDateTime eventTimestamp) {

    // the cockpit's own clock, see Workflow#getReportedAt
    workflow.setReportedAt(OffsetDateTime.now());
    workflow.setLatestEventAt(eventTimestamp);

    return save(workflow, entryOfAReport(
        workflow, idOf(workflow.getInitiator()), what, eventTimestamp, RecordedFields.of((Workflow) null)));

  }

  /**
   * The entry a report leaves in the history of its case.
   *
   * @param before The fields of the case before the report
   * @return The entry, or none for a change which changed nothing the history records
   */
  private static List<HistoryEntry> entryOfAReport(
      final Workflow workflow,
      final String initiator,
      final WhatHappened what,
      final OffsetDateTime eventTimestamp,
      final RecordedFields before) {

    final var changes = before.changesUntil(RecordedFields.of(workflow), what);
    if ((what == WhatHappened.CHANGED) && changes.isEmpty()) {
      return List.of();
    }
    return List.of(HistoryEntry.ofWorkflow(
        workflow.getId(), HistoryActor
            .workflowModule(workflow.getWorkflowModuleId(), initiator),
        what, eventTimestamp, changes));

  }

  private static String idOf(
      final Person person) {

    return person == null ? null : person.getId();

  }

  /**
   * Stores a report, and stores it again if its transaction met another writer of the same case.
   * The report is weighed anew each time, against what is stored by then.
   */
  private OutcomeOfStoring againOnAWriteConflict(
      final String workflowId,
      final Supplier<OutcomeOfStoring> report) {

    try {
      return history.againOnAWriteConflict(report);
    } catch (WriteConflictException e) {
      return saveFailed(workflowId, e);
    }

  }

  private static OutcomeOfStoring saveFailed(
      final String workflowId,
      final Exception failure) {

    return OutcomeOfStoring.saveFailed("workflow '"
        + workflowId
        + "'", failure);

  }

  private OutcomeOfStoring save(
      final Workflow workflow,
      final List<HistoryEntry> entries) {

    // every save of this service stores a report, so the latest change is the one the report
    // names. A note written in the cockpit before is no longer the latest change
    workflow.recordInitiatorOfLatestChange(
        workflow.getInitiator() == null
            ? UpdateInformationAware.SYSTEM_USER
            : workflow.getInitiator().getId());
    try {
      history.writeWithItsEntries(() -> workflowRepository.save(workflow), saved -> entries);
      return OutcomeOfStoring.upToDate();
    } catch (WriteConflictException e) {
      throw e;
    } catch (Exception e) {
      // not logged here: the way the report came in logs it once, with what it knows of the
      // report besides, and says what happens to it next
      return saveFailed(workflow.getId(), e);
    }

  }

  /**
   * One workflow by its id, with nobody asked whether the caller may see it. This is the way in
   * for what the BPMS reports, which knows the ids it sent and belongs to no user. Everything
   * answering a person goes through the overload taking a {@link WorkflowVisibility}.
   *
   * @param workflowId The id of the workflow
   * @return The workflow, or {@code null} if there is none of that id
   */
  public Workflow getWorkflow(
      final String workflowId) {

    return workflowRepository
        .findById(workflowId)
        .orElse(null);

  }

  /**
   * The workflow of that id which the given visibility lets through, or {@code null} when there
   * is none. The visibility sits in the query rather than in a check around it, so there is no
   * way to the workflow which skips it.
   *
   * @param visibility Which workflows the caller may reach
   * @param workflowId The id of the workflow
   * @return The workflow, or {@code null}
   */
  public Workflow getWorkflow(
      final WorkflowVisibility visibility,
      final String workflowId) {

    return mongoTemplate.findOne(
        new Query(buildWorkflowlistCriteria(
            visibility,
            null,
            RetrieveItemsMode.All,
            List.of(Criteria.where("id").is(workflowId)),
            null)),
        Workflow.class);

  }

  /**
   * Sets the note of a case, or clears it where the text is empty. Everybody who may reach the
   * case may change its note. An ended case is documentation, so its note stays as it is. The
   * note is written by an update of its own, see {@link NotesOfTheCockpit}.
   *
   * @param visibility Which workflows the caller may reach
   * @param currentUser The id of the user who writes the note
   * @param workflowId The id of the workflow
   * @param text The text of the note, or {@code null}
   * @return The workflow as it is stored now, or {@code null} if the caller may not reach it
   * @throws WorkflowAlreadyEndedException if the workflow has ended. Nothing is written then.
   */
  public Workflow setNote(
      final WorkflowVisibility visibility,
      final String currentUser,
      final String workflowId,
      final String text) {

    final var workflow = getWorkflow(visibility, workflowId);
    if (workflow == null) {
      return null;
    }
    refuseIfEnded(workflow);

    final var query = new Query(Criteria.where("id").is(workflowId)).addCriteria(NotesOfTheCockpit.notEnded());
    query.fields().include(NotesOfTheCockpit.FIELD);
    final var before = history.againOnAWriteConflict(() -> history.writeWithItsEntries(
        // answers the case as it was before the update, and with it the old note
        () -> mongoTemplate.findAndModify(
            query,
            LatestChange.recordIn(
                NotesOfTheCockpit.setTo(text, currentUser).set("initiatorOfLatestChange", initiatorFor(currentUser)),
                initiatorFor(currentUser)),
            FindAndModifyOptions.options().returnNew(false),
            Workflow.class),
        old -> old == null ? List.of() : entriesOfANote(List.of(old), initiatorFor(currentUser), text)));
    // the workflow ended between the read above and this write
    if (before == null) {
      throw new WorkflowAlreadyEndedException(workflowId);
    }

    return getWorkflow(workflowId);

  }

  /**
   * Sets the same note on several workflows, the same way as for one. Workflows the caller may
   * not reach are left out.
   *
   * @param visibility Which workflows the caller may reach
   * @param currentUser The id of the user who writes the note
   * @param workflowIds The ids of the workflows
   * @param text The text of the note, or {@code null}
   * @throws WorkflowAlreadyEndedException if one of the workflows the caller may reach has
   *         ended. None of them is changed then.
   */
  public void setNote(
      final WorkflowVisibility visibility,
      final String currentUser,
      final Collection<String> workflowIds,
      final String text) {

    final var found = mongoTemplate.find(
        new Query(buildWorkflowlistCriteria(
            visibility,
            null,
            RetrieveItemsMode.All,
            List.of(Criteria.where("id").in(workflowIds)),
            null)),
        Workflow.class);
    found.forEach(WorkflowlistService::refuseIfEnded);
    if (found.isEmpty()) {
      return;
    }

    final var ids = found.stream().map(Workflow::getId).toList();
    history.againOnAWriteConflict(() -> history.writeWithItsEntries(
        () -> {
          final var query = new Query(Criteria.where("id").in(ids)).addCriteria(NotesOfTheCockpit.notEnded());
          query.fields().include(NotesOfTheCockpit.FIELD);
          final var before = mongoTemplate.find(query, Workflow.class);
          mongoTemplate.updateMulti(
              new Query(Criteria.where("id").in(ids)).addCriteria(NotesOfTheCockpit.notEnded()),
              LatestChange.recordIn(
                  NotesOfTheCockpit.setTo(text, currentUser).set("initiatorOfLatestChange", initiatorFor(currentUser)),
                  initiatorFor(currentUser)),
              Workflow.class);
          return before;
        },
        before -> entriesOfANote(before, initiatorFor(currentUser), text)));

  }

  /** One entry per case whose note changed, so the history of each case is complete on its own. */
  private static List<HistoryEntry> entriesOfANote(
      final List<Workflow> before,
      final String initiator,
      final String text) {

    return before
        .stream()
        .filter(workflow -> NotesOfTheCockpit.changes(workflow.getNote(), text))
        .map(workflow -> HistoryEntry.ofWorkflow(
            workflow.getId(), HistoryActor.inTheCockpit(initiator), WhatHappened.NOTE_SET, OffsetDateTime
                .now(),
            NotesOfTheCockpit.change(workflow.getNote(), text)))
        .toList();

  }

  /**
   * The initiator a change in the cockpit records: the user who made it, or the cockpit itself
   * where no user is known.
   */
  private static String initiatorFor(
      final String currentUser) {

    return currentUser == null
        ? UpdateInformationAware.COCKPIT_USER
        : currentUser;

  }

  private static void refuseIfEnded(
      final Workflow workflow) {

    if (workflow.getEndedAt() != null) {
      throw new WorkflowAlreadyEndedException(workflow.getId());
    }

  }

  /**
   * One page of the workflow list. The sort index is created first if it is missing.
   *
   * @param pageNumber The number of the page, starting at 0
   * @param pageSize How many workflows a page holds
   * @param initialTimestamp When the user started to page through the list, or {@code null}
   *        for now. A workflow which ended after this time still counts as active, so the pages
   *        stay the same while the user pages.
   * @param visibility Which workflows the caller may reach
   * @param businessIds Only the workflows of these business ids, or {@code null} for all
   * @param workflowModuleIds Only the workflows of these workflow modules, or {@code null} or none
   *        for the workflows of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param sort The paths to sort by, separated by commas, or {@code null} for the start
   * @param sortAscending Whether to sort in ascending order
   * @param mode Which workflows the list holds
   * @return The page
   */
  public Page<Workflow> getWorkflows(
      final int pageNumber,
      final int pageSize,
      final OffsetDateTime initialTimestamp,
      final WorkflowVisibility visibility,
      final Collection<String> businessIds,
      final Collection<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final String sort,
      final boolean sortAscending,
      final RetrieveItemsMode mode) {

    final var orderBySort = getWorkflowListOrder(sort, sortAscending);
    final var pageRequest = PageRequest
        .ofSize(pageSize)
        .withPage(pageNumber)
        .withSort(Sort.by(orderBySort.order()));

    final var endedSince = initialTimestamp != null
        ? initialTimestamp
        : OffsetDateTime.now();

    final var query = new Query();
    query.addCriteria(
        buildWorkflowlistCriteria(
            visibility,
            endedSince,
            mode,
            withFilters(SearchCriteriaHelper.onlyTheWorkflowModules(workflowModuleIds), searchQueries),
            businessIds));

    // build index before retrieving data if necessary
    sortIndexes.ensureIndex(orderBySort.indexName(), orderBySort.toBeIndexed());

    final var numberOfWorkflowsFound = mongoTemplate
        .count(Query.of(query).limit(-1).skip(-1), Workflow.class);
    final var workflowsFound = mongoTemplate
        .find(query.with(pageRequest), Workflow.class);

    return PageableExecutionUtils.getPage(
        workflowsFound,
        pageRequest,
        () -> numberOfWorkflowsFound);

  }

  /**
   * The number of workflows of a list, with the same conditions as
   * {@link #getWorkflows(int, int, OffsetDateTime, WorkflowVisibility, Collection, Collection, Collection, String, boolean, RetrieveItemsMode)}.
   * Nothing is sorted and no workflow is read, so no sort index is needed either.
   *
   * @param initialTimestamp When the user started to page through the list, or {@code null}
   *        for now. A workflow which ended after this time still counts as active.
   * @param visibility Which workflows the caller may reach
   * @param businessIds Only the workflows of these business ids, or {@code null} for all
   * @param workflowModuleIds Only the workflows of these workflow modules, or {@code null} or none
   *        for the workflows of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param mode Which workflows the list holds
   * @return The number of workflows the list holds
   */
  public long countWorkflows(
      final OffsetDateTime initialTimestamp,
      final WorkflowVisibility visibility,
      final Collection<String> businessIds,
      final Collection<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final RetrieveItemsMode mode) {

    final var endedSince = initialTimestamp != null
        ? initialTimestamp
        : OffsetDateTime.now();

    final var query = new Query();
    query.addCriteria(
        buildWorkflowlistCriteria(
            visibility,
            endedSince,
            mode,
            withFilters(SearchCriteriaHelper.onlyTheWorkflowModules(workflowModuleIds), searchQueries),
            businessIds));
    return mongoTemplate.count(query, Workflow.class);

  }

  private record WorkflowListOrder(List<Order> order, String indexName, List<String> toBeIndexed) {
  }

  private WorkflowlistService.WorkflowListOrder getWorkflowListOrder(
      final String _sort,
      final boolean sortAscending) {

    sortIndexes.checkSort(_sort);
    final var sort = _sort == null
        ? PROPERTY_CREATEDAT
        : _sort;

    final var order = new LinkedList<Order>();
    final var defaultOrdering = new LinkedList<>(sortAscending ? DEFAULT_ORDER_ASC : DEFAULT_ORDER_DESC);
    final var indexProps = new LinkedList<String>();
    Arrays
        .stream(sort.split(",")) // maybe something like 'title.de,title.en' or just simply 'assignee'
        .filter(StringUtils::hasText)
        .peek(sortIndexes::checkPath)
        .peek(languageBasedSort -> {
          indexProps.add(languageBasedSort);
          final var defaultOrder = defaultOrdering
              .stream()
              .filter(propertyOrder -> propertyOrder.getProperty().equals(languageBasedSort))
              .findFirst();
          defaultOrder.ifPresent(defaultOrdering::remove);
        })
        .map(languageBasedSort -> sortAscending
            ? Order.asc(languageBasedSort).nullsLast()
            : Order.desc(languageBasedSort).nullsLast())
        .forEach(order::add);

    defaultOrdering
        .forEach(defaultOrder -> {
          order.add(defaultOrder);
          if (defaultOrder.getProperty().equals(PROPERTY_ID)) {
            indexProps.add("_id");
          } else {
            indexProps.add(defaultOrder.getProperty());
          }
        });

    return new WorkflowListOrder(order, sort, indexProps);

  }

  /**
   * The first workflows of the list again, for a browser which already shows some of them. The
   * query reads only the ids. The workflows the browser does not know yet are then loaded
   * completely.
   *
   * @param visibility Which workflows the caller may reach
   * @param size How many workflows to return at most
   * @param knownWorkflowIds The ids of the workflows the browser shows already
   * @param initialTimestamp When the user started to page through the list
   * @param businessIds Only the workflows of these business ids, or {@code null} for all
   * @param workflowModuleIds Only the workflows of these workflow modules, or {@code null} or none
   *        for the workflows of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param sort The paths to sort by, separated by commas, or {@code null} for the start
   * @param sortAscending Whether to sort in ascending order
   * @param mode Which workflows the list holds, or {@code null} for the active ones
   * @return The workflows as one page, with the number of all workflows of the list
   */
  public Page<Workflow> getWorkflowsUpdated(
      final WorkflowVisibility visibility,
      final int size,
      final Collection<String> knownWorkflowIds,
      final OffsetDateTime initialTimestamp,
      final Collection<String> businessIds,
      final Collection<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final String sort,
      final boolean sortAscending,
      final RetrieveItemsMode mode) {

    final var orderBySort = getWorkflowListOrder(sort, sortAscending);
    final var pageRequest = PageRequest
        .ofSize(size)
        .withPage(0)
        .withSort(Sort.by(orderBySort.order()));

    final var effectiveMode = mode != null ? mode : RetrieveItemsMode.InProgress;

    final var query = new Query();
    query.fields().include("_id");
    query.addCriteria(
        buildWorkflowlistCriteria(
            visibility,
            initialTimestamp,
            effectiveMode,
            withFilters(SearchCriteriaHelper.onlyTheWorkflowModules(workflowModuleIds), searchQueries),
            businessIds));
    final var numberOfWorkflows = mongoTemplate
        .count(Query.of(query).limit(-1).skip(-1), Workflow.class);

    // the query only fetches ids; workflows the client does not know yet are loaded completely
    final var result = mongoTemplate
        .find(query.with(pageRequest), Workflow.class)
        .stream()
        .map(workflow -> knownWorkflowIds.contains(workflow.getId())
            ? Optional.of(workflow)
            : workflowRepository.findById(workflow.getId()))
        .filter(Optional::isPresent)
        .map(Optional::get)
        .toList();

    return new PageImpl<>(
        result, Pageable
            .ofSize(result.isEmpty() ? 1 : result.size())
            .withPage(0), numberOfWorkflows);

  }

  /**
   * Starts to watch the collection for changes once the application has started.
   *
   * @param event The event which says the application has started
   */
  @EventListener
  public void subscribeToDbChanges(
      final ApplicationStartedEvent event) {

    dbChangesSubscription = changeStreamUtils.subscribe(
        Workflow.class,
        this::publishWorkflowChange);

  }

  /**
   * What a change to a workflow becomes: one notification per change event. Nothing is caught
   * here, for the reason given at {@code UserTaskService#publishUserTaskChange}.
   */
  private void publishWorkflowChange(
      final Message<ChangeStreamDocument<Document>, Workflow> message) {

    applicationEventPublisher.publishEvent(
        WorkflowChangedNotification.build(message));

  }

  /**
   * Suggestions for a search field of the workflow list: the words in a field which contain the
   * text typed so far. Only the workflows in progress are searched. Nothing is suggested for less than
   * three letters.
   *
   * @param endedSince When the user started to page through the list
   * @param visibility Which workflows the caller may reach
   * @param workflowModuleIds Only the workflows of these workflow modules, or {@code null} or none
   *        for the workflows of every workflow module
   * @param searchQueries The filters the user set in the list, or {@code null}
   * @param path The field to look for words in
   * @param query The text typed so far
   * @return The words found most often, at most 21, the most frequent first
   */
  public List<KwicResult> kwic(
      final OffsetDateTime endedSince,
      final WorkflowVisibility visibility,
      final Collection<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final String path,
      final String query) {

    listPaths.check("path", path);
    listPaths.checkFilters(searchQueries);
    if (!StringUtils.hasText(query) || (query.length() < 3)) {
      return List.of();
    }

    final var searchCriteria = new LinkedList<Criteria>();
    searchCriteria.add(new Criteria(path).regex(SearchCriteriaHelper.literally(query), "i"));
    searchCriteria.addAll(SearchCriteriaHelper.onlyTheWorkflowModules(workflowModuleIds));
    final var match = buildWorkflowlistCriteria(
        visibility,
        endedSince,
        RetrieveItemsMode.InProgress,
        searchCriteria,
        null);

    return kwicService.getKwicAggregatedResults(Workflow.class, match, searchQueries, path, query);
  }

  /**
   * The query behind every list and every request naming a single workflow. The part which
   * honours the user's permissions follows {@link WorkflowVisibility}.
   *
   * @param visibility Which workflows the caller may reach
   * @param initialTimestamp When the user started to page through the list. It decides whether a
   *        workflow which ended in the meantime counts as active.
   * @param mode Which workflows the list holds
   * @param predefinedCriterias More conditions a workflow has to meet, or {@code null}
   * @param businessIds Only the workflows of these business ids, or {@code null} for all
   * @return The criteria
   */
  public CriteriaDefinition buildWorkflowlistCriteria(
      final WorkflowVisibility visibility,
      final OffsetDateTime initialTimestamp,
      final RetrieveItemsMode mode,
      final List<Criteria> predefinedCriterias,
      final Collection<String> businessIds) {

    final var includeDanglingWorkflows = visibility.includeDanglingWorkflows();
    final var accessibleToUsers = visibility.accessibleToUsers();
    final var accessibleToGroups = visibility.accessibleToGroups();

    final var subCriterias = new LinkedList<Criteria>();

    // limit result according to users and groups

    final var userOrRestrictions = new LinkedList<Criteria>();
    if ((accessibleToUsers != null) && !accessibleToUsers.isEmpty()) {
      final var candidateUsersMatches = Criteria.where("accessibleToUsers.id").in(accessibleToUsers);
      userOrRestrictions.add(candidateUsersMatches);
    }
    if ((accessibleToGroups != null) && !accessibleToGroups.isEmpty()) {
      final var candidateGroupsMatches = Criteria.where("accessibleToGroups.id").in(accessibleToGroups);
      userOrRestrictions.add(candidateGroupsMatches);
    }

    if (!userOrRestrictions.isEmpty()) {
      if (includeDanglingWorkflows) {
        final var noAssigneeOrNoCandidate = Criteria.where("dangling").is(Boolean.TRUE);
        userOrRestrictions.add(noAssigneeOrNoCandidate);
      }
      subCriterias.add(new Criteria().orOperator(userOrRestrictions));
    }

    // limit result according to list mode

    // return consistent results across multiple requests of pages
    switch (mode) {
      case All:
        break;
      case InProgress:
        subCriterias.add(new Criteria().orOperator(
            Criteria.where("endedAt").exists(false),
            Criteria.where("endedAt").gte(initialTimestamp)));
        break;
      case Done:
        // the counterpart of InProgress: a workflow which ended after the user started to page
        // is still in progress for that user, so it must not be done as well. Without a moment
        // every ended workflow is done
        subCriterias.add(initialTimestamp == null
            ? Criteria.where("endedAt").ne(null)
            : Criteria.where("endedAt").lt(initialTimestamp));
        break;
      default:
        throw new RuntimeException("Unsupported mode '"
            + mode
            + "'! Did you forget to extend this switch instruction?");
    }

    if (businessIds != null && !businessIds.isEmpty()) {
      subCriterias.add(Criteria.where("businessId").in(businessIds));
    }

    // limit result according to predefined filters

    if ((predefinedCriterias != null) && !predefinedCriterias.isEmpty()) {
      subCriterias.addAll(predefinedCriterias);
    }

    return subCriterias.isEmpty() ? new Criteria() : new Criteria().andOperator(subCriterias);
  }

  /**
   * Stops watching the collection for changes. Called by Spring when the application stops.
   */
  @PreDestroy
  public void cleanup() {

    if (dbChangesSubscription != null) {
      changeStreamUtils.unsubscribe(dbChangesSubscription);
    }

  }

  /**
   * The conditions of a list together with the conditions of its filters, after the paths of the
   * filters are checked. They all go into one {@code andOperator}, see
   * {@link SearchCriteriaHelper#buildSearchCriteria(Collection)}.
   *
   * @throws io.vanillabp.cockpit.exceptions.BcInvalidRequestException if a path breaks
   *         the rule of {@link ListPaths}
   */
  private List<Criteria> withFilters(
      final List<Criteria> conditions,
      final Collection<SearchQuery> searchQueries) {

    listPaths.checkFilters(searchQueries);
    return SearchCriteriaHelper.withFilters(conditions, searchQueries);

  }

}
