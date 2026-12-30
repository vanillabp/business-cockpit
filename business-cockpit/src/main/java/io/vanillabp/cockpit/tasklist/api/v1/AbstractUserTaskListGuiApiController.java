package io.vanillabp.cockpit.tasklist.api.v1;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import io.vanillabp.cockpit.exceptions.BcInvalidRequestException;
import io.vanillabp.cockpit.gui.api.v1.Count;
import io.vanillabp.cockpit.gui.api.v1.Counts;
import io.vanillabp.cockpit.gui.api.v1.FollowUpDateRequest;
import io.vanillabp.cockpit.gui.api.v1.History;
import io.vanillabp.cockpit.gui.api.v1.KwicRequest;
import io.vanillabp.cockpit.gui.api.v1.KwicResults;
import io.vanillabp.cockpit.gui.api.v1.NoteRequest;
import io.vanillabp.cockpit.gui.api.v1.OfficialTasklistApi;
import io.vanillabp.cockpit.gui.api.v1.UpdateStreams;
import io.vanillabp.cockpit.gui.api.v1.UserSearchResult;
import io.vanillabp.cockpit.gui.api.v1.UserTask;
import io.vanillabp.cockpit.gui.api.v1.UserTaskCountFilter;
import io.vanillabp.cockpit.gui.api.v1.UserTaskCountsRequest;
import io.vanillabp.cockpit.gui.api.v1.UserTaskIds;
import io.vanillabp.cockpit.gui.api.v1.UserTasks;
import io.vanillabp.cockpit.gui.api.v1.UserTasksNoteRequest;
import io.vanillabp.cockpit.gui.api.v1.UserTasksRequest;
import io.vanillabp.cockpit.gui.api.v1.UserTasksUpdateRequest;
import io.vanillabp.cockpit.history.HistoryService;
import io.vanillabp.cockpit.support.security.usercontext.UserContext;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService;
import io.vanillabp.cockpit.tasklist.UserTaskAlreadyCompletedException;
import io.vanillabp.cockpit.tasklist.UserTaskClaimedByAnotherUserException;
import io.vanillabp.cockpit.tasklist.UserTaskService;
import io.vanillabp.cockpit.tasklist.UserTaskSuspendedException;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility;
import io.vanillabp.cockpit.tasklist.api.UserTaskListView;
import io.vanillabp.cockpit.tasklist.api.UserTaskStreamAudience;
import io.vanillabp.cockpit.users.model.PersonAndGroupApiMapper;
import io.vanillabp.cockpit.users.model.PersonAndGroupMapper;
import io.vanillabp.cockpit.util.CountKeys;
import io.vanillabp.cockpit.util.ListPaging;
import io.vanillabp.cockpit.util.SearchQuery;

/**
 * Turns the tasklist requests of the GUI API into calls of {@link UserTaskService} and maps the
 * result back. What it leaves open is one question, asked once: which user tasks this view lets the
 * person making the request reach.
 *
 * <p>A subclass answers it in {@link #userTasksVisibleTo(UserDetails)} and is then done. The list,
 * the fulltext suggestions, opening one task and every action on one task are answered from that
 * one {@link UserTaskVisibility}, so a task the list would not show cannot be opened, claimed,
 * assigned or marked as read by guessing its id either. All of those answer HTTP 404 in that case,
 * the same answer an id which was never reported gets, so the answer itself tells nobody the task
 * exists.
 *
 * <p>A task which has ended is documentation. Claiming, giving back, assigning and unassigning
 * answer HTTP 409 for it, and so does a list of ids which holds one. Nothing is written then.
 * Marking as read still works, because it only changes how the list shows the row. A task the
 * user may not reach is answered with 404 first, whether it ended or not.
 *
 * <p>Nobody may work on a task whose process instance is suspended. Claiming, giving back,
 * assigning and unassigning answer HTTP 409 for it as well, and so does a list of ids which holds
 * one, after the check for an ended task. Nothing is written then. Setting the follow-up date,
 * writing the note and marking as read still work.
 *
 * <p>Only the assignee can give a task back. Giving back a task which another user claimed answers
 * HTTP 400, for one task and for a list of ids which holds one, and nothing is written. A task
 * which has ended or is suspended answers 409 before that, and one the user may not reach 404
 * before all of them.
 *
 * <p>Every refusal of claiming, giving back, assigning and unassigning carries a plain text body
 * which says why, so a user interface can show it.
 *
 * <p>{@link UserTaskVisibility} names the ready-made views the cockpit ships with. An application
 * which needs another one builds a {@code UserTaskVisibility} of its own rather than overriding the
 * methods below, which is the difference between describing who may see something and rewriting how
 * it is fetched.
 */
public abstract class AbstractUserTaskListGuiApiController implements OfficialTasklistApi, UserTaskListView {

  /** Tells who is logged in. */
  @Autowired
  protected UserContext userContext;

  /** Turns stored tasks into what the GUI API answers, and request values into model values. */
  @Autowired
  protected GuiApiMapper mapper;

  /** Turns persons and groups into what the GUI API answers. */
  @Autowired
  protected PersonAndGroupApiMapper personAndGroupMapper;

  /** Turns users and ids into the persons stored with a task. */
  @Autowired
  protected PersonAndGroupMapper personAndGroupModelMapper;

  /** The directory of the users, for the search for a user to assign. */
  @Autowired
  protected UserDirectoryService userDirectoryService;

  /** Reads and changes the stored tasks. */
  @Autowired
  protected UserTaskService userTaskService;

  /** Learns which tasks a browser shows, so it can tell the browser about their changes. */
  @Autowired
  protected UpdateStreams updateStreams;

  /** Reads the history of the user tasks. */
  @Autowired
  protected HistoryService historyService;

  /** Turns stored entries of the history into what the GUI API answers. */
  @Autowired
  protected io.vanillabp.cockpit.history.api.v1.GuiApiMapper historyMapper;

  /**
   * Used by the subclasses.
   */
  public AbstractUserTaskListGuiApiController() {

  }

  /**
   * The user tasks this view lets the given user reach, which is the only thing a subclass has to
   * decide. It is asked once per request and used for the list as well as for everything naming a
   * single task.
   *
   * <p>It is also asked when the user opens an update stream, so the stream knows what this list may
   * show. That request is not one of this list. So answer from the user alone. If the answer
   * depends on the request, it has to cope with a request which carries none of the values it
   * looks for.
   *
   * @param currentUser The user who makes the request
   * @return The tasks the user may reach in this view
   */
  protected abstract UserTaskVisibility userTasksVisibleTo(
      final UserDetails currentUser);

  @Override
  public UserTaskVisibility viewOf(
      final UserDetails user) {

    return userTasksVisibleTo(user);

  }

  /**
   * Gives a task the value its browser recognizes the row by when the task is taken away.
   */
  private UserTask withItsRowHash(
      final UserTask userTask,
      final UserDetails currentUser) {

    return userTask.rowHash(
        updateStreams.rowHashOf(UserTaskStreamAudience.KIND_OF_ENTITY, currentUser, userTask.getId()));

  }

  private UserTasks withTheirRowHashes(
      final UserTasks userTasks,
      final UserDetails currentUser) {

    // an application may bring a mapper of its own, which answers without entries
    if ((userTasks != null) && (userTasks.getUserTasks() != null)) {
      userTasks.getUserTasks().forEach(userTask -> withItsRowHash(userTask, currentUser));
    }
    return userTasks;

  }

  /**
   * One page of the list. A subclass may override it to read the tasks in another way.
   *
   * @param visibility Which tasks the user may reach
   * @param pageNumber The number of the page, starting at 0
   * @param pageSize How many tasks a page holds
   * @param initialTimestamp When the user started to page through the list, or {@code null} for
   *        the first page, which takes only the tasks which have not ended as open
   * @param workflowModuleIds Only the tasks of these workflow modules, or {@code null} or none for
   *        the tasks of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param sort The paths to sort by, separated by commas, or {@code null}
   * @param sortAscending Whether to sort in ascending order
   * @param mode Which tasks the list holds
   * @return The page
   */
  protected Page<io.vanillabp.cockpit.tasklist.model.UserTask> getUserTasks(
      final UserTaskVisibility visibility,
      final int pageNumber,
      final int pageSize,
      final OffsetDateTime initialTimestamp,
      final List<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final String sort,
      final boolean sortAscending,
      final UserTaskService.RetrieveItemsMode mode) {

    return userTaskService.getUserTasks(
        visibility,
        pageNumber,
        pageSize,
        initialTimestamp,
        workflowModuleIds,
        searchQueries,
        sort,
        sortAscending,
        mode);

  }

  @Override
  public ResponseEntity<UserTasks> getUserTasks(
      final UserTasksRequest userTasksRequest,
      final OffsetDateTime initialTimestamp) {

    final var timestamp = initialTimestamp != null
        ? initialTimestamp
        : OffsetDateTime.now();

    final var currentUser = userContext.getUserLoggedInDetails();

    final var visibility = userTasksVisibleTo(currentUser);
    final var userTasks = getUserTasks(
        visibility,
        ListPaging.pageNumber(userTasksRequest.getPageNumber()),
        ListPaging.pageSize(userTasksRequest.getPageSize()),
        // without a timestamp the list asks for the tasks which have not ended, as the count does.
        // 'now' gives the same tasks with an "or" more, and MongoDB then reads the index entries of
        // every task the user may see, the ended ones included. The answer still carries 'now'. A
        // request which sends it back gets the same tasks, except one which ended in the instant
        // between taking 'now' and reading the tasks
        initialTimestamp,
        userTasksRequest.getWorkflowModuleIds(),
        mapper.toModel(userTasksRequest.getSearchQueries()),
        userTasksRequest.getSort(),
        ListPaging.sortAscending(userTasksRequest.getSortAscending()),
        userTasksRequest.getMode() != null
            ? mapper.toModel(userTasksRequest.getMode())
            : UserTaskService.RetrieveItemsMode.OpenTasksWithFollowUp);

    tellTheUpdateStreamsWhatIsShown(currentUser, visibility, userTasks);

    return ResponseEntity.ok(
        withTheirRowHashes(mapper.toApi(userTasks, timestamp, currentUser.getId()), currentUser));

  }

  /**
   * The number of tasks of one list. A subclass may override it to count in another way, and
   * should then override {@link #getUserTasks(UserTaskVisibility, int, int, OffsetDateTime, List, Collection, String, boolean, UserTaskService.RetrieveItemsMode)}
   * the same way, so the count agrees with the list.
   *
   * @param visibility Which tasks the user may reach
   * @param initialTimestamp When the user started to page through the list, or {@code null} to
   *        count only the tasks which have not ended
   * @param workflowModuleIds Only the tasks of these workflow modules, or {@code null} or none for
   *        the tasks of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param mode Which tasks the list holds
   * @return The number of tasks
   */
  protected long countUserTasks(
      final UserTaskVisibility visibility,
      final OffsetDateTime initialTimestamp,
      final List<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final UserTaskService.RetrieveItemsMode mode) {

    return userTaskService.countUserTasks(
        visibility, initialTimestamp, workflowModuleIds, searchQueries, mode);

  }

  @Override
  public ResponseEntity<Counts> countUserTasks(
      final UserTaskCountsRequest userTaskCountsRequest,
      final OffsetDateTime initialTimestamp) {

    final var filters = userTaskCountsRequest.getFilters();
    CountKeys.checkThatEachKeyIsUsedOnce(filters.stream().map(UserTaskCountFilter::getKey).toList());

    final var visibility = userTasksVisibleTo(userContext.getUserLoggedInDetails());
    final var counts = filters
        .stream()
        .map(filter -> new Count()
            .key(filter.getKey())
            .count(countUserTasks(
                visibility,
                // without a timestamp the count asks for the tasks which have not ended,
                // which MongoDB narrows down in the indexes of the visibility. 'now' gives the
                // same number with an "or" more, and MongoDB then reads the index entries of
                // every task the user may see, the ended ones included
                initialTimestamp,
                filter.getWorkflowModuleIds(),
                mapper.toModel(filter.getSearchQueries()),
                filter.getMode() != null
                    ? mapper.toModel(filter.getMode())
                    : UserTaskService.RetrieveItemsMode.OpenTasksWithFollowUp)))
        .toList();

    return ResponseEntity.ok(new Counts()
        .serverTimestamp(initialTimestamp != null ? initialTimestamp : OffsetDateTime.now())
        .counts(counts));

  }

  /**
   * The first tasks of the list again, for a browser which shows some of them already. A
   * subclass may override it to read the tasks in another way.
   *
   * @param visibility Which tasks the user may reach
   * @param size How many tasks to return at most
   * @param knownUserTasksIds The ids of the tasks the browser shows already
   * @param initialTimestamp When the user started to page through the list, or {@code null} for a
   *        list which has no timestamp yet, which takes only the tasks which have not ended as open
   * @param workflowModuleIds Only the tasks of these workflow modules, or {@code null} or none for
   *        the tasks of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param sort The paths to sort by, separated by commas, or {@code null}
   * @param sortAscending Whether to sort in ascending order
   * @param mode Which tasks the list holds
   * @return The tasks as one page
   */
  protected Page<io.vanillabp.cockpit.tasklist.model.UserTask> getUserTasksUpdated(
      final UserTaskVisibility visibility,
      final int size,
      final Collection<String> knownUserTasksIds,
      final OffsetDateTime initialTimestamp,
      final List<String> workflowModuleIds,
      final Collection<SearchQuery> searchQueries,
      final String sort,
      final boolean sortAscending,
      final UserTaskService.RetrieveItemsMode mode) {

    return userTaskService.getUserTasksUpdated(
        visibility,
        size,
        knownUserTasksIds,
        initialTimestamp,
        workflowModuleIds,
        searchQueries,
        sort,
        sortAscending,
        mode);

  }

  @Override
  public ResponseEntity<UserTasks> getUserTasksUpdate(
      final UserTasksUpdateRequest userTasksUpdateRequest,
      final OffsetDateTime initialTimestamp) {

    final var timestamp = initialTimestamp != null
        ? initialTimestamp
        : OffsetDateTime.now();

    final var currentUser = userContext.getUserLoggedInDetails();

    final var visibility = userTasksVisibleTo(currentUser);
    final var userTasks = getUserTasksUpdated(
        visibility,
        userTasksUpdateRequest.getSize(),
        userTasksUpdateRequest.getKnownUserTasksIds(),
        // the same as for the first page
        initialTimestamp,
        userTasksUpdateRequest.getWorkflowModuleIds(),
        mapper.toModel(userTasksUpdateRequest.getSearchQueries()),
        userTasksUpdateRequest.getSort(),
        ListPaging.sortAscending(userTasksUpdateRequest.getSortAscending()),
        userTasksUpdateRequest.getMode() != null
            ? mapper.toModel(userTasksUpdateRequest.getMode())
            : UserTaskService.RetrieveItemsMode.OpenTasksWithFollowUp);

    tellTheUpdateStreamsWhatIsShown(currentUser, visibility, userTasks);

    return ResponseEntity.ok(
        withTheirRowHashes(mapper.toApi(userTasks, timestamp, currentUser.getId()), currentUser));

  }

  /**
   * The update streams of this person remember which tasks their browser shows now. That is how a
   * stream learns to wake up a list for a task the person may no longer see, see
   * {@link UpdateStreams}.
   */
  private void tellTheUpdateStreamsWhatIsShown(
      final UserDetails currentUser,
      final UserTaskVisibility visibility,
      final Page<io.vanillabp.cockpit.tasklist.model.UserTask> userTasks) {

    updateStreams.listAnswered(
        UserTaskStreamAudience.KIND_OF_ENTITY,
        currentUser,
        visibility,
        userTasks
            .getContent()
            .stream()
            .map(io.vanillabp.cockpit.tasklist.model.UserTask::getId)
            .toList());

  }

  /**
   * Suggestions for a search field of the list. A subclass may override it to search in another
   * way.
   *
   * @param visibility Which tasks the user may reach
   * @param endedSince When the user started to page through the list
   * @param workflowModuleIds Only the tasks of these workflow modules, or {@code null} or none for
   *        the tasks of every workflow module
   * @param searchQueries The filters the user set in the list
   * @param path The field to look for words in
   * @param query The text typed so far
   * @return The words found
   */
  protected List<io.vanillabp.cockpit.util.kwic.KwicResult> kwic(
      final UserTaskVisibility visibility,
      final OffsetDateTime endedSince,
      final List<String> workflowModuleIds,
      final List<SearchQuery> searchQueries,
      final String path,
      final String query) {

    return userTaskService.kwic(visibility, endedSince, workflowModuleIds, searchQueries, path, query);

  }

  @Override
  public ResponseEntity<KwicResults> getUserTaskKwicResults(
      final KwicRequest kwicRequest,
      final OffsetDateTime initialTimestamp,
      final String path,
      final String query) {

    final var effectivePath = StringUtils.hasText(path)
        ? path
        : "detailsFulltextSearch";

    final var timestamp = initialTimestamp != null
        ? initialTimestamp
        : OffsetDateTime.now();

    final var currentUser = userContext.getUserLoggedInDetails();

    final var searchQueries = Optional
        .ofNullable(kwicRequest.getSearchQueries())
        .orElse(List.of())
        .stream()
        .map(mapper::toModel)
        .toList();

    final var result = kwic(
        userTasksVisibleTo(currentUser),
        timestamp,
        kwicRequest.getWorkflowModuleIds(),
        searchQueries,
        effectivePath,
        query)
        .stream()
        .map(mapper::toApi)
        .toList();

    return ResponseEntity.ok(new KwicResults().result(result));

  }

  /**
   * The history of a task this view lets the user reach. The task itself is read first, by the same
   * rule as for opening it, so the history of a task nobody showed them tells nobody about it.
   */
  @Override
  public ResponseEntity<History> getUserTaskHistory(
      final String userTaskId,
      final Integer pageNumber,
      final Integer pageSize) {

    final var visibility = userTasksVisibleTo(userContext.getUserLoggedInDetails());
    if (userTaskService.getUserTask(visibility, userTaskId) == null) {
      return ResponseEntity.notFound().build();
    }

    return ResponseEntity.ok(historyMapper.toApi(
        historyService.historyOfUserTask(userTaskId, pageNumber, pageSize), OffsetDateTime.now()));

  }

  @Override
  public ResponseEntity<UserTask> getUserTask(
      final String userTaskId,
      final Boolean markAsRead) {

    final var currentUser = userContext.getUserLoggedInDetails();
    final var visibility = userTasksVisibleTo(currentUser);

    final var found = userTaskService.getUserTask(visibility, userTaskId);
    if (found == null) {
      return ResponseEntity.notFound().build();
    }

    final var readAt = found.getReadAt(currentUser.getId());
    final io.vanillabp.cockpit.tasklist.model.UserTask userTask;
    if ((markAsRead == null)        // not required to
        || !markAsRead          // mark as read or
        || (readAt != null)) {  // already read by current user
      userTask = found;
    } else {                        // to be marked as read by current user
      userTask = userTaskService.markAsRead(visibility, found.getId(), currentUser.getId());
    }
    if (userTask == null) {
      return ResponseEntity.notFound().build();
    }

    return ResponseEntity.ok(withItsRowHash(mapper.toApi(userTask, currentUser.getId()), currentUser));

  }

  @Override
  public ResponseEntity<Void> markTaskAsRead(
      final String userTaskId,
      final Boolean unread) {

    final var currentUser = userContext.getUserLoggedInDetails();
    final var visibility = userTasksVisibleTo(currentUser);

    final var result = (unread != null) && unread
        ? userTaskService.markAsUnread(visibility, userTaskId, currentUser.getId())
        : userTaskService.markAsRead(visibility, userTaskId, currentUser.getId());

    return result == null
        ? ResponseEntity.notFound().build()
        : ResponseEntity.ok().build();

  }

  @Override
  public ResponseEntity<Void> markTasksAsRead(
      final UserTaskIds userTaskIds,
      final Boolean unread) {

    final var currentUser = userContext.getUserLoggedInDetails();
    final var visibility = userTasksVisibleTo(currentUser);

    if ((unread != null) && unread) {
      userTaskService.markAsUnread(visibility, userTaskIds.getUserTaskIds(), currentUser.getId());
    } else {
      userTaskService.markAsRead(visibility, userTaskIds.getUserTaskIds(), currentUser.getId());
    }

    return ResponseEntity.ok().build();

  }

  @Override
  public ResponseEntity<Void> claimTask(
      final String userTaskId,
      final Boolean unclaim) {

    final var currentUser = userContext.getUserLoggedInDetails();
    final var visibility = userTasksVisibleTo(currentUser);
    final var currentUserId = currentUser.getId();

    final io.vanillabp.cockpit.tasklist.model.UserTask result;
    try {
      result = (unclaim != null) && unclaim
          ? userTaskService.unclaimTask(visibility, currentUserId, userTaskId, currentUserId)
          : userTaskService.claimTask(
              visibility, userTaskId, personAndGroupModelMapper.toModelPerson(currentUser));
    } catch (UserTaskAlreadyCompletedException | UserTaskSuspendedException | UserTaskClaimedByAnotherUserException e) {
      throw refused(e);
    }

    return result == null
        ? ResponseEntity.notFound().build()
        : ResponseEntity.ok().build();

  }

  @Override
  public ResponseEntity<Void> claimTasks(
      final UserTaskIds userTaskIds,
      final Boolean unclaim) {

    final var currentUser = userContext.getUserLoggedInDetails();
    final var visibility = userTasksVisibleTo(currentUser);
    final var currentUserId = currentUser.getId();

    try {
      if ((unclaim != null) && unclaim) {
        userTaskService.unclaimTask(
            visibility, currentUserId, userTaskIds.getUserTaskIds(), currentUserId);
      } else {
        userTaskService.claimTask(
            visibility,
            userTaskIds.getUserTaskIds(),
            personAndGroupModelMapper.toModelPerson(currentUser));
      }
    } catch (UserTaskAlreadyCompletedException | UserTaskSuspendedException | UserTaskClaimedByAnotherUserException e) {
      throw refused(e);
    }

    return ResponseEntity.ok().build();

  }

  /**
   * Turns a refused claim, unclaim, assign or unassign into its answer. Every answer carries the
   * message of the exception as plain text, so the user interface can tell the user why:
   * {@code 409 Conflict} for a task which has ended or is suspended, and {@code 400 Bad Request}
   * for giving back a task which another user claimed.
   * {@link io.vanillabp.cockpit.exceptions.RestfulExceptionHandler} writes the answer.
   *
   * @param refusal Why the change was refused
   * @return The exception to throw
   */
  private static ResponseStatusException refused(
      final RuntimeException refusal) {

    final var status = refusal instanceof UserTaskClaimedByAnotherUserException
        ? HttpStatus.BAD_REQUEST
        : HttpStatus.CONFLICT;
    return new ResponseStatusException(status, refusal.getMessage(), refusal);

  }

  /**
   * An assign makes a person a candidate of the task, so the user directory is asked whether it
   * knows the person. The mapper of the application is not asked,
   * because it may turn any id into a person. Taking a person away is not checked, so a person
   * who left the directory can still be removed.
   *
   * @param userId The id of the person to assign
   * @throws BcInvalidRequestException if the id is missing or the directory does not know it
   */
  private void refuseAUserTheDirectoryDoesNotKnow(
      final String userId) {

    if (!StringUtils.hasText(userId)) {
      throw new BcInvalidRequestException("'userId' is missing");
    }
    if (userDirectoryService.getUser(userId).isEmpty()) {
      throw new BcInvalidRequestException("'userId' names no user the user directory knows");
    }

  }

  @Override
  public ResponseEntity<Void> assignTask(
      final String userTaskId,
      final Boolean unassign,
      final String userId) {

    final var visibility = userTasksVisibleTo(userContext.getUserLoggedInDetails());

    if ((unassign == null) || !unassign) {
      refuseAUserTheDirectoryDoesNotKnow(userId);
    }

    final io.vanillabp.cockpit.tasklist.model.UserTask result;
    try {
      result = (unassign != null) && unassign
          ? userTaskService.unassignTask(visibility, userTaskId, userId)
          : userTaskService.assignTask(
              visibility, userTaskId, personAndGroupModelMapper.toModelPerson(userId));
    } catch (UserTaskAlreadyCompletedException | UserTaskSuspendedException e) {
      throw refused(e);
    }

    return result == null
        ? ResponseEntity.notFound().build()
        : ResponseEntity.ok().build();

  }

  @Override
  public ResponseEntity<Void> assignTasks(
      final UserTaskIds body,
      final Boolean unassign,
      final String userId) {

    final var visibility = userTasksVisibleTo(userContext.getUserLoggedInDetails());

    if ((unassign == null) || !unassign) {
      refuseAUserTheDirectoryDoesNotKnow(userId);
    }

    try {
      if ((unassign != null) && unassign) {
        userTaskService.unassignTask(visibility, body.getUserTaskIds(), userId);
      } else {
        userTaskService.assignTask(
            visibility, body.getUserTaskIds(), personAndGroupModelMapper.toModelPerson(userId));
      }
    } catch (UserTaskAlreadyCompletedException | UserTaskSuspendedException e) {
      throw refused(e);
    }

    return ResponseEntity.ok().build();

  }

  @Override
  public ResponseEntity<UserTask> setFollowUpDate(
      final String userTaskId,
      final FollowUpDateRequest followUpDateRequest) {

    final var request = followUpDateRequest != null
        ? followUpDateRequest
        : new FollowUpDateRequest();

    final var currentUser = userContext.getUserLoggedInDetails();

    final io.vanillabp.cockpit.tasklist.model.UserTask userTask;
    try {
      userTask = userTaskService.setFollowUpDate(
          userTasksVisibleTo(currentUser), userTaskId, request.getTimestamp());
    } catch (UserTaskAlreadyCompletedException e) {
      return ResponseEntity.status(HttpStatus.CONFLICT).build();
    }
    if (userTask == null) {
      return ResponseEntity.notFound().build();
    }

    return ResponseEntity.ok(withItsRowHash(mapper.toApi(userTask, currentUser.getId()), currentUser));

  }

  @Override
  public ResponseEntity<UserTask> setUserTaskNote(
      final String userTaskId,
      final NoteRequest noteRequest) {

    final var currentUser = userContext.getUserLoggedInDetails();
    final var text = noteRequest == null ? null : noteRequest.getText();

    final io.vanillabp.cockpit.tasklist.model.UserTask userTask;
    try {
      userTask = userTaskService.setNote(
          userTasksVisibleTo(currentUser), currentUser.getId(), userTaskId, text);
    } catch (UserTaskAlreadyCompletedException e) {
      return ResponseEntity.status(HttpStatus.CONFLICT).build();
    }
    if (userTask == null) {
      return ResponseEntity.notFound().build();
    }

    return ResponseEntity.ok(withItsRowHash(mapper.toApi(userTask, currentUser.getId()), currentUser));

  }

  @Override
  public ResponseEntity<Void> setUserTasksNote(
      final UserTasksNoteRequest userTasksNoteRequest) {

    final var currentUser = userContext.getUserLoggedInDetails();

    try {
      userTaskService.setNote(
          userTasksVisibleTo(currentUser),
          currentUser.getId(),
          userTasksNoteRequest.getUserTaskIds(),
          userTasksNoteRequest.getText());
    } catch (UserTaskAlreadyCompletedException e) {
      return ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    return ResponseEntity.ok().build();

  }

  @Override
  public ResponseEntity<UserSearchResult> findUsers(
      final String query,
      final Integer limit) {

    final var trimmedQuery = StringUtils.trimAllWhitespace(query);
    final Collection<UserDetails> users;
    if (!StringUtils.hasText(trimmedQuery) || (trimmedQuery.length() < 3)) {
      users = userDirectoryService.getAllUsers();
    } else {
      users = userDirectoryService.findUsers(trimmedQuery);
    }

    final var result = new UserSearchResult();
    result.setUsers(new ArrayList<>());
    users
        .stream()
        .limit(limit)
        .map(UserDetails::getId)
        .map(personAndGroupMapper::toApiPerson)
        .forEach(result::addUsersItem);

    return ResponseEntity.ok(result);

  }

}
