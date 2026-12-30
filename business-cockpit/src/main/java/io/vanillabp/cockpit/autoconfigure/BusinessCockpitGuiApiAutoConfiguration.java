package io.vanillabp.cockpit.autoconfigure;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Import;

import io.vanillabp.cockpit.config.MicroserviceProxyConfiguration;
import io.vanillabp.cockpit.config.web.AModuleDecidesAboutItsFrames;
import io.vanillabp.cockpit.config.web.GuiApiContentSecurityPolicy;
import io.vanillabp.cockpit.config.web.GuiApiRequestBodyLimit;
import io.vanillabp.cockpit.config.web.JsonConfiguration;
import io.vanillabp.cockpit.config.web.SpaNoHandlerFoundExceptionHandler;
import io.vanillabp.cockpit.exceptions.RestfulExceptionHandler;
import io.vanillabp.cockpit.gui.api.v1.CloseUpdateStreamsAtLogout;
import io.vanillabp.cockpit.gui.api.v1.CurrentUserApiController;
import io.vanillabp.cockpit.gui.api.v1.LoginApiController;
import io.vanillabp.cockpit.gui.api.v1.UpdateStreams;
import io.vanillabp.cockpit.gui.api.v1.UserRightsApiController;
import io.vanillabp.cockpit.gui.api.v1.UserSettingsApiController;
import io.vanillabp.cockpit.history.api.v1.HistoryGuiApiMapperImpl;
import io.vanillabp.cockpit.notification.api.v1.NotificationConfigGuiApiController;
import io.vanillabp.cockpit.support.security.usercontext.UserContextConfiguration;
import io.vanillabp.cockpit.support.usertask.BcUserTaskExceptionHandler;
import io.vanillabp.cockpit.tasklist.api.UserTaskStreamAudience;
import io.vanillabp.cockpit.tasklist.api.v1.TasklistGuiApiMapperImpl;
import io.vanillabp.cockpit.users.UserDocumentsWithATypeHintKey;
import io.vanillabp.cockpit.users.UserLanguage;
import io.vanillabp.cockpit.users.UserSettings;
import io.vanillabp.cockpit.workflowlist.api.WorkflowStreamAudience;
import io.vanillabp.cockpit.workflowlist.api.v1.WorkflowListGuiApiMapperImpl;
import io.vanillabp.cockpit.workflowmodules.api.v1.WorkflowModulesGuiApiMapperImpl;

/**
 * What the user interface talks to: the endpoints of the GUI API which are the same for every
 * cockpit, the JSON format they answer in, the fallback which answers a deep link with the
 * application shell, the proxy which forwards a request for a workflow module's own screens, and
 * the update streams which tell an open browser about the changes that concern its person, the
 * Content Security Policy every answer of the GUI API carries, and the largest body it reads.
 * <p>
 * The answers to the exceptions of a user task come from {@code support}, so a controller of the
 * application which throws one of them answers like a workflow module does.
 * <p>
 * The three list endpoints are not here. Which tasks, workflows and modules a user may see is the
 * one question the library does not answer, so an application subclasses the abstract controllers
 * and registers those itself. The mappers below are what those subclasses need.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = Type.SERVLET)
@Import({
    AModuleDecidesAboutItsFrames.class, BcUserTaskExceptionHandler.class, CloseUpdateStreamsAtLogout.class, CurrentUserApiController.class, GuiApiContentSecurityPolicy.class, GuiApiRequestBodyLimit.class, HistoryGuiApiMapperImpl.class, JsonConfiguration.class, LoginApiController.class, MicroserviceProxyConfiguration.class, MicroserviceProxyConfiguration.EncodedSlashesInTomcat.class, NotificationConfigGuiApiController.class, RestfulExceptionHandler.class, SpaNoHandlerFoundExceptionHandler.class, TasklistGuiApiMapperImpl.class, UpdateStreams.class, UserContextConfiguration.class, UserDocumentsWithATypeHintKey.class, UserLanguage.class, UserSettings.class, UserSettingsApiController.class, UserRightsApiController.class, UserTaskStreamAudience.class, WorkflowListGuiApiMapperImpl.class, WorkflowStreamAudience.class, WorkflowModulesGuiApiMapperImpl.class
})
public class BusinessCockpitGuiApiAutoConfiguration {

  /**
   * Called by Spring Boot. Everything this configuration adds comes from its annotations.
   */
  public BusinessCockpitGuiApiAutoConfiguration() {

  }

}
