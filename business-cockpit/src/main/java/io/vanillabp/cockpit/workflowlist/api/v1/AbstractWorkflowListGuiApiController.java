package io.vanillabp.cockpit.workflowlist.api.v1;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;

import io.vanillabp.cockpit.gui.api.v1.Count;
import io.vanillabp.cockpit.gui.api.v1.Counts;
import io.vanillabp.cockpit.gui.api.v1.History;
import io.vanillabp.cockpit.gui.api.v1.KwicRequest;
import io.vanillabp.cockpit.gui.api.v1.KwicResults;
import io.vanillabp.cockpit.gui.api.v1.NoteRequest;
import io.vanillabp.cockpit.gui.api.v1.OfficialWorkflowlistApi;
import io.vanillabp.cockpit.gui.api.v1.UpdateStreams;
import io.vanillabp.cockpit.gui.api.v1.UserTask;
import io.vanillabp.cockpit.gui.api.v1.UserTasksRequest;
import io.vanillabp.cockpit.gui.api.v1.WorkflowCountFilter;
import io.vanillabp.cockpit.gui.api.v1.WorkflowCountsRequest;
import io.vanillabp.cockpit.gui.api.v1.Workflows;
import io.vanillabp.cockpit.gui.api.v1.WorkflowsNoteRequest;
import io.vanillabp.cockpit.gui.api.v1.WorkflowsRequest;
import io.vanillabp.cockpit.gui.api.v1.WorkflowsUpdateRequest;
import io.vanillabp.cockpit.history.HistoryService;
import io.vanillabp.cockpit.support.security.usercontext.UserContext;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.tasklist.UserTaskService;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility;
import io.vanillabp.cockpit.tasklist.api.UserTaskStreamAudience;
import io.vanillabp.cockpit.util.CountKeys;
import io.vanillabp.cockpit.util.ListPaging;
import io.vanillabp.cockpit.util.SearchQuery;
import io.vanillabp.cockpit.workflowlist.WorkflowAlreadyEndedException;
import io.vanillabp.cockpit.workflowlist.WorkflowVisibility;
import io.vanillabp.cockpit.workflowlist.WorkflowlistService;
import io.vanillabp.cockpit.workflowlist.api.WorkflowListView;
import io.vanillabp.cockpit.workflowlist.api.WorkflowStreamAudience;
import io.vanillabp.cockpit.workflowlist.model.Workflow;

/**
 * Turns the workflowlist requests of the GUI API into calls of {@link WorkflowlistService} and
 * maps the result back. One question stays open, and the application built on this library answers
 * it: which workflows this view lets the person making the request reach. Only that application
 * knows what its workflows are about. A cockpit for a support team may want every workflow in one
 * list. Another one may show nobody anything the reporting workflow module did not address to
 * them.
 *
 * <p>A subclass answers it in {@link #workflowsVisibleTo(UserDetails)} and is then done. The list,
 * the fulltext suggestions, opening one workflow and asking for its user tasks are answered from
 * that one {@link WorkflowVisibility}, so a workflow kept out of the list cannot be opened by
 * guessing its id, and its tasks do not tell anybody about it either. Both answer as if the id had
 * never been reported.
 *
 * <p>The reference application lets a user see the workflows addressed to them:
 *
 * <pre>
 * &#64;Override
 * protected WorkflowVisibility workflowsVisibleTo(
 *         final UserDetails currentUser) {
 *
 *     return WorkflowVisibility.workflowsAddressedTo(currentUser);
 *
 * }
 * </pre>
 */
public abstract class AbstractWorkflowListGuiApiController implements OfficialWorkflowlistApi, WorkflowListView {

  /** Tells who is logged in. */
  @Autowired
  protected UserContext userContext;

  /** Turns stored workflows into GUI API answers, and request values into model values. */
  @Autowired
  protected GuiApiMapper mapper;

  /** Turns the stored user tasks of a workflow into what the GUI API answers. */
  @Autowired
  protected io.vanillabp.cockpit.tasklist.api.v1.GuiApiMapper userTaskMapper;

  /** Reads the stored workflows. */
  @Autowired
  protected WorkflowlistService workflowlistService;

  /** Reads the user tasks of a workflow. */
  @Autowired
  protected UserTaskService userTaskService;

  /** Learns which workflows a browser shows, so it can tell the browser about their changes. */
  @Autowired
  protected UpdateStreams updateStreams;

  /** Reads the history of the workflows. */
  @Autowired
  protected HistoryService historyService;

  /** Turns stored entries of the history into what the GUI API answers. */
  @Autowired
  protected io.vanillabp.cockpit.history.api.v1.GuiApiMapper historyMapper;

  /**
   * Used by the subclasses.
   */
  public AbstractWorkflowListGuiApiController() {

  }

  /**
   * The workflows this view lets the given user reach, which is the only thing a subclass has to
   * decide. It is asked once per request and used for the list as well as for everything naming a
   * single workflow.
   *
   * <p>It is also asked when the user opens an update stream, so the stream knows what this list may
   * show. That request is not one of this list. So answer from the user alone. If the answer
   * depends on the request, it has to cope with a request which carries none of the values it
   * looks for.
   *
   * @param currentUser The user who makes the request
   * @return The workflows the user may reach in this view
   */
  protected abstract WorkflowVisibility workflowsVisibleTo(
      final UserDetails currentUser);

  @Override
  public WorkflowVisibility viewOf(
      final UserDetails user) {

    return workflowsVisibleTo(user);

  }

  /**
   * Gives a workflow the value its browser recognizes the row by when the workflow is taken away.
   */
  private io.vanillabp.cockpit.gui.api.v1.Workflow withItsRowHash(
      final io.vanillabp.cockpit.gui.api.v1.Workflow workflow,
      final UserDetails currentUser) {

    return workflow.rowHash(
        updateStreams.rowHashOf(WorkflowStreamAudience.KIND_OF_ENTITY, currentUser, workflow.getId()));

  }

  private Workflows withTheirRowHashes(
      final Workflows workflows,
      final UserDetails currentUser) {

    // an application may bring a mapper of its own, which answers without entries
    if ((workflows != null) && (workflows.getWorkflows() != null)) {
      workflows.getWorkflows().forEach(workflow -> withItsRowHash(workflow, currentUser));
    }
    return workflows;

  }

  /**
   * One page of the list. A subclass may override it to read the workflows in another way.
   *
   * @param visibility Which workflows the user may reach
   * @param pageNumber The number of the page, starting at 0
   * @param pageSize How many workflows a page holds
   * @param initialTimestamp When the user started to page through the list
   * @param businessIds Only the workflows of these business ids, or {@code null} for all
   * @param workflowModuleIds Only the workflows of these workflow modules, or {@code null} or none
   *        for the workflows of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param sort The paths to sort by, separated by commas, or {@code null}
   * @param sortAscending Whether to sort in ascending order
   * @param mode Which workflows the list holds
   * @return The page
   */
  protected Page<Workflow> getWorkflows(
      final WorkflowVisibility visibility,
      final int pageNumber,
      final int pageSize,
      final OffsetDateTime initialTimestamp,
      final List<String> businessIds,
      final List<String> workflowModuleIds,
      final List<SearchQuery> searchQueries,
      final String sort,
      final boolean sortAscending,
      final WorkflowlistService.RetrieveItemsMode mode) {

    return workflowlistService.getWorkflows(
        pageNumber,
        pageSize,
        initialTimestamp,
        visibility,
        businessIds,
        workflowModuleIds,
        searchQueries,
        sort,
        sortAscending,
        mode);

  }

  @Override
  public ResponseEntity<Workflows> getWorkflows(
      final WorkflowsRequest workflowsRequest,
      final String requestId,
      final OffsetDateTime initialTimestamp) {

    if (workflowsRequest == null) {
      return ResponseEntity.badRequest().build();
    }

    final var timestamp = initialTimestamp != null
        ? initialTimestamp
        : OffsetDateTime.now();

    final var currentUser = userContext.getUserLoggedInDetails();

    final var visibility = workflowsVisibleTo(currentUser);
    final var workflows = getWorkflows(
        visibility,
        ListPaging.pageNumber(workflowsRequest.getPageNumber()),
        ListPaging.pageSize(workflowsRequest.getPageSize()),
        timestamp,
        workflowsRequest.getBusinessIds(),
        workflowsRequest.getWorkflowModuleIds(),
        mapper.toModel(workflowsRequest.getSearchQueries()),
        workflowsRequest.getSort(),
        ListPaging.sortAscending(workflowsRequest.getSortAscending()),
        workflowsRequest.getMode() != null
            ? mapper.toModel(workflowsRequest.getMode())
            : WorkflowlistService.RetrieveItemsMode.InProgress);

    tellTheUpdateStreamsWhatIsShown(currentUser, visibility, workflows);

    return ResponseEntity.ok(
        withTheirRowHashes(mapper.toApi(workflows, timestamp, requestId), currentUser));

  }

  /**
   * The number of workflows of one list. A subclass may override it to count in another way, and
   * should then override {@link #getWorkflows(WorkflowVisibility, int, int, OffsetDateTime, List, List, List, String, boolean, WorkflowlistService.RetrieveItemsMode)}
   * the same way, so the count agrees with the list.
   *
   * @param visibility Which workflows the user may reach
   * @param initialTimestamp When the user started to page through the list
   * @param businessIds Only the workflows of these business ids, or {@code null} for all
   * @param workflowModuleIds Only the workflows of these workflow modules, or {@code null} or none
   *        for the workflows of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param mode Which workflows the list holds
   * @return The number of workflows
   */
  protected long countWorkflows(
      final WorkflowVisibility visibility,
      final OffsetDateTime initialTimestamp,
      final List<String> businessIds,
      final List<String> workflowModuleIds,
      final List<SearchQuery> searchQueries,
      final WorkflowlistService.RetrieveItemsMode mode) {

    return workflowlistService.countWorkflows(
        initialTimestamp, visibility, businessIds, workflowModuleIds, searchQueries, mode);

  }

  @Override
  public ResponseEntity<Counts> countWorkflows(
      final WorkflowCountsRequest workflowCountsRequest,
      final OffsetDateTime initialTimestamp) {

    final var timestamp = initialTimestamp != null
        ? initialTimestamp
        : OffsetDateTime.now();
    final var filters = workflowCountsRequest.getFilters();
    CountKeys.checkThatEachKeyIsUsedOnce(filters.stream().map(WorkflowCountFilter::getKey).toList());

    final var visibility = workflowsVisibleTo(userContext.getUserLoggedInDetails());
    final var counts = filters
        .stream()
        .map(filter -> new Count()
            .key(filter.getKey())
            .count(countWorkflows(
                visibility,
                timestamp,
                filter.getBusinessIds(),
                filter.getWorkflowModuleIds(),
                mapper.toModel(filter.getSearchQueries()),
                filter.getMode() != null
                    ? mapper.toModel(filter.getMode())
                    : WorkflowlistService.RetrieveItemsMode.InProgress)))
        .toList();

    return ResponseEntity.ok(new Counts().serverTimestamp(timestamp).counts(counts));

  }

  /**
   * The first workflows of the list again, for a browser which shows some of them already. A
   * subclass may override it to read the workflows in another way.
   *
   * @param visibility Which workflows the user may reach
   * @param size How many workflows to return at most
   * @param knownWorkflowsIds The ids of the workflows the browser shows already
   * @param initialTimestamp When the user started to page through the list
   * @param businessIds Only the workflows of these business ids, or {@code null} for all
   * @param workflowModuleIds Only the workflows of these workflow modules, or {@code null} or none
   *        for the workflows of every workflow module
   * @param searchQueries The filters of the list, or {@code null}
   * @param sort The paths to sort by, separated by commas, or {@code null}
   * @param sortAscending Whether to sort in ascending order
   * @param mode Which workflows the list holds
   * @return The workflows as one page
   */
  protected Page<Workflow> getWorkflowsUpdated(
      final WorkflowVisibility visibility,
      final int size,
      final Collection<String> knownWorkflowsIds,
      final OffsetDateTime initialTimestamp,
      final List<String> businessIds,
      final List<String> workflowModuleIds,
      final List<SearchQuery> searchQueries,
      final String sort,
      final boolean sortAscending,
      final WorkflowlistService.RetrieveItemsMode mode) {

    return workflowlistService.getWorkflowsUpdated(
        visibility,
        size,
        knownWorkflowsIds,
        initialTimestamp,
        businessIds,
        workflowModuleIds,
        searchQueries,
        sort,
        sortAscending,
        mode);

  }

  @Override
  public ResponseEntity<Workflows> getWorkflowsUpdate(
      final WorkflowsUpdateRequest workflowsUpdateRequest,
      final String requestId,
      final OffsetDateTime initialTimestamp) {

    final var timestamp = initialTimestamp != null
        ? initialTimestamp
        : OffsetDateTime.now();

    final var currentUser = userContext.getUserLoggedInDetails();

    final var visibility = workflowsVisibleTo(currentUser);
    final var workflows = getWorkflowsUpdated(
        visibility,
        workflowsUpdateRequest.getSize(),
        workflowsUpdateRequest.getKnownWorkflowsIds(),
        timestamp,
        workflowsUpdateRequest.getBusinessIds(),
        workflowsUpdateRequest.getWorkflowModuleIds(),
        mapper.toModel(workflowsUpdateRequest.getSearchQueries()),
        workflowsUpdateRequest.getSort(),
        ListPaging.sortAscending(workflowsUpdateRequest.getSortAscending()),
        workflowsUpdateRequest.getMode() != null
            ? mapper.toModel(workflowsUpdateRequest.getMode())
            : WorkflowlistService.RetrieveItemsMode.InProgress);

    tellTheUpdateStreamsWhatIsShown(currentUser, visibility, workflows);

    return ResponseEntity.ok(
        withTheirRowHashes(mapper.toApi(workflows, timestamp, requestId), currentUser));

  }

  /**
   * The update streams of this person remember which workflows their browser shows now. That is
   * how a stream learns to wake up a list for a workflow the person may no longer see, see
   * {@link UpdateStreams}.
   */
  private void tellTheUpdateStreamsWhatIsShown(
      final UserDetails currentUser,
      final WorkflowVisibility visibility,
      final Page<Workflow> workflows) {

    updateStreams.listAnswered(
        WorkflowStreamAudience.KIND_OF_ENTITY,
        currentUser,
        visibility,
        workflows
            .getContent()
            .stream()
            .map(Workflow::getId)
            .toList());

  }

  @Override
  public ResponseEntity<io.vanillabp.cockpit.gui.api.v1.Workflow> getWorkflow(
      final String workflowId) {

    final var currentUser = userContext.getUserLoggedInDetails();

    final var workflow = workflowlistService.getWorkflow(
        workflowsVisibleTo(currentUser), workflowId);

    return workflow == null
        ? ResponseEntity.notFound().build()
        : ResponseEntity.ok(withItsRowHash(mapper.toApi(workflow), currentUser));

  }

  /**
   * The history of a workflow this view lets the user reach, with the entries of its user tasks if
   * they are asked for. Of the tasks, only those count which the user could work on. That is what
   * {@link #getUserTasksOfWorkflow(String, Boolean, UserTasksRequest)} answers with the limit to the
   * permissions of the user. So an entry never tells about a task the user does not see.
   */
  @Override
  public ResponseEntity<History> getWorkflowHistory(
      final String workflowId,
      final Boolean includeUserTasks,
      final Integer pageNumber,
      final Integer pageSize) {

    final var currentUser = userContext.getUserLoggedInDetails();
    if (workflowlistService.getWorkflow(workflowsVisibleTo(currentUser), workflowId) == null) {
      return ResponseEntity.notFound().build();
    }

    final var userTaskIds = Boolean.TRUE.equals(includeUserTasks)
        ? userTaskService.getIdsOfUserTasksOfWorkflow(
            UserTaskVisibility.everythingTheUserMayWorkOn(currentUser), workflowId)
        : List.<String>of();
    return ResponseEntity.ok(historyMapper.toApi(
        historyService.historyOfWorkflow(workflowId, userTaskIds, pageNumber, pageSize), OffsetDateTime.now()));

  }

  @Override
  public ResponseEntity<io.vanillabp.cockpit.gui.api.v1.Workflow> setWorkflowNote(
      final String workflowId,
      final NoteRequest noteRequest) {

    final var currentUser = userContext.getUserLoggedInDetails();
    final var text = noteRequest == null ? null : noteRequest.getText();

    final Workflow workflow;
    try {
      workflow = workflowlistService.setNote(
          workflowsVisibleTo(currentUser), currentUser.getId(), workflowId, text);
    } catch (WorkflowAlreadyEndedException e) {
      return ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    return workflow == null
        ? ResponseEntity.notFound().build()
        : ResponseEntity.ok(withItsRowHash(mapper.toApi(workflow), currentUser));

  }

  @Override
  public ResponseEntity<Void> setWorkflowsNote(
      final WorkflowsNoteRequest workflowsNoteRequest) {

    final var currentUser = userContext.getUserLoggedInDetails();

    try {
      workflowlistService.setNote(
          workflowsVisibleTo(currentUser),
          currentUser.getId(),
          workflowsNoteRequest.getWorkflowIds(),
          workflowsNoteRequest.getText());
    } catch (WorkflowAlreadyEndedException e) {
      return ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    return ResponseEntity.ok().build();

  }

  /**
   * The user tasks belonging to one workflow, used by the status-site of a workflow. Which of them
   * are wanted depends on what the site shows, which is why the caller decides per request:
   *
   * @param visibility Which workflows the user may reach. A workflow outside of it has no tasks
   *        to show.
   * @param workflowId The id of the workflow
   * @param mode Which tasks of the workflow to return
   * @param limitListAccordingToCurrentUsersPermissions {@code true} lists only the tasks the
   *        current user could work on, the way the task list does. {@code false} lists every user
   *        task of the workflow, for a site which shows what the workflow is up to and not what
   *        the reader has to do
   * @param currentUser The user who makes the request
   * @param pageSize How many tasks to return at most
   * @param sort The paths to sort by, separated by commas, or {@code null}
   * @param sortAscending Whether to sort in ascending order
   * @return The tasks, or an empty list if the user may not see the workflow
   */
  protected List<io.vanillabp.cockpit.tasklist.model.UserTask> getUserTasksOfWorkflow(
      final WorkflowVisibility visibility,
      final String workflowId,
      final UserTaskService.RetrieveItemsMode mode,
      final boolean limitListAccordingToCurrentUsersPermissions,
      final UserDetails currentUser,
      final int pageSize,
      final String sort,
      final boolean sortAscending) {

    // the tasks belong to the detail view of the workflow, so a workflow the user may not see
    // has none to show, whatever the caller asks for
    if (workflowlistService.getWorkflow(visibility, workflowId) == null) {
      return List.of();
    }

    return userTaskService.getUserTasksOfWorkflow(
        workflowId,
        mode,
        limitListAccordingToCurrentUsersPermissions,
        currentUser.getId(),
        currentUser.getAuthorities(),
        pageSize,
        sort,
        sortAscending);

  }

  @Override
  public ResponseEntity<List<UserTask>> getUserTasksOfWorkflow(
      final String workflowId,
      final Boolean llatcup,
      final UserTasksRequest userTasksRequest) {

    final var currentUser = userContext.getUserLoggedInDetails();

    final var userTasks = getUserTasksOfWorkflow(
        workflowsVisibleTo(currentUser),
        workflowId,
        userTasksRequest.getMode() != null
            ? userTaskMapper.toModel(userTasksRequest.getMode())
            : UserTaskService.RetrieveItemsMode.OpenTasksWithFollowUp,
        llatcup != null ? llatcup : true,
        currentUser,
        userTasksRequest.getPageSize() == null ? 100 : userTasksRequest.getPageSize(),
        userTasksRequest.getSort(),
        ListPaging.sortAscending(userTasksRequest.getSortAscending()))
        .stream()
        .map(userTask -> userTaskMapper.toApi(userTask, currentUser.getId()))
        .map(userTask -> userTask.rowHash(
            updateStreams.rowHashOf(UserTaskStreamAudience.KIND_OF_ENTITY, currentUser, userTask.getId())))
        .toList();

    return ResponseEntity.ok(userTasks);

  }

  /**
   * Suggestions for a search field of the list. A subclass may override it to search in another
   * way.
   *
   * @param visibility Which workflows the user may reach
   * @param endedSince When the user started to page through the list
   * @param workflowModuleIds Only the workflows of these workflow modules, or {@code null} or none
   *        for the workflows of every workflow module
   * @param searchQueries The filters the user set in the list
   * @param path The field to look for words in
   * @param query The text typed so far
   * @return The words found
   */
  protected List<io.vanillabp.cockpit.util.kwic.KwicResult> kwic(
      final WorkflowVisibility visibility,
      final OffsetDateTime endedSince,
      final List<String> workflowModuleIds,
      final List<SearchQuery> searchQueries,
      final String path,
      final String query) {

    return workflowlistService.kwic(
        endedSince, visibility, workflowModuleIds, searchQueries, path, query);

  }

  @Override
  public ResponseEntity<KwicResults> getKwicResults(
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
        workflowsVisibleTo(currentUser),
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

}
