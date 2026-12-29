package io.vanillabp.cockpit.workflowlist.api;

import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.workflowlist.WorkflowVisibility;

/**
 * A list of workflows, asked which workflows it may show a user. An update stream asks every list when
 * it opens. So it tells its browser about the workflows of all lists, also when another instance of
 * the cockpit answers them.
 */
public interface WorkflowListView {

  /**
   * The workflows this list may show the user.
   *
   * @param user The user
   * @return The view
   */
  WorkflowVisibility viewOf(
      UserDetails user);

}
