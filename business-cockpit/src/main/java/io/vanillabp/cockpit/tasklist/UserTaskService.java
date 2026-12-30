package io.vanillabp.cockpit.tasklist;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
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
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.ArrayOperators;
import org.springframework.data.mongodb.core.aggregation.ComparisonOperators;
import org.springframework.data.mongodb.core.aggregation.ConditionalOperators;
import org.springframework.data.mongodb.core.messaging.Message;
import org.springframework.data.mongodb.core.messaging.Subscription;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.changestream.ChangeStreamDocument;

import io.vanillabp.cockpit.bpms.OrderOfReports;
import io.vanillabp.cockpit.bpms.OutcomeOfStoring;
import io.vanillabp.cockpit.bpms.SuspensionOfARecord;
import io.vanillabp.cockpit.bpms.SuspensionRule;
import io.vanillabp.cockpit.bpms.WhatAnEndReports;
import io.vanillabp.cockpit.bpms.WhoSeesAUserTask;
import io.vanillabp.cockpit.config.startup.CockpitConfiguration;
import io.vanillabp.cockpit.config.startup.MapKeyDotReplacement;
import io.vanillabp.cockpit.config.startup.SortIndexLimit;
import io.vanillabp.cockpit.history.HistoryService;
import io.vanillabp.cockpit.history.RecordedFields;
import io.vanillabp.cockpit.history.model.HistoryActor;
import io.vanillabp.cockpit.history.model.HistoryChange;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.history.model.WhatHappened;
import io.vanillabp.cockpit.mongo.OptimisticLockingUtils;
import io.vanillabp.cockpit.mongo.WriteConflictException;
import io.vanillabp.cockpit.mongo.changestreams.ChangeStreamUtils;
import io.vanillabp.cockpit.mongo.changestreams.LatestChange;
import io.vanillabp.cockpit.mongo.changestreams.LostSight;
import io.vanillabp.cockpit.mongo.updateinfo.UpdateInformationAware;
import io.vanillabp.cockpit.support.security.BcUnauthorizedException;
import io.vanillabp.cockpit.support.security.usercontext.UserContext;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility.TaskFacts;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.tasklist.model.UserTaskEndReason;
import io.vanillabp.cockpit.tasklist.model.UserTaskRepository;
import io.vanillabp.cockpit.users.model.Person;
import io.vanillabp.cockpit.util.ListPaths;
import io.vanillabp.cockpit.util.NotesOfTheCockpit;
import io.vanillabp.cockpit.util.SearchCriteriaHelper;
import io.vanillabp.cockpit.util.SearchQuery;
import io.vanillabp.cockpit.util.SortIndexes;
import io.vanillabp.cockpit.util.kwic.KwicResult;
import io.vanillabp.cockpit.util.kwic.KwicService;
import io.vanillabp.cockpit.workflowlist.model.Workflow;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

/**
 * Reads and changes the user tasks the cockpit stores. It has two kinds of callers: the GUI API,
 * where every call names a {@link UserTaskVisibility} which decides what the caller may reach, and
 * the reports of the workflow modules, which belong to no user.
 * <p>
 * It also watches the collection for changes and turns every change into a
 * {@link UserTaskChangedNotification} for the open browsers.
 */
@Service
@Slf4j
public class UserTaskService {

  /**
   * The prefix of the name of every sort index of the user tasks.
   * <p>
   * Released database changesets read this value. Changing it changes what they do on a new
   * database, without a line of them changing, so it stays as it is. {@code NamesTheReleasedChangesetsReadTest}
   * fails when it changes.
   */
  public static final String INDEX_CUSTOM_SORT_PREFIX = SortIndexes.INDEX_PREFIX;
  /** The field of the due date, which the list is sorted by first by default. */
  public static final String PROPERTY_DUEDATE = "dueDate";
  /** The field of the start of a task, which the list is sorted by second by default. */
  public static final String PROPERTY_CREATEDAT = "createdAt";
  /** The field of the id, which the list is sorted by last by default. */
  public static final String PROPERTY_ID = "id";
  /** The field which says who read a task and when, see {@link #recordWhoReadIt}. */
  public static final String FIELD_READ_BY = "readBy";

  /** Which tasks a list holds, depending on whether they ended and on their follow-up date. */
  public static enum RetrieveItemsMode {
    /** Every task, ended or not. */
    All,
    /** Open tasks without a follow-up date, or with one which is due. */
    OpenTasksWithoutFollowUp,
    /**
     * Every task which has not ended, with or without a follow-up date. It is what a list shows
     * when the request names no mode.
     */
    OpenTasksWithFollowUp,
    /** Open tasks with a follow-up date which is not due yet. */
    OpenTaskOnlyFollowUp,
    /** Only the tasks which have ended. */
    ClosedTasksOnly
  }

  private static final List<Sort.Order> DEFAULT_ORDER_ASC = List.of(
      Order.asc(PROPERTY_DUEDATE),
      Order.asc(PROPERTY_CREATEDAT),
      Order.asc(PROPERTY_ID)
  );
  private static final List<Sort.Order> DEFAULT_ORDER_DESC = List.of(
      Order.desc(PROPERTY_DUEDATE),
      Order.desc(PROPERTY_CREATEDAT),
      Order.desc(PROPERTY_ID)
  );

  /**
   * The top-level fields a list of user tasks may be sorted and filtered by: every field of
   * {@code UserTask} in the GUI API which is stored under the same name. Keys of the business data
   * are allowed as well, see {@link ListPaths}.
   */
  public static final Set<String> FIELDS_OF_THE_LIST = Set.of(
      "id", "version", "initiator", "createdAt", "updatedAt", "endedAt", "workflowModuleId",
      "comment", "bpmnProcessId", "bpmnProcessVersion", "workflowTitle", "workflowId",
      "businessId", "title", "bpmnTaskId", "taskDefinition", "taskDefinitionTitle", "uiUriType",
      "assignee", "candidateUsers", "candidateGroups", PROPERTY_DUEDATE, "followUpDate",
      "detailsFulltextSearch", "endReason", "note", "suspendedAt", "suspendedBy");

  /**
   * The fields of {@link #FIELDS_OF_THE_LIST} which hold a list. A sort names at most one of them,
   * see {@link SortIndexes}.
   */
  public static final Set<String> LIST_FIELDS_OF_THE_LIST = Set.of("candidateUsers", "candidateGroups");

  @Autowired
  private ApplicationEventPublisher applicationEventPublisher;

  @Autowired
  private ChangeStreamUtils changeStreamUtils;

  @Autowired
  private UserTaskRepository userTasks;

  @Autowired
  private KwicService kwicService;

  @Autowired
  private MongoTemplate mongoTemplate;

  @Autowired
  private UserContext currentUserContext;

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
  public UserTaskService() {

  }

  /**
   * The initiator recorded for a change the Business Cockpit itself caused. It is the user who
   * is logged in, or {@link UpdateInformationAware#COCKPIT_USER} where there is none, a job of
   * the cockpit for example. It is kept apart from
   * {@link UpdateInformationAware#SYSTEM_USER}, which marks a change the workflow system
   * reported.
   * <p>
   * The initiator is the only record of who caused the latest change. {@code updatedBy} is audit
   * information, and {@code UpdateInformationEventListener} overwrites it on every save. The
   * notification poller reads the initiator to skip a notification a user triggered themselves,
   * so every change made in the cockpit has to keep it up to date.
   */
  private String cockpitInitiator() {

    final String userLoggedIn;
    try {
      userLoggedIn = currentUserContext.getUserLoggedIn();
    } catch (BcUnauthorizedException e) {
      return UpdateInformationAware.COCKPIT_USER;
    }
    return userLoggedIn == null
        ? UpdateInformationAware.COCKPIT_USER
        : userLoggedIn;

  }

  /**
   * Runs a change of the GUI API which reads tasks, changes them and saves them whole. A report
   * of a workflow module can be stored between the read and the save. Then the save fails the
   * version check, and the change is run again on what is stored now. Without that, the user
   * would get an error, although nothing is wrong with the change. The same holds if both are
   * written at the same moment and the transaction of the change meets the one of the report.
   */
  private <R> R againIfAReportCameInBetween(
      final Supplier<R> readChangeAndSave) {

    return history.againOnAWriteConflict(
        () -> OptimisticLockingUtils.doWithRetries(readChangeAndSave));

  }

  /**
   * Changes a user task the way a cockpit action does, and saves it together with its entry in the
   * history. The acting user is recorded as initiator.
   */
  private UserTask changeInitiatedByCockpit(
      final UserTask userTask,
      final WhatHappened what,
      final Consumer<UserTask> change) {

    return changeAllInitiatedByCockpit(List.of(userTask), what, change).getFirst();

  }

  /** @see #changeInitiatedByCockpit(UserTask, WhatHappened, Consumer) */
  private List<UserTask> changeAllInitiatedByCockpit(
      final List<UserTask> toBeChanged,
      final WhatHappened what,
      final Consumer<UserTask> change) {

    final var initiator = cockpitInitiator();
    final var entries = new LinkedList<HistoryEntry>();
    toBeChanged.forEach(userTask -> {
      final var before = RecordedFields.of(userTask);
      change.accept(userTask);
      userTask.setInitiator(initiator);
      final var changes = before.changesUntil(RecordedFields.of(userTask), what);
      // an action which left the task as it was is nothing to remember
      if (!changes.isEmpty()) {
        entries.add(entryOfAUser(userTask, initiator, what, changes));
      }
    });
    return history.writeWithItsEntries(
        () -> toBeChanged.size() == 1
            ? List.of(userTasks.save(toBeChanged.getFirst()))
            : userTasks.saveAll(toBeChanged),
        saved -> entries);

  }

  private static HistoryEntry entryOfAUser(
      final UserTask userTask,
      final String initiator,
      final WhatHappened what,
      final List<HistoryChange> changes) {

    return HistoryEntry.ofUserTask(
        userTask.getId(), userTask.getWorkflowId(), HistoryActor
            .inTheCockpit(initiator),
        what, OffsetDateTime.now(), changes);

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
        UserTask.COLLECTION_NAME, listPaths, LIST_FIELDS_OF_THE_LIST, SortIndexLimit.configuredIn(
            environment), CockpitConfiguration.MONGODB_SORT_INDEXES_PER_COLLECTION, mongoTemplate, log);
    sortIndexes.learnExistingIndexes();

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
        UserTask.class,
        this::publishUserTaskChange);

  }

  /**
   * What a change to a user task becomes: one notification per change event.
   * <p>
   * Nothing is caught here. A failure is reported by {@code ChangeStreamUtils}, which knows the
   * collection, the document and the operation, and the stream resumes there as well. Catching it
   * twice used to mean two log lines, neither of which said which change was lost.
   */
  private void publishUserTaskChange(
      final Message<ChangeStreamDocument<Document>, UserTask> message) {

    // having read a task is no change of the task for anybody else
    if (UserTaskChangedNotification.changesOnlyWhoReadTheTask(message)) {
      return;
    }
    applicationEventPublisher.publishEvent(
        UserTaskChangedNotification.build(message));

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
   * One user task by its id, with nobody asked whether the caller may see it. This is the way in
   * for what the BPMS reports, which knows the ids it sent and belongs to no user. Everything
   * answering a person goes through the overload taking a {@link UserTaskVisibility}.
   *
   * @param userTaskId The id of the task
   * @return The task, or {@code null} if there is none of that id
   */
  public UserTask getUserTask(
      final String userTaskId) {

    return userTasks
        .findById(userTaskId)
        .orElse(null);

  }

  /**
   * The task of that id which the given visibility lets through, or {@code null} when there is
   * none. The visibility sits in the query and is not a filter running afterwards, which is what
   * makes the check impossible to skip. Holding an id is not enough: a caller has to name a view
   * the task belongs to.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskId The id of the task
   * @return The task, or {@code null}
   */
  public UserTask getUserTask(
      final UserTaskVisibility visibility,
      final String userTaskId) {

    return mongoTemplate.findOne(
        new Query(buildUserTasksCriteria(
            visibility,
            null,
            RetrieveItemsMode.All,
            List.of(Criteria.where("id").is(userTaskId)))),
        UserTask.class);

  }

  /**
   * The tasks of those ids which the given visibility lets through. The ones it does not are left
   * out silently, the same way a list leaves them out.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskIds The ids of the tasks
   * @return The tasks found
   */
  public List<UserTask> getUserTasks(
      final UserTaskVisibility visibility,
      final Collection<String> userTaskIds) {

    return mongoTemplate.find(
        new Query(buildUserTasksCriteria(
            visibility,
            null,
            RetrieveItemsMode.All,
            List.of(Criteria.where("id").in(userTaskIds)))),
        UserTask.class);

  }

  /**
   * Writes whether a user has read these tasks, as one atomic update of the field {@code readBy}.
   * <p>
   * Having read a task belongs to that user alone. It says nothing about the task to anybody
   * else, so it is no change of the task: {@code initiator}, {@code updatedAt} and
   * {@code updatedBy} stay as they are, and the update streams get no event for it, see
   * {@link UserTaskChangedNotification#changesOnlyWhoReadTheTask(Message)}. An open page of
   * somebody else then does not say that the reader changed the task. Before, the read was saved
   * with the whole task, and opening a task looked like a change by the person who opened it.
   * See decision 102 in the repository's DECISIONS.md.
   * <p>
   * The update raises {@code version} like the note does. A report which read the task before
   * then fails the version check, or its save would bring the old {@code readBy} back.
   *
   * @param userTaskIds The ids of the tasks
   * @param userId The id of the user
   * @param read Whether the user has read the tasks now, or has to see them as new again
   */
  private void recordWhoReadIt(
      final Collection<String> userTaskIds,
      final String userId,
      final boolean read) {

    final var everybodyElseWhoReadIt = new Document("$filter", new Document()
        .append("input", new Document("$ifNull", List.of("$"
            + FIELD_READ_BY, List.of())))
        .append("as", "entry")
        .append("cond", new Document("$ne", List.of("$$entry.userId", userId))));
    final Object readBy = read
        ? new Document("$concatArrays", List.of(
            everybodyElseWhoReadIt,
            List.of(new Document("userId", userId).append("timestamp", new Date()))))
        : everybodyElseWhoReadIt;
    mongoTemplate
        .getCollection(UserTask.COLLECTION_NAME)
        .updateMany(
            Filters.in("_id", userTaskIds),
            List.of(new Document("$set", new Document()
                .append(FIELD_READ_BY, readBy)
                // a mark of an earlier change is not about this one, see LostSight
                .append(LostSight.FIELD, null)
                .append("version", new Document("$add", List.of("$version", 1))))));

  }

  /**
   * Records that a user has read a task.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskId The id of the task
   * @param userId The id of the user who read it
   * @return The task as it is stored now, or {@code null} if the caller may not reach it
   */
  public UserTask markAsRead(
      final UserTaskVisibility visibility,
      final String userTaskId,
      final String userId) {

    if (getUserTask(visibility, userTaskId) == null) {
      return null;
    }
    recordWhoReadIt(List.of(userTaskId), userId, true);
    return getUserTask(userTaskId);

  }

  /**
   * Records that a user has read several tasks. Tasks the caller may not reach are left out.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskIds The ids of the tasks
   * @param userId The id of the user who read them
   * @return The tasks as they are stored now
   */
  public List<UserTask> markAsRead(
      final UserTaskVisibility visibility,
      final Collection<String> userTaskIds,
      final String userId) {

    final var found = getUserTasks(visibility, userTaskIds);
    if (found.isEmpty()) {
      return found;
    }
    recordWhoReadIt(found.stream().map(UserTask::getId).toList(), userId, true);
    return getUserTasks(visibility, userTaskIds);

  }

  /**
   * Forgets that a user has read a task, so it shows as new to them again.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskId The id of the task
   * @param userId The id of the user
   * @return The task as it is stored now, or {@code null} if the caller may not reach it
   */
  public UserTask markAsUnread(
      final UserTaskVisibility visibility,
      final String userTaskId,
      final String userId) {

    if (getUserTask(visibility, userTaskId) == null) {
      return null;
    }
    recordWhoReadIt(List.of(userTaskId), userId, false);
    return getUserTask(userTaskId);

  }

  /**
   * Forgets that a user has read several tasks. Tasks the caller may not reach are left out.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskIds The ids of the tasks
   * @param userId The id of the user
   * @return The tasks as they are stored now
   */
  public List<UserTask> markAsUnread(
      final UserTaskVisibility visibility,
      final Collection<String> userTaskIds,
      final String userId) {

    final var found = getUserTasks(visibility, userTaskIds);
    if (found.isEmpty()) {
      return found;
    }
    recordWhoReadIt(found.stream().map(UserTask::getId).toList(), userId, false);
    return getUserTasks(visibility, userTaskIds);

  }

  /**
   * Adds a person to the candidate users of a task. Assigning in the cockpit makes the person a
   * candidate, not the assignee; {@link #claimTask(UserTaskVisibility, String, Person)} sets the
   * assignee. The name stays as it is, because it is the name of the operation in the GUI API and
   * applications derived from the cockpit call it.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskId The id of the task
   * @param person The person to add
   * @return The task as it is stored now, or {@code null} if the caller may not reach it
   * @throws UserTaskAlreadyCompletedException if the task has ended. Nothing is written then.
   * @throws UserTaskSuspendedException if the task is suspended and has not ended. Nothing is
   *         written then.
   */
  public UserTask assignTask(
      final UserTaskVisibility visibility,
      final String userTaskId,
      final Person person) {

    return againIfAReportCameInBetween(() -> {
      final var userTask = getUserTask(visibility, userTaskId);
      if (userTask == null) {
        return null;
      }
      refuseIfEnded(userTask);
      refuseIfSuspended(userTask);
      return changeInitiatedByCockpit(
          userTask, WhatHappened.ASSIGNED, task -> task.addCandidatePerson(person));
    });

  }

  /**
   * Adds a person to the candidate users of several tasks, the same way as for one task: the
   * person becomes a candidate, not the assignee. Tasks the caller may not reach are left out.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskIds The ids of the tasks
   * @param person The person to add
   * @return The tasks as they are stored now
   * @throws UserTaskAlreadyCompletedException if one of the tasks the caller may reach has ended.
   *         None of the tasks is changed then.
   * @throws UserTaskSuspendedException if one of the tasks the caller may reach is suspended and
   *         none of them has ended. None of the tasks is changed then.
   */
  public List<UserTask> assignTask(
      final UserTaskVisibility visibility,
      final Collection<String> userTaskIds,
      final Person person) {

    return againIfAReportCameInBetween(() -> {
      final var found = getUserTasks(visibility, userTaskIds);
      found.forEach(this::refuseIfEnded);
      found.forEach(this::refuseIfSuspended);
      return changeAllInitiatedByCockpit(
          found, WhatHappened.ASSIGNED, task -> task.addCandidatePerson(person));
    });

  }

  /**
   * Removes a person from the candidate users of a task.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskId The id of the task
   * @param personId The id of the person to remove
   * @return The task as it is stored now, or {@code null} if the caller may not reach it
   * @throws UserTaskAlreadyCompletedException if the task has ended. Nothing is written then.
   * @throws UserTaskSuspendedException if the task is suspended and has not ended. Nothing is
   *         written then.
   */
  public UserTask unassignTask(
      final UserTaskVisibility visibility,
      final String userTaskId,
      final String personId) {

    return againIfAReportCameInBetween(() -> {
      final var userTask = getUserTask(visibility, userTaskId);
      if (userTask == null) {
        return null;
      }
      refuseIfEnded(userTask);
      refuseIfSuspended(userTask);
      return changeInitiatedByCockpit(
          userTask, WhatHappened.UNASSIGNED, task -> task.removeCandidatePerson(personId));
    });

  }

  /**
   * Removes a person from the candidate users of several tasks. Tasks the caller may not reach
   * are left out.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskIds The ids of the tasks
   * @param personId The id of the person to remove
   * @return The tasks as they are stored now
   * @throws UserTaskAlreadyCompletedException if one of the tasks the caller may reach has ended.
   *         None of the tasks is changed then.
   * @throws UserTaskSuspendedException if one of the tasks the caller may reach is suspended and
   *         none of them has ended. None of the tasks is changed then.
   */
  public List<UserTask> unassignTask(
      final UserTaskVisibility visibility,
      final Collection<String> userTaskIds,
      final String personId) {

    return againIfAReportCameInBetween(() -> {
      final var found = getUserTasks(visibility, userTaskIds);
      found.forEach(this::refuseIfEnded);
      found.forEach(this::refuseIfSuspended);
      return changeAllInitiatedByCockpit(
          found, WhatHappened.UNASSIGNED, task -> task.removeCandidatePerson(personId));
    });

  }

  /**
   * Sets or clears the follow-up date of a task. Seconds and smaller parts of the date are cut
   * off.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskId The id of the task
   * @param followUpDate The new follow-up date, or {@code null} to clear it
   * @return The task as it is stored now, or {@code null} if the caller may not reach it
   * @throws UserTaskAlreadyCompletedException if the task has ended already
   */
  public UserTask setFollowUpDate(
      final UserTaskVisibility visibility,
      final String userTaskId,
      final OffsetDateTime followUpDate) {

    final var normalizedFollowUpDate = followUpDate == null
        ? null
        : followUpDate.withSecond(0).withNano(0);

    return againIfAReportCameInBetween(() -> {
      final var userTask = getUserTask(visibility, userTaskId);
      if (userTask == null) {
        return null;
      }
      refuseIfEnded(userTask);
      return changeInitiatedByCockpit(
          userTask, WhatHappened.FOLLOW_UP_DATE_SET, task -> task.setFollowUpDate(normalizedFollowUpDate));
    });

  }

  /**
   * Makes a person the assignee of a task. Nothing is written if they are the assignee already.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskId The id of the task
   * @param person The person who takes the task
   * @return The task as it is stored now, or {@code null} if the caller may not reach it
   * @throws UserTaskAlreadyCompletedException if the task has ended. Nothing is written then.
   * @throws UserTaskSuspendedException if the task is suspended and has not ended. Nothing is
   *         written then.
   */
  public UserTask claimTask(
      final UserTaskVisibility visibility,
      final String userTaskId,
      final Person person) {

    return againIfAReportCameInBetween(() -> {
      final var userTask = getUserTask(visibility, userTaskId);
      if (userTask == null) {
        return null;
      }
      refuseIfEnded(userTask);
      refuseIfSuspended(userTask);
      if ((userTask.getAssignee() == null) || !userTask.getAssignee().getId().equals(person.getId())) {
        return changeInitiatedByCockpit(
            userTask, WhatHappened.CLAIMED, task -> task.setAssignee(person));
      }
      return userTask;
    });

  }

  /**
   * Makes a person the assignee of several tasks. Tasks the caller may not reach are left out.
   *
   * @param visibility Which tasks the caller may reach
   * @param userTaskIds The ids of the tasks
   * @param person The person who takes the tasks
   * @return The tasks as they are stored now
   * @throws UserTaskAlreadyCompletedException if one of the tasks the caller may reach has ended.
   *         None of the tasks is changed then.
   * @throws UserTaskSuspendedException if one of the tasks the caller may reach is suspended and
   *         none of them has ended. None of the tasks is changed then.
   */
  public List<UserTask> claimTask(
      final UserTaskVisibility visibility,
      final Collection<String> userTaskIds,
      final Person person) {

    return againIfAReportCameInBetween(() -> {
      final var found = getUserTasks(visibility, userTaskIds);
      found.forEach(this::refuseIfEnded);
      found.forEach(this::refuseIfSuspended);
      return changeAllInitiatedByCockpit(
          found, WhatHappened.CLAIMED, task -> task.setAssignee(person));
    });

  }

  /**
   * Giving a task back is the one change which can take the task out of the very view it was
   * made from. A list of what is mine holds nothing of mine any more once I let go. So the
   * visibility decides whether the change may happen, and what comes back afterwards is read
   * without it. Answering {@code null} would tell the caller their own action failed.
   *
   * @param visibility Which tasks the caller may reach
   * @param currentUser The id of the user who gives the task back, recorded as the one who
   *        changed it
   * @param userTaskId The id of the task
   * @param personId The id of the assignee. The task is only given back if this is its assignee.
   *        A task without an assignee stays as it is, and that is no mistake.
   * @return The task as it is stored now, or {@code null} if the caller may not reach it
   * @throws UserTaskAlreadyCompletedException if the task has ended. Nothing is written then.
   * @throws UserTaskSuspendedException if the task is suspended and has not ended. Nothing is
   *         written then.
   * @throws UserTaskClaimedByAnotherUserException if another person is the assignee of the task,
   *         and the task has neither ended nor is suspended. Nothing is written then.
   */
  public UserTask unclaimTask(
      final UserTaskVisibility visibility,
      final String currentUser,
      final String userTaskId,
      final String personId) {

    final var userTask = getUserTask(visibility, userTaskId);
    if (userTask == null) {
      return null;
    }
    refuseIfEnded(userTask);
    refuseIfSuspended(userTask);
    refuseIfClaimedByAnotherUser(userTask, personId);

    final var givenBack = giveBack(
        Criteria.where("id").is(userTaskId), personId, currentUser, false, losesSightByGivingBack(userTask));

    final var stored = getUserTask(userTaskId);
    // the task ended, was suspended or somebody else claimed it, between the read above and
    // this write
    if (givenBack.isEmpty() && (stored != null)) {
      refuseIfEnded(stored);
      refuseIfSuspended(stored);
      refuseIfClaimedByAnotherUser(stored, personId);
    }
    return stored;

  }

  /**
   * Gives several tasks back, the same way as for one task. Tasks the caller may not reach are
   * left out.
   *
   * @param visibility Which tasks the caller may reach
   * @param currentUser The id of the user who gives the tasks back, recorded as the one who
   *        changed them
   * @param userTaskIds The ids of the tasks
   * @param personId The id of the assignee. A task is only given back if this is its assignee.
   * @return The tasks the caller may reach, as they are stored now
   * @throws UserTaskAlreadyCompletedException if one of the tasks the caller may reach has ended.
   *         None of the tasks is changed then.
   * @throws UserTaskSuspendedException if one of the tasks the caller may reach is suspended and
   *         none of them has ended. None of the tasks is changed then.
   * @throws UserTaskClaimedByAnotherUserException if another person is the assignee of one of the
   *         tasks the caller may reach and none of them has ended or is suspended. None of the
   *         tasks is changed then.
   */
  public List<UserTask> unclaimTask(
      final UserTaskVisibility visibility,
      final String currentUser,
      final Collection<String> userTaskIds,
      final String personId) {

    final var found = getUserTasks(visibility, userTaskIds);
    found.forEach(this::refuseIfEnded);
    found.forEach(this::refuseIfSuspended);
    found.forEach(userTask -> refuseIfClaimedByAnotherUser(userTask, personId));
    final var unclaimable = found
        .stream()
        .map(UserTask::getId)
        .toList();
    if (unclaimable.isEmpty()) {
      return List.of();
    }

    giveBack(
        Criteria.where("id").in(unclaimable), personId, currentUser, true, found
            .stream()
            .anyMatch(UserTaskService::losesSightByGivingBack));

    final var findQuery = new Query();
    findQuery.addCriteria(Criteria.where("id").in(unclaimable));

    return mongoTemplate.find(findQuery, UserTask.class);

  }

  /**
   * Sets the note of a task, or clears it where the text is empty. Everybody who may reach the
   * task may change its note. The note is written by an update of its own, see
   * {@link NotesOfTheCockpit}.
   *
   * @param visibility Which tasks the caller may reach
   * @param currentUser The id of the user who writes the note
   * @param userTaskId The id of the task
   * @param text The text of the note, or {@code null}
   * @return The task as it is stored now, or {@code null} if the caller may not reach it
   * @throws UserTaskAlreadyCompletedException if the task has ended. Nothing is written then.
   */
  public UserTask setNote(
      final UserTaskVisibility visibility,
      final String currentUser,
      final String userTaskId,
      final String text) {

    final var userTask = getUserTask(visibility, userTaskId);
    if (userTask == null) {
      return null;
    }
    refuseIfEnded(userTask);

    // a note is a change made in the cockpit, so it records who made it, like every other one
    final var initiator = initiatorFor(currentUser);
    final var query = new Query(Criteria.where("id").is(userTaskId)).addCriteria(NotesOfTheCockpit.notEnded());
    query.fields().include(NotesOfTheCockpit.FIELD, "workflowId");
    final var before = history.againOnAWriteConflict(() -> history.writeWithItsEntries(
        // answers the task as it was before the update, and with it the old note
        () -> mongoTemplate.findAndModify(
            query,
            LatestChange.recordIn(NotesOfTheCockpit.setTo(text, currentUser).set("initiator", initiator), initiator),
            FindAndModifyOptions.options().returnNew(false),
            UserTask.class),
        old -> old == null ? List.of() : entriesOfANote(List.of(old), initiator, text)));
    // the task ended between the read above and this write
    if (before == null) {
      throw new UserTaskAlreadyCompletedException(userTaskId);
    }

    return getUserTask(userTaskId);

  }

  /**
   * Sets the same note on several tasks, the same way as for one task. Tasks the caller may not
   * reach are left out.
   *
   * @param visibility Which tasks the caller may reach
   * @param currentUser The id of the user who writes the note
   * @param userTaskIds The ids of the tasks
   * @param text The text of the note, or {@code null}
   * @throws UserTaskAlreadyCompletedException if one of the tasks the caller may reach has ended.
   *         None of the tasks is changed then.
   */
  public void setNote(
      final UserTaskVisibility visibility,
      final String currentUser,
      final Collection<String> userTaskIds,
      final String text) {

    final var found = getUserTasks(visibility, userTaskIds);
    found.forEach(this::refuseIfEnded);
    if (found.isEmpty()) {
      return;
    }

    final var initiator = initiatorFor(currentUser);
    final var ids = found.stream().map(UserTask::getId).toList();
    history.againOnAWriteConflict(() -> history.writeWithItsEntries(
        () -> {
          final var query = new Query(Criteria.where("id").in(ids)).addCriteria(NotesOfTheCockpit.notEnded());
          query.fields().include(NotesOfTheCockpit.FIELD, "workflowId");
          final var before = mongoTemplate.find(query, UserTask.class);
          mongoTemplate.updateMulti(
              new Query(Criteria.where("id").in(ids)).addCriteria(NotesOfTheCockpit.notEnded()),
              LatestChange.recordIn(NotesOfTheCockpit.setTo(text, currentUser).set("initiator", initiator), initiator),
              UserTask.class);
          return before;
        },
        before -> entriesOfANote(before, initiator, text)));

  }

  /** One entry per task whose note changed, so the history of each task is complete on its own. */
  private static List<HistoryEntry> entriesOfANote(
      final List<UserTask> before,
      final String initiator,
      final String text) {

    return before
        .stream()
        .filter(userTask -> NotesOfTheCockpit.changes(userTask.getNote(), text))
        .map(userTask -> entryOfAUser(
            userTask, initiator, WhatHappened.NOTE_SET, NotesOfTheCockpit.change(userTask.getNote(), text)))
        .toList();

  }

  /**
   * An ended task is documentation of how it was completed. Who worked on it, who was proposed
   * and when it was due stay as they were at the end. Only the read marker of a user may still
   * change, because it changes nothing but how the list shows the row.
   *
   * @param userTask The task as it is stored
   * @throws UserTaskAlreadyCompletedException if the task has ended
   */
  private void refuseIfEnded(
      final UserTask userTask) {

    if (userTask.getEndedAt() != null) {
      throw new UserTaskAlreadyCompletedException(userTask.getId());
    }

  }

  /**
   * Nobody may work on a task whose process instance is suspended: taking it, giving it back,
   * proposing it to somebody and taking a candidate off it wait until it is activated again. The
   * follow-up date, the note and the read marker still change, because they help the users to
   * organize their work and do not move the task on.
   *
   * @param userTask The task as it is stored
   * @throws UserTaskSuspendedException if the task is suspended
   */
  private void refuseIfSuspended(
      final UserTask userTask) {

    if (userTask.getSuspendedAt() != null) {
      throw new UserTaskSuspendedException(userTask.getId());
    }

  }

  /**
   * Only the assignee can give a task back. A task without an assignee passes: giving it back
   * changes nothing, and the caller gets what they asked for.
   *
   * @param userTask The task as it is stored
   * @param personId The id of the person who gives the task back
   * @throws UserTaskClaimedByAnotherUserException if another person is the assignee
   */
  private void refuseIfClaimedByAnotherUser(
      final UserTask userTask,
      final String personId) {

    if ((userTask.getAssignee() != null) && !userTask.getAssignee().getId().equals(personId)) {
      throw new UserTaskClaimedByAnotherUserException(userTask.getId());
    }

  }

  /**
   * Removes the assignee from the tasks which the given criteria selects, where the person is
   * still their assignee and the tasks are neither ended nor suspended.
   * <p>
   * The task stores whether it addresses nobody, because the lists ask for that value (see
   * {@link UserTask#isDangling()}). A task without a candidate addresses nobody once it has no
   * assignee, and every user has to see it again. So the update writes that value as well. A report
   * can change the candidates between the read of the caller and this write, so the database
   * decides at the time of the write: one update for the tasks with a candidate, one for those
   * without. A task matches one of the two, and once it is given back it matches neither.
   *
   * <p>
   * The update sends no task, so it says itself whether somebody lost the sight of one, see
   * {@link LostSight}. A task which addresses nobody afterwards is open to everybody.
   *
   * @param takesTheSightAway Whether the person sees one of the tasks only as its assignee, as the
   *        caller read them right before
   * @return the tasks which were given back, with their ids and the ids of their cases
   */
  private List<UserTask> giveBack(
      final Criteria whichTasks,
      final String personId,
      final String currentUser,
      final boolean severalTasks,
      final boolean takesTheSightAway) {

    return history.againOnAWriteConflict(() -> history.writeWithItsEntries(
        () -> {
          // read together with the write, so the history names exactly the tasks which are given back
          final var query = whatCanBeGivenBack(whichTasks, personId);
          query.fields().include("workflowId");
          final var toBeGivenBack = mongoTemplate.find(query, UserTask.class);
          final var written = giveBackInTwoUpdates(
              whichTasks, personId, currentUser, severalTasks, takesTheSightAway);
          return written == 0 ? List.<UserTask>of() : toBeGivenBack;
        },
        givenBack -> givenBack
            .stream()
            .map(userTask -> entryOfAUser(
                userTask, initiatorFor(currentUser), WhatHappened.UNCLAIMED, List
                    .of(HistoryChange.ofValue("assignee", personId, null))))
            .toList()));

  }

  private long giveBackInTwoUpdates(
      final Criteria whichTasks,
      final String personId,
      final String currentUser,
      final boolean severalTasks,
      final boolean takesTheSightAway) {

    final var addressedToSomebody = whatCanBeGivenBack(whichTasks, personId)
        .addCriteria(new Criteria().orOperator(aCandidate()));
    final var addressedToNobody = whatCanBeGivenBack(whichTasks, personId)
        .addCriteria(new Criteria().norOperator(aCandidate()));
    // each statement records the change itself, see EveryUpdateOfATaskOrACaseSaysWhoMadeItTest
    if (severalTasks) {
      return mongoTemplate.updateMulti(
          addressedToSomebody,
          markIf(takesTheSightAway,
              LatestChange.recordIn(unsetAssignee(currentUser).set("dangling", false), initiatorFor(currentUser))),
          UserTask.class).getMatchedCount() + mongoTemplate
              .updateMulti(
                  addressedToNobody,
                  LatestChange.recordIn(unsetAssignee(currentUser).set("dangling", true), initiatorFor(currentUser)),
                  UserTask.class)
              .getMatchedCount();
    }
    return mongoTemplate.updateFirst(
        addressedToSomebody,
        markIf(takesTheSightAway,
            LatestChange.recordIn(unsetAssignee(currentUser).set("dangling", false), initiatorFor(currentUser))),
        UserTask.class).getMatchedCount() + mongoTemplate
            .updateFirst(
                addressedToNobody,
                LatestChange.recordIn(unsetAssignee(currentUser).set("dangling", true), initiatorFor(currentUser)),
                UserTask.class)
            .getMatchedCount();

  }

  private static Update markIf(
      final boolean somebodyLosesTheSight,
      final Update update) {

    return somebodyLosesTheSight
        ? LostSight.markIn(update)
        : update;

  }

  /** Whether the assignee sees the task for no other reason the task names. */
  private static boolean losesSightByGivingBack(
      final UserTask userTask) {

    final var asStored = TaskFacts.of(userTask);
    final var givenBack = new TaskFacts(
        asStored.id(), null, asStored.candidateUsers(), asStored.candidateGroups(), asStored
            .excludedCandidateUsers(), asStored.admittedUsers(), false, asStored.workflowModuleId(), asStored
                .initiator());
    return asStored.somebodyLosesSightBy(givenBack);

  }

  private static Query whatCanBeGivenBack(
      final Criteria whichTasks,
      final String personId) {

    final var query = new Query(whichTasks);
    query.addCriteria(Criteria.where("assignee.id").is(personId));
    // a task which ends or is suspended between the read of the caller and this write stays as
    // it is
    query.addCriteria(Criteria.where("endedAt").exists(false));
    query.addCriteria(Criteria.where("suspendedAt").is(null));
    return query;

  }

  /** A task has a candidate user or a candidate group, so it addresses somebody. */
  private static Criteria[] aCandidate() {

    return new Criteria[]{
        Criteria.where("candidateUsers.0").exists(true), Criteria.where("candidateGroups.0").exists(true)
    };

  }

  private Update unsetAssignee(
      final String currentUser) {

    final var update = new Update();
    update.unset("assignee");
    // a report which read the task before this update has to fail the version check, or its
    // save brings the assignee back. MongoTemplate raises the version of an update it is given
    // with the entity class as well, but only then. Saying it here keeps it raised however the
    // update is sent, the same way NotesOfTheCockpit does it for the note
    update.inc("version", 1);
    update.set("updatedAt", OffsetDateTime.now());
    update.set("updatedBy", currentUser == null ? UpdateInformationAware.SYSTEM_USER : currentUser);
    update.set("initiator", initiatorFor(currentUser));
    return update;

  }

  /**
   * The initiator a change sent as an update records: the user who made it, or the cockpit itself
   * where no user is known.
   */
  private static String initiatorFor(
      final String currentUser) {

    return currentUser == null
        ? UpdateInformationAware.COCKPIT_USER
        : currentUser;

  }

  private record UserTaskListOrder(List<Order> order, String indexName, List<String> toBeIndexed) {
  }

  private UserTaskListOrder getUserTaskListOrder(
      final String _sort,
      final boolean sortAscending) {

    sortIndexes.checkSort(_sort);
    final var sort = _sort == null
        ? PROPERTY_DUEDATE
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

    return new UserTaskListOrder(order, sort, indexProps);

  }

  /**
   * One page of the user task list.
   *
   * @param visibility Which tasks the caller may reach
   * @param pageNumber The number of the page, starting at 0
   * @param pageSize How many tasks a page holds
   * @param initialTimestamp When the user started to page through the list. A task which ended
   *        after this time still counts as open, so the pages stay the same while the user pages.
   *        {@code null} takes only the tasks which have not ended as open, which the indexes of
   *        the visibility answer best.
   * @param workflowModuleIds Only the tasks of these workflow modules, or {@code null} or none for
   *        the tasks of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param sort The paths to sort by, separated by commas, or {@code null} for the due date
   * @param sortAscending Whether to sort in ascending order
   * @param mode Which tasks the list holds
   * @return The page
   */
  public Page<UserTask> getUserTasks(
      final UserTaskVisibility visibility,
      final int pageNumber,
      final int pageSize,
      final OffsetDateTime initialTimestamp,
      final Collection<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final String sort,
      final boolean sortAscending,
      final RetrieveItemsMode mode) {

    return retrieveUserTasks(
        visibility,
        pageNumber,
        pageSize,
        initialTimestamp,
        searchQueries,
        sort,
        sortAscending,
        SearchCriteriaHelper.onlyTheWorkflowModules(workflowModuleIds),
        mode);

  }

  /**
   * One page of the user task list, with conditions of the caller's own on top. The sort index
   * is created first if it is missing.
   *
   * @param visibility Which tasks the caller may reach
   * @param pageNumber The number of the page, starting at 0
   * @param pageSize How many tasks a page holds
   * @param initialTimestamp When the user started to page through the list. A task which ended
   *        after this time still counts as open. {@code null} takes only the tasks which have not
   *        ended as open.
   * @param searchQueries The filters of the list, or {@code null}
   * @param sort The paths to sort by, separated by commas, or {@code null} for the due date
   * @param sortAscending Whether to sort in ascending order
   * @param predefinedCriterias More conditions a task has to meet, or {@code null}
   * @param mode Which tasks the list holds
   * @return The page
   */
  protected Page<UserTask> retrieveUserTasks(
      final UserTaskVisibility visibility,
      final int pageNumber,
      final int pageSize,
      final OffsetDateTime initialTimestamp,
      final Collection<SearchQuery> searchQueries,
      final String sort,
      final boolean sortAscending,
      final List<Criteria> predefinedCriterias,
      final RetrieveItemsMode mode) {

    final var orderBySort = getUserTaskListOrder(sort, sortAscending);
    final var pageRequest = PageRequest
        .ofSize(pageSize)
        .withPage(pageNumber)
        .withSort(Sort.by(orderBySort.order()));

    // build query
    final var query = new Query();
    query.addCriteria(
        buildUserTasksCriteria(
            visibility,
            initialTimestamp,
            mode,
            withFilters(predefinedCriterias, searchQueries)));

    // build index before retrieving data if necessary
    sortIndexes.ensureIndex(orderBySort.indexName(), orderBySort.toBeIndexed());

    final var numberOfUserTasksFound = mongoTemplate
        .count(Query.of(query).limit(-1).skip(-1), UserTask.class);
    final var userTasksFound = mongoTemplate
        .find(query.with(pageRequest), UserTask.class);

    return PageableExecutionUtils.getPage(
        userTasksFound,
        pageRequest,
        () -> numberOfUserTasksFound);

  }

  /**
   * The number of user tasks of a list, with the same conditions as
   * {@link #getUserTasks(UserTaskVisibility, int, int, OffsetDateTime, Collection, Collection, String, boolean, RetrieveItemsMode)}.
   * Nothing is sorted and no task is read, so no sort index is needed either.
   *
   * @param visibility Which tasks the caller may reach
   * @param initialTimestamp When the user started to page through the list. A task which ended
   *        after this time still counts as open. {@code null} counts only the tasks which have
   *        not ended, which the indexes of the visibility answer best.
   * @param workflowModuleIds Only the tasks of these workflow modules, or {@code null} or none for
   *        the tasks of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param mode Which tasks the list holds
   * @return The number of tasks the list holds
   */
  public long countUserTasks(
      final UserTaskVisibility visibility,
      final OffsetDateTime initialTimestamp,
      final Collection<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final RetrieveItemsMode mode) {

    final var query = new Query();
    query.addCriteria(buildUserTasksCriteria(
        visibility, initialTimestamp, mode, withFilters(
            SearchCriteriaHelper.onlyTheWorkflowModules(workflowModuleIds), searchQueries)));
    return mongoTemplate.count(query, UserTask.class);

  }

  /**
   * Suggestions for a search field of the user task list: the words in a field which contain
   * the text typed so far. Only open tasks are searched. Nothing is suggested for less than three
   * letters.
   *
   * @param visibility Which tasks the caller may reach
   * @param initialTimestamp When the user started to page through the list, or {@code null}
   * @param workflowModuleIds Only the tasks of these workflow modules, or {@code null} or none for
   *        the tasks of every workflow module
   * @param searchQueries The filters the user set in the list, or {@code null}
   * @param path The field to look for words in
   * @param query The text typed so far
   * @return The words found most often, at most 21, the most frequent first
   */
  public List<KwicResult> kwic(
      final UserTaskVisibility visibility,
      final OffsetDateTime initialTimestamp,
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
    final var match = buildUserTasksCriteria(
        visibility,
        initialTimestamp,
        RetrieveItemsMode.OpenTasksWithFollowUp,
        searchCriteria);

    return kwicService.getKwicAggregatedResults(UserTask.class, match, searchQueries, path, query);
  }

  /**
   * The user tasks of one workflow, for the first page of a list.
   *
   * @param workflowId The id of the workflow
   * @param mode Which tasks of the workflow to return, or {@code null} for
   *        {@link RetrieveItemsMode#OpenTasksWithFollowUp}
   * @param limitListAccordingToCurrentUsersPermissions Whether to show only what the user may
   *        work on, see {@link UserTaskVisibility#everythingTheUserMayWorkOn(String, Collection)}
   * @param currentUser The id of the user
   * @param currentUserGroups The groups of the user
   * @param size How many tasks to return at most
   * @param sort The paths to sort by, separated by commas, or {@code null} for the due date
   * @param sortAscending Whether to sort in ascending order
   * @return The tasks
   */
  public List<UserTask> getUserTasksOfWorkflow(
      final String workflowId,
      final RetrieveItemsMode mode,
      final boolean limitListAccordingToCurrentUsersPermissions,
      final String currentUser,
      final Collection<String> currentUserGroups,
      final int size,
      final String sort,
      final boolean sortAscending) {

    return retrieveUserTasks(
        limitListAccordingToCurrentUsersPermissions
            ? UserTaskVisibility.everythingTheUserMayWorkOn(currentUser, currentUserGroups)
            : UserTaskVisibility.everyUserTask(),
        0,
        size,
        OffsetDateTime.now(),
        null,
        sort,
        sortAscending,
        List.of(Criteria.where("workflowId").is(workflowId)),
        mode != null ? mode : RetrieveItemsMode.OpenTasksWithFollowUp
    ).getContent();

  }

  /**
   * The ids of the user tasks of one workflow the given visibility lets through, ended or not.
   *
   * @param visibility Which tasks the caller may reach
   * @param workflowId The id of the workflow
   * @return The ids
   */
  public List<String> getIdsOfUserTasksOfWorkflow(
      final UserTaskVisibility visibility,
      final String workflowId) {

    final var query = new Query(buildUserTasksCriteria(
        visibility, null, RetrieveItemsMode.All, List.of(Criteria.where("workflowId").is(workflowId))));
    query.fields().include("_id");
    return mongoTemplate
        .find(query, UserTask.class)
        .stream()
        .map(UserTask::getId)
        .toList();

  }

  /**
   * The first tasks of the list again, for a browser which already shows some of them. The
   * query reads only the ids. The tasks the browser does not know yet are then loaded
   * completely.
   *
   * @param visibility Which tasks the caller may reach
   * @param size How many tasks to return at most
   * @param knownUserTasksIds The ids of the tasks the browser shows already
   * @param initialTimestamp When the user started to page through the list, or {@code null}
   * @param workflowModuleIds Only the tasks of these workflow modules, or {@code null} or none for
   *        the tasks of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param sort The paths to sort by, separated by commas, or {@code null} for the due date
   * @param sortAscending Whether to sort in ascending order
   * @param mode Which tasks the list holds, or {@code null} for
   *        {@link RetrieveItemsMode#OpenTasksWithFollowUp}
   * @return The tasks as one page, with the number of all tasks of the list
   */
  public Page<UserTask> getUserTasksUpdated(
      final UserTaskVisibility visibility,
      final int size,
      final Collection<String> knownUserTasksIds,
      final OffsetDateTime initialTimestamp,
      final Collection<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final String sort,
      final boolean sortAscending,
      final RetrieveItemsMode mode) {

    final var orderBySort = getUserTaskListOrder(sort, sortAscending);
    final var pageRequest = PageRequest
        .ofSize(size)
        .withPage(0)
        .withSort(Sort.by(orderBySort.order()));

    final var effectiveMode = mode != null ? mode : RetrieveItemsMode.OpenTasksWithFollowUp;

    final var query = new Query();
    query.fields().include("_id");
    query.addCriteria(
        buildUserTasksCriteria(
            visibility,
            initialTimestamp,
            effectiveMode,
            withFilters(SearchCriteriaHelper.onlyTheWorkflowModules(workflowModuleIds), searchQueries)));
    final var numberOfUserTasks = mongoTemplate
        .count(Query.of(query).limit(-1).skip(-1), UserTask.class);

    // the query only fetches ids; tasks the client does not know yet are loaded completely
    final var result = mongoTemplate
        .find(query.with(pageRequest), UserTask.class)
        .stream()
        .map(task -> knownUserTasksIds.contains(task.getId())
            ? Optional.of(task)
            : userTasks.findById(task.getId()))
        .filter(Optional::isPresent)
        .map(Optional::get)
        .toList();

    return new PageImpl<>(
        result, Pageable
            .ofSize(result.isEmpty() ? 1 : result.size())
            .withPage(0), numberOfUserTasks);

  }

  /**
   * Stores what a workflow module reports about a user task it has just created.
   * <p>
   * If the cockpit already holds the task, the creation stores nothing but its start. A creation
   * is the oldest report there is, so later reports have said everything else again. Storing it
   * would throw away what the cockpit itself knows about the task: who took it over, who read
   * it, and that it has ended. The start is stored if it is earlier than the stored one. A
   * change which created the task set the stored start to the time of that change.
   * <p>
   * There is one exception. If the cockpit learned about the task from its end alone, it has
   * been waiting for exactly this report. The task then takes everything the creation reports,
   * except who sees the task if the end said that. A task which names nobody takes who sees it
   * from the creation as well. That happens if the report which created the task did not say
   * who sees it ({@link WhoSeesAUserTask}).
   *
   * @param userTaskId The task the report is about
   * @param eventTimestamp When the workflow module created the task, by its own clock
   * @param asReported The task as the report describes it
   * @return Whether the cockpit is up to date about the task, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportCreatedUserTask(
      final String userTaskId,
      final OffsetDateTime eventTimestamp,
      final Supplier<UserTask> asReported) {

    return againOnAWriteConflict(
        userTaskId, () -> takeCreatedUserTask(userTaskId, eventTimestamp, asReported));

  }

  private OutcomeOfStoring takeCreatedUserTask(
      final String userTaskId,
      final OffsetDateTime eventTimestamp,
      final Supplier<UserTask> asReported) {

    final var stored = getUserTask(userTaskId);
    if (stored == null) {
      return storeReportedUserTask(asReported.get(), WhatHappened.CREATED, eventTimestamp);
    }
    final var before = RecordedFields.of(stored);

    if (!stored.isKnownFromItsEndAlone()) {
      // the change which created the task said who sees it, unless it named nobody
      final var tookWhoSeesTheTask = WhoSeesAUserTask.takeFromALateCreation(stored, asReported);
      // a creation's timestamp is the moment the task began. A change which arrived first
      // and created the task gave it the time of that change as its start instead
      final var tookTheStart = OrderOfReports.isEarlierThanTheStoredStart(
          eventTimestamp, stored.getCreatedAt());
      if (tookTheStart) {
        stored.setCreatedAt(eventTimestamp);
      }
      if (tookWhoSeesTheTask || tookTheStart) {
        return save(stored, entryOfAReport(
            stored, asReported.get().getInitiator(), WhatHappened.CREATED, eventTimestamp, before));
      }
      reportChangesNothing(userTaskId, "creation", eventTimestamp, stored);
      return OutcomeOfStoring.upToDate();
    }

    // the creation's own start replaces the start the end gave the task. If the end
    // reported a start, both are the same. If not, the end used its own time
    final var task = asReported.get();
    final var initiatorOfTheCreation = task.getInitiator();
    // the end is the younger report of the two and stays untouched, as does everything the
    // cockpit itself has recorded about the task since the end arrived
    task.setVersion(stored.getVersion());
    task.replaces(stored);
    task.setEndedAt(stored.getEndedAt());
    task.setEndReason(stored.getEndReason());
    task.setComment(stored.getComment());
    task.setInitiator(stored.getInitiator());
    task.setReadBy(stored.getReadBy());
    task.setNote(stored.getNote());
    task.setLatestEventAt(stored.getLatestEventAt());
    // this report fills in what the end could not say about the task. Where the end did say
    // something, the end is younger and wins. One rule decides both cases
    task.setDetails(
        WhatAnEndReports.whatToStore(stored.getDetails(), task.getDetails()));
    task.setDetailsFulltextSearch(
        WhatAnEndReports.whatToStore(stored.getDetailsFulltextSearch(), task.getDetailsFulltextSearch()));
    // the end created the task, so who sees it is what the end said, where it said anything
    WhoSeesAUserTask.keepWhatTheEndSaid(stored, task);
    // the cockpit reported this task when the end arrived, so its own clock reading stands
    task.setReportedAt(stored.getReportedAt());
    // the candidates this report brings along become known to the cockpit now
    task.stampCandidatesSince(OffsetDateTime.now());
    return save(task, entryOfAReport(
        task, initiatorOfTheCreation, WhatHappened.CREATED, eventTimestamp, before));

  }

  /**
   * Stores what a workflow module reports about a change of a user task.
   * <p>
   * A change of a task the cockpit holds keeps who sees the task. Only a change which creates the
   * task says who sees it, or a change of a task which names nobody ({@link WhoSeesAUserTask}).
   *
   * @param userTaskId The task the report is about
   * @param eventTimestamp When the change happened, by the workflow module's clock
   * @param asReported The task as the report describes it, for a task the cockpit does not hold
   * @param ontoStored Lays the report onto the task the cockpit holds
   * @return Whether the cockpit is up to date about the task, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportChangedUserTask(
      final String userTaskId,
      final OffsetDateTime eventTimestamp,
      final Supplier<UserTask> asReported,
      final Consumer<UserTask> ontoStored) {

    return againOnAWriteConflict(
        userTaskId, () -> takeChangedUserTask(userTaskId, eventTimestamp, asReported, ontoStored));

  }

  private OutcomeOfStoring takeChangedUserTask(
      final String userTaskId,
      final OffsetDateTime eventTimestamp,
      final Supplier<UserTask> asReported,
      final Consumer<UserTask> ontoStored) {

    final var stored = getUserTask(userTaskId);
    // reporting a change of a task the cockpit never saw creates it, so a cockpit added to a
    // running system does not stay blind to the tasks that existed before
    if (stored == null) {
      return storeReportedUserTask(asReported.get(), WhatHappened.CHANGED, eventTimestamp);
    }

    if (OrderOfReports.isOlderThanWhatIsStored(eventTimestamp, stored.getLatestEventAt())) {
      reportChangesNothing(userTaskId, "change", eventTimestamp, stored);
      return OutcomeOfStoring.upToDate();
    }

    // a change never reopens a task: an end is mapped onto neither 'endedAt' nor 'endReason'.
    // And it never changes who sees the task
    final var before = RecordedFields.of(stored);
    WhoSeesAUserTask.keepWhoSeesTheStoredTask(stored, "change", ontoStored);
    stored.setLatestEventAt(eventTimestamp);
    return save(stored, entryOfAReport(
        stored, stored.getInitiator(), WhatHappened.CHANGED, eventTimestamp, before));

  }

  /**
   * Stores that a user task has ended, completed or cancelled.
   * <p>
   * An end of a task the cockpit does not hold creates the task, ended. The creation may still
   * be waiting in the outbox of the workflow module. Dropping the end would leave the cockpit
   * showing that task as open for good once the creation arrives.
   * <p>
   * An end is recorded even where the cockpit holds something younger, because nothing which
   * comes after it undoes it. Whatever such an end reports besides the end itself is older than
   * what is stored, and it is left out.
   * <p>
   * An end of a task the cockpit holds keeps who sees the task. Only an end which creates the task
   * says who sees it, or an end of a task which names nobody ({@link WhoSeesAUserTask}).
   *
   * @param userTaskId The task the report is about
   * @param eventTimestamp When the task ended, by the workflow module's clock
   * @param endReason Whether the task was completed or cancelled
   * @param reportedStart When the task was created, as the end reports it, or {@code null}
   *        where it does not. Read only where the end creates the task
   * @param ontoStored Lays the report onto the task the cockpit holds, or onto an empty one
   * @return Whether the cockpit is up to date about the task, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportEndedUserTask(
      final String userTaskId,
      final OffsetDateTime eventTimestamp,
      final UserTaskEndReason endReason,
      final OffsetDateTime reportedStart,
      final Consumer<UserTask> ontoStored) {

    return againOnAWriteConflict(
        userTaskId, () -> takeEndedUserTask(userTaskId, eventTimestamp, endReason, reportedStart, ontoStored));

  }

  private OutcomeOfStoring takeEndedUserTask(
      final String userTaskId,
      final OffsetDateTime eventTimestamp,
      final UserTaskEndReason endReason,
      final OffsetDateTime reportedStart,
      final Consumer<UserTask> ontoStored) {

    final var stored = getUserTask(userTaskId);
    if (stored == null) {
      final var task = new UserTask();
      task.setId(userTaskId);
      ontoStored.accept(task);
      // the user interface needs a start for every task. Where the end does not say when
      // the task began, the end is the earliest moment the cockpit knows of
      task.setCreatedAt(reportedStart != null ? reportedStart : eventTimestamp);
      task.setKnownFromItsEndAlone(true);
      endUserTask(task, eventTimestamp, endReason);
      return storeReportedUserTask(task, WhatHappened.ENDED, eventTimestamp);
    }

    if (stored.getEndedAt() != null) {
      reportChangesNothing(userTaskId, "end", eventTimestamp, stored);
      return OutcomeOfStoring.upToDate();
    }

    final var before = RecordedFields.of(stored);
    if (!OrderOfReports.isOlderThanWhatIsStored(eventTimestamp, stored.getLatestEventAt())) {
      WhoSeesAUserTask.keepWhoSeesTheStoredTask(stored, "end", ontoStored);
      stored.setLatestEventAt(eventTimestamp);
    }
    endUserTask(stored, eventTimestamp, endReason);
    // what is older than the stored task is left out above, and the history names who ended the
    // task all the same
    final var theEndAlone = new UserTask();
    ontoStored.accept(theEndAlone);
    return save(stored, entryOfAReport(
        stored, theEndAlone.getInitiator(), WhatHappened.ENDED, eventTimestamp, before));

  }

  /**
   * Stores that the process instance of a user task was suspended. The task stays in every list
   * and carries the moment of the suspension in {@code suspendedAt}, see
   * {@link SuspensionOfARecord} for the rules.
   * <p>
   * A suspension of a task the cockpit does not hold is left out. The report names nothing but the
   * moment and a person, so it cannot create the task. The creation brings the task, and the next
   * report about the suspension marks it.
   *
   * @param userTaskId The task the report is about
   * @param eventTimestamp When the process instance was suspended, by the workflow module's clock
   * @param suspendedBy Who suspended the process instance, or {@code null} where nobody is named
   * @return Whether the cockpit is up to date about the task, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportSuspendedUserTask(
      final String userTaskId,
      final OffsetDateTime eventTimestamp,
      final String suspendedBy) {

    return againOnAWriteConflict(userTaskId, () -> reportSuspension(
        userTaskId, "suspension", WhatHappened.SUSPENDED, eventTimestamp, suspendedBy, SuspensionOfARecord::suspend));

  }

  /**
   * Stores that the process instance of a user task was activated again after a suspension. It is
   * the counterpart of {@link #reportSuspendedUserTask(String, OffsetDateTime, String)}.
   *
   * @param userTaskId The task the report is about
   * @param eventTimestamp When the process instance was activated, by the workflow module's clock
   * @param suspendedBy Who activated the process instance, or {@code null} where nobody is named
   * @return Whether the cockpit is up to date about the task, and if not, whether the same
   *         report can go through when it comes again
   */
  public OutcomeOfStoring reportActivatedUserTask(
      final String userTaskId,
      final OffsetDateTime eventTimestamp,
      final String suspendedBy) {

    return againOnAWriteConflict(userTaskId, () -> reportSuspension(
        userTaskId, "activation", WhatHappened.ACTIVATED, eventTimestamp, suspendedBy, SuspensionOfARecord::activate));

  }

  private OutcomeOfStoring reportSuspension(
      final String userTaskId,
      final String kindOfReport,
      final WhatHappened what,
      final OffsetDateTime eventTimestamp,
      final String suspendedBy,
      final SuspensionRule<UserTask> rule) {

    final var stored = getUserTask(userTaskId);
    if (stored == null) {
      log.info(
          "Leaving out the reported {} of user task '{}' at {}: the cockpit does not know the task. "
              + "Its creation brings it, and the next report about its suspension marks it.",
          kindOfReport,
          userTaskId,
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
          "Keeping user task '{}' as it is: the reported {} happened at {}, and what is stored is about {}",
          userTaskId,
          kindOfReport,
          eventTimestamp,
          "a younger suspension or activation");
    }
    return OutcomeOfStoring.upToDate();

  }

  private static void endUserTask(
      final UserTask userTask,
      final OffsetDateTime timestamp,
      final UserTaskEndReason endReason) {

    userTask.setEndedAt(timestamp);
    userTask.setEndReason(endReason);

  }

  /**
   * Says that a report was read and stored nothing. It belongs in the log, because it explains
   * a change a workflow module sent and nobody finds in the cockpit.
   */
  private void reportChangesNothing(
      final String userTaskId,
      final String kindOfReport,
      final OffsetDateTime eventTimestamp,
      final UserTask stored) {

    log.info(
        "Keeping user task '{}' as it is: the reported {} happened at {}, and what is stored is about {}",
        userTaskId,
        kindOfReport,
        eventTimestamp,
        stored.getEndedAt() != null
            ? "the end of the task"
            : stored.getLatestEventAt());

  }

  /**
   * The task list is sorted by the due date. A task without one needs a value which sorts behind
   * every real date, not an empty field. MongoDB sorts an empty field to the front of an
   * ascending list. That would put the tasks without a date ahead of the ones which are almost
   * late.
   * <p>
   * Every report the cockpit stores passes here, so no stored task is left without this value.
   * This holds for a change of a task whose due date the process removed. It also holds for an
   * end, which keeps the date because it does not report one. The value is internal, and the GUI
   * mapper turns it back into an empty date.
   */
  private static void keepSortableByDueDate(
      final UserTask userTask) {

    if (userTask.getDueDate() == null) {
      userTask.setDueDate(OffsetDateTime.MAX);
    }

  }

  /** A user task the cockpit stores for the first time. */
  private OutcomeOfStoring storeReportedUserTask(
      final UserTask userTask,
      final WhatHappened what,
      final OffsetDateTime eventTimestamp) {

    // the cockpit's own clock: 'createdAt' is the reporting system's timestamp and may lag
    // behind (or run ahead of) this one, which would break delta-scanning for notifications
    final var reportedAt = OffsetDateTime.now();
    userTask.setReportedAt(reportedAt);
    // the candidates a report brings along are known as of now
    userTask.stampCandidatesSince(reportedAt);
    userTask.setLatestEventAt(eventTimestamp);

    return save(userTask, entryOfAReport(
        userTask, userTask.getInitiator(), what, eventTimestamp, RecordedFields.of((UserTask) null)));

  }

  /**
   * The entry a report leaves in the history of its task.
   *
   * @param before The fields of the task before the report
   * @return The entry, or none for a change which changed nothing the history records
   */
  private static List<HistoryEntry> entryOfAReport(
      final UserTask userTask,
      final String initiator,
      final WhatHappened what,
      final OffsetDateTime eventTimestamp,
      final RecordedFields before) {

    final var changes = before.changesUntil(RecordedFields.of(userTask), what);
    if ((what == WhatHappened.CHANGED) && changes.isEmpty()) {
      return List.of();
    }
    return List.of(HistoryEntry.ofUserTask(
        userTask.getId(), userTask.getWorkflowId(), HistoryActor
            .workflowModule(userTask.getWorkflowModuleId(), initiator),
        what, eventTimestamp, changes));

  }

  /**
   * Stores a report, and stores it again if its transaction met another writer of the same task.
   * The report is weighed anew each time, against what is stored by then.
   */
  private OutcomeOfStoring againOnAWriteConflict(
      final String userTaskId,
      final Supplier<OutcomeOfStoring> report) {

    try {
      return history.againOnAWriteConflict(report);
    } catch (WriteConflictException e) {
      return saveFailed(userTaskId, e);
    }

  }

  private static OutcomeOfStoring saveFailed(
      final String userTaskId,
      final Exception failure) {

    return OutcomeOfStoring.saveFailed("user task '"
        + userTaskId
        + "'", failure);

  }

  private OutcomeOfStoring save(
      final UserTask userTask,
      final List<HistoryEntry> entries) {

    keepSortableByDueDate(userTask);

    try {
      history.writeWithItsEntries(() -> userTasks.save(userTask), saved -> entries);
      return OutcomeOfStoring.upToDate();
    } catch (WriteConflictException e) {
      throw e;
    } catch (Exception e) {
      // not logged here: the way the report came in logs it once, with what it knows of the
      // report besides, and says what happens to it next
      return saveFailed(userTask.getId(), e);
    }

  }

  /**
   * The workflows the given user has visible tasks for, each one once. A workflow here is the
   * workflow module and the BPMN process of a business case, together with a title, and the
   * visibility is the one the user task list uses. The page for configuring notifications reads
   * it to offer an exception per workflow.
   * <p>
   * A task counts for the process of its case, not for the process it sits in. A task of a
   * process the case started by a call activity is a step of that case, so it adds no workflow
   * of its own. The case is the workflow stored under the task's {@code workflowId}, and a task
   * whose workflow the cockpit does not hold counts for its own process. That is the rule of
   * {@link io.vanillabp.cockpit.notification.CaseProcess}, written here as a query.
   * <p>
   * The title is the {@code workflowTitle} of a task which sits in the case's own process. Only
   * where the user sees no such task, it is the title of a task of a called process.
   *
   * @param visibility Which tasks the caller may reach
   * @return One user task per workflow, with only the workflow module, the BPMN process id and
   *         the workflow title set
   */
  public List<UserTask> getVisibleWorkflows(
      final UserTaskVisibility visibility) {

    final var criteria = buildUserTasksCriteria(
        visibility, null, RetrieveItemsMode.All, List.of());

    final var caseModule = ConditionalOperators
        .ifNull(ArrayOperators.ArrayElemAt.arrayOf("theCase.workflowModuleId").elementAt(0))
        .thenValueOf("workflowModuleId");
    final var caseProcess = ConditionalOperators
        .ifNull(ArrayOperators.ArrayElemAt.arrayOf("theCase.bpmnProcessId").elementAt(0))
        .thenValueOf("bpmnProcessId");
    // typed, so that the criteria are mapped the way the list of user tasks maps them. A
    // nested 'id', the one of a candidate group for example, is stored as '_id'
    final var aggregation = Aggregation.newAggregation(
        UserTask.class,
        Aggregation.match(criteria),
        Aggregation.lookup(Workflow.COLLECTION_NAME, "workflowId", "_id", "theCase"),
        Aggregation.addFields()
            .addField("caseModuleId").withValueOf(caseModule)
            .addField("caseBpmnProcessId").withValueOf(caseProcess)
            .build(),
        Aggregation.addFields()
            .addField("sitsInTheCaseProcess")
            .withValueOf(ComparisonOperators.Eq.valueOf("bpmnProcessId").equalTo("caseBpmnProcessId"))
            .build(),
        // a task of the case's own process first, so that its title names the group
        Aggregation.sort(Sort.by(Sort.Direction.DESC, "sitsInTheCaseProcess")),
        Aggregation
            .group("caseModuleId", "caseBpmnProcessId")
            .first("caseModuleId").as("workflowModuleId")
            .first("caseBpmnProcessId").as("bpmnProcessId")
            .first("workflowTitle").as("workflowTitle"));

    return mongoTemplate
        .aggregate(aggregation, UserTask.class)
        .getMappedResults();

  }

  /**
   * The query behind every list and every request naming a single task. The part which honours
   * the user's permissions reads: the task admits the user, or it names them as assignee,
   * candidate user or candidate group, or it addresses nobody, and it does not exclude them. So
   * an exclusion cancels each of the other reasons, while an admission stands next to all of
   * them and is not cancelled. {@link UserTaskVisibility} says why.
   *
   * @param visibility Which tasks the caller may reach
   * @param initialTimestamp When the user started to page through the list. A task which ended
   *        after this time counts as open, so it is in the modes of open tasks and not in
   *        {@link RetrieveItemsMode#ClosedTasksOnly}. {@code null} takes the tasks which have not
   *        ended as open and every ended task as closed.
   * @param mode Which tasks the list holds
   * @param predefinedCriterias More conditions a task has to meet, or {@code null}
   * @return The criteria
   */
  public Criteria buildUserTasksCriteria(
      final UserTaskVisibility visibility,
      final OffsetDateTime initialTimestamp,
      final RetrieveItemsMode mode,
      final List<Criteria> predefinedCriterias) {

    final var includeDanglingTasks = visibility.includeDanglingTasks();
    final var notInAssignees = visibility.notInAssignees();
    final var assignees = visibility.assignees();
    final var candidateUsers = visibility.candidateUsers();
    final var candidateGroups = visibility.candidateGroups();
    final var candidatesToBeExcluded = visibility.excludedCandidates();
    final var admittedUsers = visibility.admittedUsers();

    final var subCriterias = new LinkedList<Criteria>();

    // honour user's permissions

    // a task is visible for one of these reasons, and an exclusion cancels each of them
    final var reasonsAnExclusionCancels = new LinkedList<Criteria>();
    // an admission is the reason no exclusion reaches, so it stands beside the group above
    final var reasonsNoExclusionCancels = new LinkedList<Criteria>();
    // what the task says about keeping somebody out, weighed against the group above only
    final var exclusions = new LinkedList<Criteria>();
    // this one holds whatever the reason is, because it says which view was asked for
    final var restrictionsOnTheAssignee = new LinkedList<Criteria>();

    if ((assignees != null) && !assignees.isEmpty()) {
      if (notInAssignees) {
        final var assigneeMatches = Criteria.where("assignee.id").not().in(assignees);
        restrictionsOnTheAssignee.add(assigneeMatches);
      } else {
        final var assigneeMatches = Criteria.where("assignee.id").in(assignees);
        reasonsAnExclusionCancels.add(assigneeMatches);
      }
    } else if (notInAssignees) {
      final var assigneeMatches = Criteria.where("assignee").exists(false);
      restrictionsOnTheAssignee.add(assigneeMatches);
    }

    if ((candidateUsers != null) && !candidateUsers.isEmpty()) {
      final var candidateUsersMatches = Criteria.where("candidateUsers.id").in(candidateUsers);
      reasonsAnExclusionCancels.add(candidateUsersMatches);
    }
    if ((candidateGroups != null) && !candidateGroups.isEmpty()) {
      final var candidateGroupsMatches = Criteria.where("candidateGroups.id").in(candidateGroups);
      reasonsAnExclusionCancels.add(candidateGroupsMatches);
    }
    if ((admittedUsers != null) && !admittedUsers.isEmpty()) {
      // the workflow module let these users through, whether or not they are candidates
      final var admittedUsersMatches = Criteria.where("admittedUsers.id").in(admittedUsers);
      reasonsNoExclusionCancels.add(admittedUsersMatches);
    }

    if (candidatesToBeExcluded != null && !candidatesToBeExcluded.isEmpty()) {
      final var candidateUserExclusions = Criteria.where("excludedCandidateUsers.id")
          .not().in(candidatesToBeExcluded);
      exclusions.add(candidateUserExclusions);
    }

    if (!restrictionsOnTheAssignee.isEmpty() || !reasonsAnExclusionCancels.isEmpty() || !reasonsNoExclusionCancels
        .isEmpty() || !exclusions.isEmpty()) {
      if (includeDanglingTasks) {
        final var noAssigneeOrNoCandidate = Criteria.where("dangling").is(Boolean.TRUE);
        reasonsAnExclusionCancels.add(noAssigneeOrNoCandidate);
      }
      final var reasonsToBeVisible = new LinkedList<Criteria>();
      if (!reasonsAnExclusionCancels.isEmpty() || !exclusions.isEmpty()) {
        final var whatIsLeftAfterTheExclusions = new LinkedList<Criteria>();
        if (!reasonsAnExclusionCancels.isEmpty()) {
          whatIsLeftAfterTheExclusions.add(
              new Criteria().orOperator(reasonsAnExclusionCancels));
        }
        whatIsLeftAfterTheExclusions.addAll(exclusions);
        reasonsToBeVisible.add(
            whatIsLeftAfterTheExclusions.size() == 1
                ? whatIsLeftAfterTheExclusions.getFirst()
                : new Criteria().andOperator(whatIsLeftAfterTheExclusions));
      }
      reasonsToBeVisible.addAll(reasonsNoExclusionCancels);
      if (!reasonsToBeVisible.isEmpty()) {
        subCriterias.add(
            reasonsToBeVisible.size() == 1
                ? reasonsToBeVisible.getFirst()
                : new Criteria().orOperator(reasonsToBeVisible));
      }
      subCriterias.addAll(restrictionsOnTheAssignee);
    }

    // limit result according to list mode

    // return consistent results across multiple requests of pages
    switch (mode) {
      case All:
        break;
      case OpenTasksWithFollowUp:
      case OpenTasksWithoutFollowUp:
      case OpenTaskOnlyFollowUp:
        if (initialTimestamp == null) {
          subCriterias.add(
              Criteria.where("endedAt").exists(false));
        } else {
          subCriterias.add(new Criteria().orOperator(
              Criteria.where("endedAt").exists(false),
              Criteria.where("endedAt").gte(initialTimestamp)));
        }
        break;
      case ClosedTasksOnly:
        // the counterpart of the open modes: a task which ended after the timestamp is open there
        if (initialTimestamp == null) {
          subCriterias.add(
              Criteria.where("endedAt").exists(true));
        } else {
          subCriterias.add(
              Criteria.where("endedAt").lt(initialTimestamp));
        }
        break;
      default:
        throw new RuntimeException("Unsupported mode '"
            + mode
            + "'! Did you forget to extend this switch instruction?");
    }

    // take followup-date into account
    if (mode == RetrieveItemsMode.OpenTasksWithoutFollowUp) {
      final Criteria notSet = Criteria.where("followUpDate").exists(false);
      final Criteria inPast = Criteria.where("followUpDate").lte(OffsetDateTime.now());
      final Criteria excludeFollowUps = new Criteria().orOperator(notSet, inPast);
      subCriterias.add(excludeFollowUps);
    } else if (mode == RetrieveItemsMode.OpenTaskOnlyFollowUp) {
      subCriterias.add(Criteria.where("followUpDate").gt(OffsetDateTime.now()));
    }

    // limit result according to predefined filters
    if (predefinedCriterias != null) {
      subCriterias.addAll(predefinedCriterias);
    }

    return new Criteria().andOperator(subCriterias);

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
