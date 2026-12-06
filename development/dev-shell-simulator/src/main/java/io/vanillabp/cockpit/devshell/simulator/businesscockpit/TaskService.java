package io.vanillabp.cockpit.devshell.simulator.businesscockpit;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.Page;
import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.UserTask;
import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.UserTaskRepository;

/**
 * Keeps the user tasks the simulator received. They are stored in the simulator's in-memory
 * database.
 *
 * <p>Every method reads in a read-only transaction, like the ones of {@link WorkflowService}. A
 * method which changes a user task runs through {@link ConflictingChanges}, so two reports about the
 * same user task which arrive at the same time do not undo each other.
 */
@Service
@Transactional(readOnly = true)
public class TaskService {

  /**
   * Which user tasks a query returns. The names are the same as in the cockpit's API.
   */
  public enum RetrieveMode {
    /** All tasks, open and closed. */
    ALL,
    /** Open tasks without a follow-up date, or with one which is due. */
    OPENTASKSWITHOUTFOLLOWUP,
    /** Every task which has not ended, with or without a follow-up date. */
    OPENTASKSWITHFOLLOWUP,
    /** Open tasks with a follow-up date in the future. */
    OPENTASKONLYFOLLOWUP,
    /** Only the tasks which have ended. */
    CLOSEDTASKSONLY;

    /**
     * @param userTask A stored task
     * @param now The time to compare the follow-up date with
     * @return Whether a list of this mode shows the task
     */
    boolean shows(
        final UserTask userTask,
        final OffsetDateTime now) {

      final var open = userTask.getEndedAt() == null;
      final var followUpDate = userTask.getFollowUpDate();
      final var followUpIsDue = (followUpDate == null) || !followUpDate.isAfter(now);
      return switch (this) {
        case ALL -> true;
        case OPENTASKSWITHFOLLOWUP -> open;
        case OPENTASKSWITHOUTFOLLOWUP -> open && followUpIsDue;
        case OPENTASKONLYFOLLOWUP -> open && !followUpIsDue;
        case CLOSEDTASKSONLY -> !open;
      };

    }
  };

  @Autowired
  private UserTaskRepository userTasks;

  @Autowired
  private ConflictingChanges changes;

  /**
   * Creates the service. Spring creates it, nobody else does.
   */
  public TaskService() {
  }

  /**
   * Stores a new user task. A user task the simulator holds already stays as it is: the creation
   * was sent a second time, and the stored task may carry later reports.
   *
   * @param userTaskId The id of the user task
   * @param userTask The user task to store
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public void createTask(
      final String userTaskId,
      final UserTask userTask) {

    if ((userTaskId == null) || (userTask == null)) {
      throw new IllegalArgumentException("UserTask ID or UserTask must not be null!");
    }

    changes.runAndRepeatOnConflict(() -> userTasks
        .findById(userTaskId)
        .orElseGet(() -> {
          // an attempt which failed on the key has given the object a version, and an object
          // with a version is taken for one which is stored already
          userTask.setVersion(null);
          return userTasks.saveAndFlush(userTask);
        }));

  }

  /**
   * Reads one user task.
   *
   * @param userTaskId The id of the user task
   * @return The user task, or nothing if the simulator holds none of that id
   */
  public Optional<UserTask> getUserTask(
      final String userTaskId) {

    if (userTaskId == null) {
      throw new IllegalArgumentException("UserTask ID must not be null");
    }

    return userTasks.findById(userTaskId);

  }

  private static Sort resolveSort(
      final String sortField,
      final Boolean sortAscending) {

    final String effectiveSortField = sortField != null ? sortField : "createdAt";
    final Sort.Direction direction = Boolean.TRUE.equals(sortAscending)
        ? Sort.Direction.ASC
        : Sort.Direction.DESC;
    return Sort.by(direction, effectiveSortField);
  }

  // ID, businessId, titel
  /**
   * Reads one page of the user tasks.
   *
   * @param retrieveMode Which tasks to return: all, only open ones or only closed ones
   * @param sortField The field to sort by, {@code createdAt} if {@code null}
   * @param sortAscending {@code true} to sort ascending, otherwise descending
   * @param pageNumberRequested The number of the page, starting at 0. 0 if {@code null}.
   * @param pageSizeRequested The number of tasks of a page. 20 if {@code null}.
   * @return The page of tasks
   */
  public Page<UserTask> getUserTasks(
      final RetrieveMode retrieveMode,
      final String sortField,
      final Boolean sortAscending,
      final Integer pageNumberRequested,
      final Integer pageSizeRequested) {

    final Sort sort = resolveSort(sortField, sortAscending);

    final var allTasks = shownBy(retrieveMode, userTasks.findAll(sort));

    // Set default pagination values if not provided
    int pageSize = pageSizeRequested != null ? pageSizeRequested : 20;
    int pageNumber = pageNumberRequested != null ? pageNumberRequested : 0;

    // Total count after filtering
    long totalElements = allTasks.size();
    int totalPages = pageSize > 0 ? (int) Math.ceil((double) totalElements / pageSize) : 0;

    // Calculate start and end index
    int fromIndex = (int) Math.min((long) pageNumber * pageSize, totalElements);
    int toIndex = (int) Math.min((long) fromIndex + pageSize, totalElements);
    List<UserTask> pagedTasks = allTasks.subList(fromIndex, toIndex);

    // Build the Page metadata
    return Page
        .<UserTask>builder()
        .number(pageNumber)
        .size(pageSize)
        .totalElements(totalElements)
        .totalPages(totalPages)
        .pageObjects(pagedTasks)
        .build();
  }

  /**
   * Reads one page of the user tasks of one workflow.
   *
   * @param workflowId The id of the workflow
   * @param retrieveMode Which tasks to return: all, only open ones or only closed ones
   * @param sortField The field to sort by, {@code createdAt} if {@code null}
   * @param sortAscending {@code true} to sort ascending, otherwise descending
   * @param pageNumberRequested The number of the page, starting at 0. 0 if {@code null}.
   * @param pageSizeRequested The number of tasks of a page. 20 if {@code null}.
   * @return The page of tasks
   */
  public Page<UserTask> getUserTasksOfWorkflow(
      final String workflowId,
      final RetrieveMode retrieveMode,
      final String sortField,
      final Boolean sortAscending,
      final Integer pageNumberRequested,
      final Integer pageSizeRequested) {

    final Sort sort = resolveSort(sortField, sortAscending);

    final var allTasks = shownBy(retrieveMode, userTasks.findByWorkflowId(workflowId, sort));

    // Set default pagination values if not provided
    int pageSize = pageSizeRequested != null ? pageSizeRequested : 20;
    int pageNumber = pageNumberRequested != null ? pageNumberRequested : 0;

    // Total count after filtering
    long totalElements = allTasks.size();
    int totalPages = pageSize > 0 ? (int) Math.ceil((double) totalElements / pageSize) : 0;

    // Calculate start and end index
    int fromIndex = (int) Math.min((long) pageNumber * pageSize, totalElements);
    int toIndex = (int) Math.min((long) fromIndex + pageSize, totalElements);
    List<UserTask> pagedTasks = allTasks.subList(fromIndex, toIndex);

    // Build the Page metadata
    return Page
        .<UserTask>builder()
        .number(pageNumber)
        .size(pageSize)
        .totalElements(totalElements)
        .totalPages(totalPages)
        .pageObjects(pagedTasks)
        .build();
  }

  /**
   * Counts the user tasks a list of the given mode shows.
   *
   * @param retrieveMode Which tasks to count
   * @return The number of tasks
   */
  public long countUserTasks(
      final RetrieveMode retrieveMode) {

    return shownBy(retrieveMode, userTasks.findAll()).size();

  }

  private static List<UserTask> shownBy(
      final RetrieveMode retrieveMode,
      final List<UserTask> userTasks) {

    final var now = OffsetDateTime.now();
    return userTasks
        .stream()
        .filter(userTask -> retrieveMode.shows(userTask, now))
        .toList();

  }

  /**
   * Reads all user tasks.
   *
   * @return List of all stored UserTask objects.
   */
  public List<UserTask> getAllUserTasks() {

    return userTasks
        .findAll();

  }

  /**
   * Lays an update report onto the stored user task. Like the cockpit, the simulator creates a user
   * task it does not hold from the report. The creation may still be on its way, or the simulator
   * was started after the task was created. The report says everything the creation would have
   * said, and the task starts at the time of the report.
   *
   * @param userTaskId The id of the user task
   * @param mapOnto Lays the report onto the stored user task, or onto an empty one
   * @throws IllegalArgumentException If the task id is null
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public void updateTask(
      final String userTaskId,
      final Consumer<UserTask> mapOnto) {

    if (userTaskId == null) {
      throw new IllegalArgumentException("UserTask ID or event cannot be null!");
    }

    layOntoTheStoredTaskOrANewOne(userTaskId, mapOnto);

  }

  private void layOntoTheStoredTaskOrANewOne(
      final String userTaskId,
      final Consumer<UserTask> mapOnto) {

    changes.runAndRepeatOnConflict(() -> {
      final var userTask = userTasks
          .findById(userTaskId)
          .orElseGet(() -> {
            final var unknown = new UserTask();
            unknown.setId(userTaskId);
            return unknown;
          });
      mapOnto.accept(userTask);
      if (userTask.getCreatedAt() == null) {
        // a task created by this report starts with it, unless the report says otherwise
        userTask.setCreatedAt(userTask.getUpdatedAt());
      }
      return userTasks.saveAndFlush(userTask);
    });

  }

  /**
   * Lays a completion report onto the stored user task, which ends it. Like the cockpit, the
   * simulator creates a user task it does not hold from the report, as an ended task. Otherwise a
   * creation which arrives after the end would show the task as open for good.
   *
   * @param userTaskId The id of the user task
   * @param mapOnto Lays the report onto the stored user task, or onto an empty one
   * @throws IllegalArgumentException If the task id is null
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public void completeTask(
      final String userTaskId,
      final Consumer<UserTask> mapOnto) {

    if (userTaskId == null) {
      throw new IllegalArgumentException("UserTask ID or event cannot be null!");
    }

    layOntoTheStoredTaskOrANewOne(userTaskId, mapOnto);

  }

  /**
   * Lays a cancellation report onto the stored user task, which ends it. A user task the simulator
   * does not hold is created from the report, as an ended task, the same way
   * {@link #completeTask(String, Consumer)} does it.
   *
   * @param userTaskId The id of the user task
   * @param mapOnto Lays the report onto the stored user task, or onto an empty one
   * @throws IllegalArgumentException If the task id is null
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public void cancelTask(
      final String userTaskId,
      final Consumer<UserTask> mapOnto) {

    if (userTaskId == null) {
      throw new IllegalArgumentException("UserTask ID cannot be null!");
    }

    layOntoTheStoredTaskOrANewOne(userTaskId, mapOnto);

  }

  /**
   * Sets the note of one entry, or clears it where the text is empty. The simulator follows the
   * cockpit: an ended entry keeps its note.
   *
   * @param userTaskId The id
   * @param text The text of the note, or {@code null}
   * @return The entry as it is stored now, or {@code null} if there is none of that id
   * @throws IllegalStateException if the entry has ended
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public UserTask setNote(
      final String userTaskId,
      final String text) {

    return changes.runAndRepeatOnConflict(() -> {
      final var found = userTasks.findById(userTaskId).orElse(null);
      if (found == null) {
        return null;
      }
      if (found.getEndedAt() != null) {
        throw new IllegalStateException("'"
            + userTaskId
            + "' has ended");
      }
      found.setNote(StringUtils.hasText(text) ? text : null);
      return userTasks.saveAndFlush(found);
    });

  }

  /**
   * Marks a user task as suspended, or removes the mark. A user task the simulator does not hold stays
   * unknown, like in the cockpit: the report names nothing but a moment and a person, so it cannot
   * create the task. The creation brings the task. An ended one takes the report as well, because
   * only the reports of a suspension and an activation change the mark.
   *
   * @param userTaskId The id
   * @param suspendedAt When the process instance was suspended, or {@code null} where it was
   *        activated again
   * @param suspendedBy Who suspended or activated it, or {@code null} where nobody is named
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public void changeSuspension(
      final String userTaskId,
      final OffsetDateTime suspendedAt,
      final String suspendedBy) {

    changes.runAndRepeatOnConflict(() -> {
      final var found = userTasks.findById(userTaskId);
      found.ifPresent(userTask -> {
        userTask.setSuspendedAt(suspendedAt);
        userTask.setSuspendedBy(suspendedBy);
        userTasks.saveAndFlush(userTask);
      });
      return found;
    });

  }

}
