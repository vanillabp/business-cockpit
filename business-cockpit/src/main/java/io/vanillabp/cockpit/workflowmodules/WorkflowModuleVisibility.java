package io.vanillabp.cockpit.workflowmodules;

import java.util.Collection;

import io.vanillabp.cockpit.support.security.usercontext.UserDetails;

/**
 * Which workflow modules one view of the cockpit lets a user reach. The module list is built from
 * it and so is the request naming a single module, so a module kept out of the list cannot be
 * opened by its id either.
 *
 * <p>A module registers the groups it is accessible to, and it is visible to the members of those
 * groups. Passing null instead of the user's groups drops this restriction.
 *
 * <p>A module which registered no groups at all, or an empty list, is called dangling. Nobody said
 * who may see such a module, so it is hidden unless the view asks for it with
 * {@code includeDanglingWorkflowModules}. {@link #everyWorkflowModule()} is the name for a view
 * which lets every module through, dangling ones included.
 *
 * <p>This decides the module list and nothing else. The tasks and workflows of a module carry their
 * own visibility, so a user kept out of a module can still meet what that module reported.
 *
 * @param accessibleToGroups The groups whose modules are let through, or {@code null} to let every
 *     module through which names groups
 * @param includeDanglingWorkflowModules {@code Boolean.TRUE} to let the dangling modules through
 *     as well. {@code null} counts as {@code false}
 */
public record WorkflowModuleVisibility(
                                       Collection<String> accessibleToGroups,
                                       Boolean includeDanglingWorkflowModules) {

  /**
   * The visibility of a view which leaves the dangling modules out.
   *
   * @param accessibleToGroups The groups whose modules are let through, or {@code null} to let every
   *     module through which names groups
   */
  public WorkflowModuleVisibility(
      final Collection<String> accessibleToGroups) {

    this(accessibleToGroups, null);

  }

  /**
   * The modules registered for one of the user's groups. Dangling modules are left out.
   *
   * @param user The user whose groups decide
   * @return The visibility for that user
   */
  public static WorkflowModuleVisibility modulesAddressedTo(
      final UserDetails user) {

    return new WorkflowModuleVisibility(user.getAuthorities());

  }

  /**
   * Every registered workflow module, whichever groups it named, and also the ones which named
   * none.
   *
   * @return The visibility which lets every module through
   */
  public static WorkflowModuleVisibility everyWorkflowModule() {

    return new WorkflowModuleVisibility(null, Boolean.TRUE);

  }

  /**
   * Whether the dangling modules are let through.
   *
   * @return {@code true} only if {@code includeDanglingWorkflowModules} is {@code Boolean.TRUE}
   */
  public boolean letsDanglingWorkflowModulesThrough() {

    return Boolean.TRUE.equals(includeDanglingWorkflowModules);

  }

}
