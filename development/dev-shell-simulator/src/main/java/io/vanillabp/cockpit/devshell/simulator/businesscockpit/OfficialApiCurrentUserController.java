package io.vanillabp.cockpit.devshell.simulator.businesscockpit;

import java.util.IllformedLocaleException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.vanillabp.cockpit.devshell.simulator.usermanagement.SignedInUser;
import io.vanillabp.cockpit.gui.api.v1.Group;
import io.vanillabp.cockpit.gui.api.v1.OfficialCurrentUserApi;
import io.vanillabp.cockpit.gui.api.v1.User;
import io.vanillabp.cockpit.gui.api.v1.UserLanguageChoice;
import io.vanillabp.cockpit.support.security.usercontext.GroupHierarchyResolver;
import io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService;

/**
 * Answers who is signed in, {@code GET /official-api/gui/api/v1/app/current-user}, the way the cockpit
 * answers it at {@code /gui/api/v1/app/current-user}. A workflow module asks it with the generated
 * client of the official GUI API and the user's cookie, for example to tell whether another user
 * claimed a task. So it gets the same answer from the simulator as from the cockpit.
 */
@RestController
@RequestMapping("/official-api/gui/api/v1")
public class OfficialApiCurrentUserController implements OfficialCurrentUserApi {

  private final SignedInUser signedInUser;

  private final UserDirectoryService userDirectory;

  private final WorkflowModuleService workflowModuleService;

  /** The language each user picked, gone when the simulator stops. */
  private final Map<String, String> languages = new ConcurrentHashMap<>();

  /**
   * Creates the controller. Spring creates it, nobody else does.
   *
   * @param signedInUser Reads the user from the login cookie
   * @param userDirectory The made-up users, with their names and groups
   * @param workflowModuleService The registered workflow modules, with their group hierarchies
   */
  public OfficialApiCurrentUserController(
      final SignedInUser signedInUser,
      final UserDirectoryService userDirectory,
      final WorkflowModuleService workflowModuleService) {

    this.signedInUser = signedInUser;
    this.userDirectory = userDirectory;
    this.workflowModuleService = workflowModuleService;

  }

  /**
   * The user signed in, with the groups of the configuration completed by the group hierarchies
   * of all registered workflow modules, as the cockpit does it. If nobody is signed in, the simulator
   * answers 401, as the cockpit does. A user interface which misses the 401 then fails in the dev
   * shell already. A user who is no longer in the configuration counts as nobody.
   *
   * @return The user signed in, or 401
   */
  @Override
  public ResponseEntity<User> currentUser() {

    final var userFound = signedInUser
        .id()
        .flatMap(userDirectory::getUser);
    if (userFound.isEmpty()) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    final var user = userFound.get();
    final var groups = GroupHierarchyResolver
        .resolveGroups(workflowModuleService.getGroupHierarchies(), user.getAuthorities())
        .stream()
        // the cockpit of the module container shows a group by its id, and so does the simulator
        .map(group -> new Group()
            .id(group)
            .display(group))
        .toList();

    return ResponseEntity.ok(new User()
        .id(user.getId())
        .email(user.getEmail())
        .display(user.getDisplay())
        .displayShort(user.getDisplayShort())
        .groups(groups)
        .language(languages.get(user.getId())));

  }

  /**
   * Keeps the language the user signed in picked, with the rule of the cockpit: a language tag, or
   * {@code null} to take the choice back. The simulator sends no e-mails, so the language is only
   * returned with the user. {@code UserLanguage} of the cockpit holds the same rule.
   *
   * @param userLanguageChoice The language picked
   * @return 204, 400 if the value is no language tag, or 401 if nobody is signed in
   */
  @Override
  public ResponseEntity<Void> setLanguageOfCurrentUser(
      final UserLanguageChoice userLanguageChoice) {

    final var user = signedInUser
        .id()
        .flatMap(userDirectory::getUser);
    if (user.isEmpty()) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    if (userLanguageChoice.getLanguage() == null) {
      languages.remove(user.get().getId());
      return ResponseEntity.noContent().build();
    }

    final Locale language;
    try {
      language = new Locale.Builder().setLanguageTag(userLanguageChoice.getLanguage()).build();
    } catch (IllformedLocaleException e) {
      return ResponseEntity.badRequest().build();
    }
    if ((language.getLanguage().length() != 2) && (language.getLanguage().length() != 3)) {
      return ResponseEntity.badRequest().build();
    }
    languages.put(user.get().getId(), language.toLanguageTag());
    return ResponseEntity.noContent().build();

  }

}
