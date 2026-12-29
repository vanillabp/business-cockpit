package io.vanillabp.cockpit.workflowlist;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.users.model.Group;
import io.vanillabp.cockpit.users.model.Person;
import io.vanillabp.cockpit.workflowlist.model.Workflow;

/**
 * Which workflows one view of the cockpit lets a user reach. The list of that view is built from
 * it, and so is every request for a single workflow. So a request for an id the list would not
 * have shown is answered as unknown, and nobody gets past the list that way.
 *
 * <p>A workflow is visible once it names one of the {@code accessibleToUsers} or one of the
 * {@code accessibleToGroups}. A collection left null or empty drops its reason. It does not widen
 * the view. A visibility which names nobody restricts nothing, and {@link #everyWorkflow()} is the
 * name for that case. {@code includeDanglingWorkflows} decides what happens to a workflow which
 * names neither users nor groups. Once it is set, such a workflow counts as open to everybody.
 *
 * <p>The values a workflow is matched against are what its {@code @WorkflowDetailsProvider}
 * reported, so an application built on the cockpit answers here with whatever it told the cockpit
 * back then.
 *
 * <p>The rule exists twice, as the query of {@code WorkflowlistService.buildWorkflowlistCriteria}
 * and as {@link #letsThrough(WorkflowFacts)} for the update streams.
 * {@code TheVisibilityInMemoryAgreesWithTheQueryTest} keeps the two in line, the same way it does
 * for {@code UserTaskVisibility}.
 *
 * @param includeDanglingWorkflows Whether a workflow which names neither users nor groups is
 *        visible as well
 * @param accessibleToUsers The user ids of which a visible workflow names at least one, or
 *        {@code null}
 * @param accessibleToGroups The group ids of which a visible workflow names at least one, or
 *        {@code null}
 */
public record WorkflowVisibility(
                                 boolean includeDanglingWorkflows,
                                 Collection<String> accessibleToUsers,
                                 Collection<String> accessibleToGroups) {

  /**
   * The workflows addressed to the user, either by name or through one of their groups, plus the
   * ones which address nobody and are therefore open to everybody.
   *
   * @param user The user
   * @return The visibility
   */
  public static WorkflowVisibility workflowsAddressedTo(
      final UserDetails user) {

    return new WorkflowVisibility(true, List.of(user.getId()), user.getAuthorities());

  }

  /**
   * Every workflow, whoever it addresses.
   *
   * @return The visibility which restricts nothing
   */
  public static WorkflowVisibility everyWorkflow() {

    return new WorkflowVisibility(false, null, null);

  }

  /**
   * Whether this visibility lets the workflow through. It is the rule of
   * {@code WorkflowlistService.buildWorkflowlistCriteria}, for a list of every workflow, ended or
   * not, and it has to give the same answer.
   *
   * @param workflow The facts of the workflow
   * @return {@code true} if the workflow is visible
   */
  public boolean letsThrough(
      final WorkflowFacts workflow) {

    final var reasons = new java.util.ArrayList<Boolean>();
    if ((accessibleToUsers != null) && !accessibleToUsers.isEmpty()) {
      reasons.add(idsOf(workflow.accessibleToUsers(), Person::getId)
          .anyMatch(accessibleToUsers::contains));
    }
    if ((accessibleToGroups != null) && !accessibleToGroups.isEmpty()) {
      reasons.add(idsOf(workflow.accessibleToGroups(), Group::getId)
          .anyMatch(accessibleToGroups::contains));
    }
    if (reasons.isEmpty()) {
      return true;
    }
    if (includeDanglingWorkflows) {
      reasons.add(Boolean.TRUE.equals(workflow.dangling()));
    }
    return reasons.stream().anyMatch(Boolean::booleanValue);

  }

  private static <T> Stream<String> idsOf(
      final List<T> entries,
      final java.util.function.Function<T, String> id) {

    return entries == null
        ? Stream.empty()
        : entries.stream().filter(Objects::nonNull).map(id);

  }

  /**
   * What {@link #letsThrough(WorkflowFacts)} reads of a workflow, the workflow module of the
   * workflow and who made its latest change. The update streams read exactly these fields of a
   * changed workflow from the database. The workflow module and the initiator are not part of the
   * visibility. The update streams hand them to the browser with the wake-up call. {@code dangling} is the value stored in the document, which is
   * what the query compares.
   *
   * @param id The id of the workflow
   * @param accessibleToUsers The users the workflow is accessible to
   * @param accessibleToGroups The groups the workflow is accessible to
   * @param dangling Whether the workflow names neither users nor groups
   * @param workflowModuleId The workflow module of the workflow
   * @param initiatorOfLatestChange Who made the latest change of the workflow: the id of a user,
   *        or the name the cockpit stores for the workflow system or for itself
   */
  public record WorkflowFacts(
                              String id,
                              List<Person> accessibleToUsers,
                              List<Group> accessibleToGroups,
                              Boolean dangling,
                              String workflowModuleId,
                              String initiatorOfLatestChange) {

    /**
     * The facts of a workflow as it is now. The lists are copied, so a later change of the workflow
     * does not change them.
     *
     * @param workflow The workflow
     * @return The facts
     */
    public static WorkflowFacts of(
        final Workflow workflow) {

      return new WorkflowFacts(
          workflow.getId(), copyOf(workflow.getAccessibleToUsers()), copyOf(
              workflow.getAccessibleToGroups()), workflow.isDangling(), workflow.getWorkflowModuleId(), workflow
                  .getInitiatorOfLatestChange());

    }

    private static <T> List<T> copyOf(
        final List<T> entries) {

      return entries == null ? null : new java.util.ArrayList<>(entries);

    }

    /**
     * Whether somebody could see the workflow as it is described here and cannot see it after a
     * change. Who belongs to a group is not known here, so a group which lost its access counts as
     * a loss, although each of its members may have another reason left.
     *
     * @param after The workflow after the change
     * @return {@code true} if somebody lost the sight of the workflow
     */
    public boolean somebodyLosesSightBy(
        final WorkflowFacts after) {

      if (Boolean.TRUE.equals(after.dangling)) {
        return false;
      }
      return Boolean.TRUE.equals(dangling) || idsOf(accessibleToUsers, Person::getId)
          .anyMatch(user -> idsOf(after.accessibleToUsers, Person::getId).noneMatch(user::equals)) || idsOf(
              accessibleToGroups, Group::getId)
              .anyMatch(group -> idsOf(after.accessibleToGroups, Group::getId).noneMatch(group::equals));

    }

    /**
     * The names of the fields, which are the fields the update streams read.
     *
     * @return The names of the fields
     */
    public static List<String> fieldNames() {

      return Stream
          .of(WorkflowFacts.class.getRecordComponents())
          .map(java.lang.reflect.RecordComponent::getName)
          .toList();

    }

  }

}
