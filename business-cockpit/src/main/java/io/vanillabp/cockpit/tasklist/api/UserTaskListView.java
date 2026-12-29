package io.vanillabp.cockpit.tasklist.api;

import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility;

/**
 * A list of user tasks, asked which tasks it may show a user. An update stream asks every list when
 * it opens. So it tells its browser about the tasks of all lists, also when another instance of
 * the cockpit answers them.
 */
public interface UserTaskListView {

  /**
   * The tasks this list may show the user.
   *
   * @param user The user
   * @return The view
   */
  UserTaskVisibility viewOf(
      UserDetails user);

}
