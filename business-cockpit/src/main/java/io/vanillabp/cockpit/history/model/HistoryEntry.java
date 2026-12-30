package io.vanillabp.cockpit.history.model;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.workflowlist.model.Workflow;

/**
 * One entry of the history of a user task or a case: who did what and when. An entry is written
 * once and never changed. It is deleted together with its user task or case, see
 * {@code HistoryService.deleteFor}.
 * <p>
 * The note texts and the texts of a workflow module are personal data. {@link #toString()} leaves
 * them out, so an entry which ends up in a log line gives nothing away.
 */
@Document(collection = HistoryEntry.COLLECTION_NAME)
public class HistoryEntry {

  /** The name of the MongoDB collection of the history. A released changeset reads it. */
  public static final String COLLECTION_NAME = "history";

  /** The value of {@link #getEntity()} for an entry about a user task. */
  public static final String USER_TASK = UserTask.COLLECTION_NAME;

  /** The value of {@link #getEntity()} for an entry about a case. */
  public static final String WORKFLOW = Workflow.COLLECTION_NAME;

  @Id
  private String id;

  private String entity;

  private String entityId;

  private String workflowId;

  /** Rounded down to milliseconds by MongoDB, for somebody who reads the collection by hand. */
  private OffsetDateTime at;

  /** The same time in microseconds since 1970. The history is sorted by it. */
  private long atMicros;

  private OffsetDateTime recordedAt;

  private HistoryActor by;

  private WhatHappened what;

  private List<HistoryChange> changes;

  private Map<String, String> texts;

  /**
   * Creates an empty entry. Spring Data calls it when it reads a document.
   */
  public HistoryEntry() {
  }

  private HistoryEntry(
      final String entity,
      final String entityId,
      final String workflowId,
      final HistoryActor by,
      final WhatHappened what,
      final OffsetDateTime at,
      final List<HistoryChange> changes) {

    this.entity = entity;
    this.entityId = entityId;
    this.workflowId = workflowId;
    this.by = by;
    this.what = what;
    this.recordedAt = OffsetDateTime.now();
    // a report without a time cannot say where it belongs, so it goes where it was recorded
    this.at = at == null ? recordedAt : at;
    this.atMicros = ChronoUnit.MICROS.between(Instant.EPOCH, this.at.toInstant());
    this.changes = (changes == null) || changes.isEmpty() ? null : List.copyOf(changes);

  }

  /**
   * An entry about a user task.
   *
   * @param userTaskId The id of the user task
   * @param workflowId The id of its case, which the history of the case is read by
   * @param by Who did it
   * @param what What happened
   * @param at When it happened
   * @param changes What it changed
   * @return The entry, not stored yet
   */
  public static HistoryEntry ofUserTask(
      final String userTaskId,
      final String workflowId,
      final HistoryActor by,
      final WhatHappened what,
      final OffsetDateTime at,
      final List<HistoryChange> changes) {

    return new HistoryEntry(USER_TASK, userTaskId, workflowId, by, what, at, changes);

  }

  /**
   * An entry about a case.
   *
   * @param workflowId The id of the case
   * @param by Who did it
   * @param what What happened
   * @param at When it happened
   * @param changes What it changed
   * @return The entry, not stored yet
   */
  public static HistoryEntry ofWorkflow(
      final String workflowId,
      final HistoryActor by,
      final WhatHappened what,
      final OffsetDateTime at,
      final List<HistoryChange> changes) {

    return new HistoryEntry(WORKFLOW, workflowId, workflowId, by, what, at, changes);

  }

  /**
   * An entry a workflow module added itself.
   * <p>
   * Its id is made of the one the module gave it, so the same entry sent twice has the same id and
   * is stored once. The id of the module is part of it, because two modules may count their entries
   * the same way.
   *
   * @param idWithinTheModule The id the workflow module gave the entry
   * @param userTaskId The user task it is about, or {@code null} for one about the case
   * @param workflowId The id of the case
   * @param by The workflow module, and the user it names
   * @param at When it happened
   * @param texts What happened, as a text per language
   * @return The entry, not stored yet
   */
  public static HistoryEntry addedByAWorkflowModule(
      final String idWithinTheModule,
      final String userTaskId,
      final String workflowId,
      final HistoryActor by,
      final OffsetDateTime at,
      final Map<String, String> texts) {

    final var what = WhatHappened.ADDED_BY_THE_WORKFLOW_MODULE;
    final var entry = userTaskId == null
        ? ofWorkflow(workflowId, by, what, at, List.of())
        : ofUserTask(userTaskId, workflowId, by, what, at, List.of());
    entry.id = by.id()
        + "/"
        + idWithinTheModule;
    entry.texts = Map.copyOf(texts);
    return entry;

  }

  /**
   * The id of the entry. MongoDB gives it. Only an entry of a workflow module brings its own.
   *
   * @return The id, or {@code null} for an entry not stored yet
   */
  public String getId() {
    return id;
  }

  /**
   * Whether the entry is about a user task or a case.
   *
   * @return {@link #USER_TASK} or {@link #WORKFLOW}
   */
  public String getEntity() {
    return entity;
  }

  /**
   * The user task or the case the entry is about.
   *
   * @return The id
   */
  public String getEntityId() {
    return entityId;
  }

  /**
   * The case the entry belongs to, also for an entry about a user task.
   *
   * @return The id of the case, or {@code null} for a user task which names none
   */
  public String getWorkflowId() {
    return workflowId;
  }

  /**
   * When it happened, exact to the microsecond. For a report of a workflow module that is the time
   * the report names.
   * <p>
   * MongoDB keeps a date in milliseconds, and a method which reports a change and adds an entry does
   * both in less than one. So the exact time is stored as a number of its own, and the entries of
   * every kind are sorted by it.
   *
   * @return The moment in UTC
   */
  public OffsetDateTime getAt() {
    return Instant.EPOCH.plus(atMicros, ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
  }

  /**
   * When the cockpit wrote the entry, by its own clock. It is later than {@link #getAt()} for a
   * report which had to wait.
   *
   * @return The moment
   */
  public OffsetDateTime getRecordedAt() {
    return recordedAt;
  }

  /**
   * Who did it.
   *
   * @return A user, a workflow module or the cockpit itself
   */
  public HistoryActor getBy() {
    return by;
  }

  /**
   * What happened.
   *
   * @return The kind of entry
   */
  public WhatHappened getWhat() {
    return what;
  }

  /**
   * What changed, field by field.
   *
   * @return The changes, empty where the entry names none
   */
  public List<HistoryChange> getChanges() {
    return changes == null ? List.of() : changes;
  }

  /**
   * What a workflow module says about its own entry, as a text per language.
   *
   * @return The texts, or {@code null} for every other entry
   */
  public Map<String, String> getTexts() {
    return texts;
  }

  /** Names the entry without any text of it. */
  @Override
  public String toString() {

    return "HistoryEntry["
        + what
        + " of "
        + entity
        + " '"
        + entityId
        + "']";

  }

}
