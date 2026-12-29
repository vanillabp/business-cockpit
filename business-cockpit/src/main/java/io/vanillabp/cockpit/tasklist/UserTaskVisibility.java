package io.vanillabp.cockpit.tasklist;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.users.model.Group;
import io.vanillabp.cockpit.users.model.Person;

/**
 * Which user tasks one view of the cockpit lets a user reach. The list of that view is built from
 * it, and so is every request for a single task. So a request for an id the list would not have
 * shown is answered as unknown, and nobody gets past the list that way.
 *
 * <p>A task is visible once one of the reasons named here holds: it is assigned to one of the
 * {@code assignees}, it names one of the {@code candidateUsers}, it names one of the
 * {@code candidateGroups}, it admits one of the {@code admittedUsers}, or it addresses nobody at all
 * and {@code includeDanglingTasks} is set. A collection left null or empty drops its reason. It
 * does not widen the view. Once no reason is left the view is unrestricted, and
 * {@link #everyUserTask()} is the name for that.
 *
 * <p>{@code admittedUsers} is the reason which says nothing about working on the task. A workflow
 * module writes the task's own {@code admittedUsers} to let somebody reach it for a reason of the
 * business, everybody who already worked on it for example. Such a person keeps the task whatever
 * happened to their groups since. What they get to see is the module's own detail view, so the
 * module decides how much of the task it shows them.
 *
 * <p>Of the visibilities below only {@link #everythingTheUserMayWorkOn(UserDetails)} carries that
 * reason. It is the view of everything a person has to do with, and the narrower ones stay what
 * their names say: what is addressed to somebody today, and what their groups may take.
 *
 * <p>Two of the values take tasks away again. {@code notInAssignees} turns the assignee reason
 * around, so the view holds what those users have not taken yet, which is how work still up for
 * grabs is described. {@code excludedCandidates} names users a task can keep out through its own
 * {@code excludedCandidateUsers}, which is how a workflow module enforces four eyes.
 *
 * <p>The exclusion cancels every reason but one. A user in {@code admittedUsers} sees the task
 * even if the same task excludes them. The four-eyes rule still holds. The workflow module should
 * never admit the first pair of eyes to the second task. And if the task did reach them, the
 * module's own security keeps the form closed. So the rule reads: the user is admitted, or they
 * are a candidate and not excluded.
 *
 * <p>An application built on the cockpit picks one of the visibilities below or writes its own, and
 * the controller carrying it needs nothing else.
 *
 * <p>The rule exists twice. {@code UserTaskService.buildUserTasksCriteria} writes it as a MongoDB
 * query, for the lists. {@link #letsThrough(TaskFacts)} writes it in Java, for the update streams.
 * They decide for every open browser tab at once, and would otherwise ask the database once per
 * tab. {@code TheVisibilityInMemoryAgreesWithTheQueryTest} keeps the two in line. It asks both
 * about many tasks and views and fails on the first difference. It also fails if the query reads
 * a field which {@link TaskFacts} does not carry.
 *
 * @param includeDanglingTasks Whether a task which addresses nobody is visible as well
 * @param notInAssignees Whether to leave out the tasks assigned to one of the {@code assignees},
 *        instead of showing them
 * @param assignees The user ids of the assignees, or {@code null}
 * @param candidateUsers The user ids of which a visible task names at least one as a candidate,
 *        or {@code null}
 * @param candidateGroups The group ids of which a visible task names at least one as a candidate,
 *        or {@code null}
 * @param excludedCandidates The user ids a task can keep out through its own
 *        {@code excludedCandidateUsers}, or {@code null}
 * @param admittedUsers The user ids of which a visible task admits at least one, or {@code null}
 */
public record UserTaskVisibility(
                                 boolean includeDanglingTasks,
                                 boolean notInAssignees,
                                 Collection<String> assignees,
                                 Collection<String> candidateUsers,
                                 Collection<String> candidateGroups,
                                 Collection<String> excludedCandidates,
                                 Collection<String> admittedUsers) {

  /**
   * Everything the user could take a hand in: their own tasks, the ones naming them or one of
   * their groups, the ones admitting them, and the ones addressed to nobody. A task naming the
   * user as excluded is left out, unless the same task admits them.
   *
   * @param user The user
   * @return The visibility
   */
  public static UserTaskVisibility everythingTheUserMayWorkOn(
      final UserDetails user) {

    return everythingTheUserMayWorkOn(user.getId(), user.getAuthorities());

  }

  /**
   * The same view as {@link #everythingTheUserMayWorkOn(UserDetails)} for a caller which holds
   * the user's id and groups instead of the user.
   *
   * @param userId The id of the user
   * @param usersGroups The groups of the user
   * @return The visibility
   */
  public static UserTaskVisibility everythingTheUserMayWorkOn(
      final String userId,
      final Collection<String> usersGroups) {

    return new UserTaskVisibility(
        true, false, List.of(userId), List.of(userId), usersGroups, List.of(userId), List.of(userId));

  }

  /**
   * What is the user's own: assigned to them, or naming them personally. Their groups do not
   * count here, neither do the tasks addressed to nobody, and neither does a task which only
   * admits them. This view says what is addressed to the person today.
   *
   * @param user The user
   * @return The visibility
   */
  public static UserTaskVisibility onlyWhatIsTheUsersOwn(
      final UserDetails user) {

    return new UserTaskVisibility(
        false, false, List.of(user.getId()), List.of(user.getId()), null, List.of(user.getId()), null);

  }

  /**
   * What the user's groups may take and the user has not taken yet, together with the tasks
   * addressed to nobody. A task the user has already claimed is gone from this view, which is
   * what makes it read as a pile of open work.
   *
   * <p>Being admitted to a task does not count here. This view says which work is theirs to take,
   * and a task which only lets somebody read it offers them nothing.
   *
   * @param user The user
   * @return The visibility
   */
  public static UserTaskVisibility whatTheUsersGroupsMayTake(
      final UserDetails user) {

    return new UserTaskVisibility(
        true, true, List.of(user.getId()), null, user.getAuthorities(), List.of(user.getId()), null);

  }

  /**
   * Every user task, whoever it addresses. Meant for the places which show what a workflow is up
   * to rather than what the reader has to do.
   *
   * @return The visibility which restricts nothing
   */
  public static UserTaskVisibility everyUserTask() {

    return new UserTaskVisibility(false, false, null, null, null, null, null);

  }

  /**
   * Whether this visibility lets the task through. It is the rule of
   * {@code UserTaskService.buildUserTasksCriteria}, for a list of every task, ended or not, and
   * it has to give the same answer.
   *
   * @param task The facts of the task
   * @return {@code true} if the task is visible
   */
  public boolean letsThrough(
      final TaskFacts task) {

    final var reasonsAnExclusionCancels = new java.util.ArrayList<Boolean>();
    final var reasonsNoExclusionCancels = new java.util.ArrayList<Boolean>();
    final var exclusions = new java.util.ArrayList<Boolean>();
    final var restrictionsOnTheAssignee = new java.util.ArrayList<Boolean>();

    if (isGiven(assignees)) {
      final var assigneeMatches = (task.assignee() != null) && assignees.contains(task.assignee().getId());
      if (notInAssignees) {
        restrictionsOnTheAssignee.add(!assigneeMatches);
      } else {
        reasonsAnExclusionCancels.add(assigneeMatches);
      }
    } else if (notInAssignees) {
      restrictionsOnTheAssignee.add(task.assignee() == null);
    }
    if (isGiven(candidateUsers)) {
      reasonsAnExclusionCancels.add(namesOneOf(task.candidateUsers(), candidateUsers));
    }
    if (isGiven(candidateGroups)) {
      reasonsAnExclusionCancels.add(
          idsOf(task.candidateGroups(), Group::getId).anyMatch(candidateGroups::contains));
    }
    if (isGiven(admittedUsers)) {
      reasonsNoExclusionCancels.add(namesOneOf(task.admittedUsers(), admittedUsers));
    }
    if (isGiven(excludedCandidates)) {
      exclusions.add(!namesOneOf(task.excludedCandidateUsers(), excludedCandidates));
    }

    if (restrictionsOnTheAssignee.isEmpty() && reasonsAnExclusionCancels.isEmpty() && reasonsNoExclusionCancels
        .isEmpty() && exclusions.isEmpty()) {
      return true;
    }
    if (includeDanglingTasks) {
      reasonsAnExclusionCancels.add(Boolean.TRUE.equals(task.dangling()));
    }

    final var reasonsToBeVisible = new java.util.ArrayList<Boolean>();
    if (!reasonsAnExclusionCancels.isEmpty() || !exclusions.isEmpty()) {
      final var notCancelled = exclusions.stream().allMatch(Boolean::booleanValue);
      final var aReason = reasonsAnExclusionCancels.isEmpty() || reasonsAnExclusionCancels.stream()
          .anyMatch(Boolean::booleanValue);
      reasonsToBeVisible.add(aReason && notCancelled);
    }
    reasonsToBeVisible.addAll(reasonsNoExclusionCancels);

    final var visible = reasonsToBeVisible.isEmpty() || reasonsToBeVisible.stream().anyMatch(Boolean::booleanValue);
    return visible && restrictionsOnTheAssignee.stream().allMatch(Boolean::booleanValue);

  }

  private static boolean isGiven(
      final Collection<String> values) {

    return (values != null) && !values.isEmpty();

  }

  private static boolean namesOneOf(
      final List<Person> people,
      final Collection<String> ids) {

    return idsOf(people, Person::getId).anyMatch(ids::contains);

  }

  private static <T> Stream<String> idsOf(
      final List<T> entries,
      final java.util.function.Function<T, String> id) {

    return entries == null
        ? Stream.empty()
        : entries.stream().filter(Objects::nonNull).map(id);

  }

  /**
   * What {@link #letsThrough(TaskFacts)} reads of a task, the workflow module of the task and who
   * made its latest change. The update streams read exactly these fields of a changed task from
   * the database. The workflow module and the initiator are not part of the visibility. The
   * update streams hand them to the browser with the wake-up call. {@code dangling} is the value stored in the document, which is what the query
   * compares, and not the one the task would compute from its fields now.
   *
   * @param id The id of the task
   * @param assignee The person the task is assigned to, or {@code null}
   * @param candidateUsers The users who may work on the task
   * @param candidateGroups The groups whose members may work on the task
   * @param excludedCandidateUsers The users kept out of the task
   * @param admittedUsers The users who may reach the task for a reason of the business
   * @param dangling Whether the task addresses nobody, as stored in the document
   * @param workflowModuleId The workflow module of the task
   * @param initiator Who made the latest change of the task: the id of a user, or the name the
   *        cockpit stores for the workflow system or for itself
   */
  public record TaskFacts(
                          String id,
                          Person assignee,
                          List<Person> candidateUsers,
                          List<Group> candidateGroups,
                          List<Person> excludedCandidateUsers,
                          List<Person> admittedUsers,
                          Boolean dangling,
                          String workflowModuleId,
                          String initiator) {

    /**
     * The facts of a task as it is now. The lists are copied, so a later change of the task does
     * not change them.
     *
     * @param task The task
     * @return The facts
     */
    public static TaskFacts of(
        final UserTask task) {

      return new TaskFacts(
          task.getId(), task.getAssignee(), copyOf(task.getCandidateUsers()), copyOf(
              task.getCandidateGroups()), copyOf(task.getExcludedCandidateUsers()), copyOf(
                  task.getAdmittedUsers()), task.isDangling(), task.getWorkflowModuleId(), task.getInitiator());

    }

    private static <T> List<T> copyOf(
        final List<T> entries) {

      return entries == null ? null : new java.util.ArrayList<>(entries);

    }

    /**
     * Whether somebody could see the task as it is described here and cannot see it after a
     * change. Who belongs to a group is not known here, so a group which is no longer a candidate
     * counts as a loss, although each of its members may have another reason left. A user who is
     * excluded now counts as one if they could have seen the task through a group.
     *
     * @param after The task after the change
     * @return {@code true} if somebody lost the sight of the task
     */
    public boolean somebodyLosesSightBy(
        final TaskFacts after) {

      final var openToAll = Boolean.TRUE.equals(dangling);
      final var openToAllAfterwards = Boolean.TRUE.equals(after.dangling);
      if (openToAll && !openToAllAfterwards) {
        return true;
      }
      if (!openToAllAfterwards && idsOf(candidateGroups, Group::getId)
          .anyMatch(group -> idsOf(after.candidateGroups, Group::getId).noneMatch(group::equals))) {
        return true;
      }
      if (Stream
          .of(assignee == null ? List.<Person>of() : List.of(assignee), candidateUsers, admittedUsers)
          .flatMap(people -> idsOf(people, Person::getId))
          .anyMatch(user -> isSeenByName(user) && !after.isSeenByName(user))) {
        return true;
      }
      final var seenThroughMoreThanNames = openToAll || idsOf(candidateGroups, Group::getId).findAny().isPresent();
      return seenThroughMoreThanNames && idsOf(after.excludedCandidateUsers, Person::getId)
          .filter(user -> !namesOneOf(excludedCandidateUsers, List.of(user)))
          .anyMatch(user -> !namesOneOf(after.admittedUsers, List.of(user)));

    }

    /** Whether the task shows itself to this user, whatever groups the user is in. */
    private boolean isSeenByName(
        final String userId) {

      final var user = List.of(userId);
      if (namesOneOf(admittedUsers, user)) {
        return true;
      }
      return !namesOneOf(excludedCandidateUsers, user) && (Boolean.TRUE.equals(
          dangling) || ((assignee != null) && userId.equals(assignee.getId())) || namesOneOf(candidateUsers, user));

    }

    /**
     * The names of the fields, which are the fields the update streams read.
     *
     * @return The names of the fields
     */
    public static List<String> fieldNames() {

      return Stream
          .of(TaskFacts.class.getRecordComponents())
          .map(java.lang.reflect.RecordComponent::getName)
          .toList();

    }

  }

}
