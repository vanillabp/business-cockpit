package io.vanillabp.cockpit.workflowmodules.api.v1;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.workflowmodules.WorkflowModuleVisibility;

/**
 * The module list of the delivered application, holding the modules registered for one of the
 * user's groups. A module which registered no group at all is in nobody's list, and it cannot be
 * fetched by its id either.
 */
@RestController("workflowModulesGuiApiController")
@RequestMapping(path = "/gui/api/v1")
public class GuiApiController extends AbstractWorkflowModulesGuiApiController {

  /**
   * Called by Spring, which finds this controller by its component scan and creates it.
   */
  public GuiApiController() {
  }

  @Override
  protected WorkflowModuleVisibility workflowModulesVisibleTo(
      final UserDetails currentUser) {

    return WorkflowModuleVisibility.modulesAddressedTo(currentUser);

  }

}
