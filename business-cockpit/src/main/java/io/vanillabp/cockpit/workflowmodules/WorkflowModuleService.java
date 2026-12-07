package io.vanillabp.cockpit.workflowmodules;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.messaging.Message;
import org.springframework.data.mongodb.core.messaging.Subscription;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import com.mongodb.client.model.changestream.ChangeStreamDocument;

import io.vanillabp.cockpit.mongo.changestreams.ChangeStreamUtils;
import io.vanillabp.cockpit.mongo.changestreams.OperationType;
import io.vanillabp.cockpit.util.microserviceproxy.MicroserviceProxyRegistry;
import io.vanillabp.cockpit.workflowmodules.model.GroupHierarchy;
import io.vanillabp.cockpit.workflowmodules.model.WorkflowModule;
import io.vanillabp.cockpit.workflowmodules.model.WorkflowModuleRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

/**
 * Keeps the registrations of the workflow modules. A module registers itself when it starts, and
 * the cockpit needs the registration to pass GUI requests on to the module and to resolve the
 * groups of a user.
 */
@Service
public class WorkflowModuleService {

  private static final Logger logger = LoggerFactory.getLogger(WorkflowModuleService.class);

  /** How long the start of the application waits for the change stream to run. */
  private static final Duration STREAM_STARTS_WITHIN = Duration.ofSeconds(10);

  /** The field of a stored module which names the groups it is accessible to. */
  private static final String ACCESSIBLE_TO_GROUPS = "accessibleToGroups";

  /** The first of these groups. It exists only if the module names at least one group. */
  private static final String FIRST_GROUP = ACCESSIBLE_TO_GROUPS
      + ".0";

  /** Creates the service. Spring fills the fields. */
  public WorkflowModuleService() {
  }

  @Autowired
  private WorkflowModuleRepository workflowModules;

  @Autowired
  private MongoTemplate mongoTemplate;

  @Autowired
  private MicroserviceProxyRegistry microserviceProxyRegistry;

  @Autowired
  private ChangeStreamUtils changeStreamUtils;

  private Subscription registrationsSubscription;

  /**
   * Loads every stored workflow module on startup. It fills the cache of group hierarchies and
   * registers a proxy for each module, so requests can be passed on before any module registers
   * again.
   * <p>
   * A stored module which cannot be routed is passed over with an error in the log, and the
   * cockpit starts all the same. Its users lose that one module until it registers again with a
   * valid id and URI, while the other modules keep working.
   */
  @PostConstruct
  public void registerProxiesForWorkflowModules() {

    workflowModules
        .findAll()
        .forEach(this::applyStoredRegistration);

  }

  /**
   * Starts to watch the stored registrations once the application has started. A cockpit with
   * several nodes stores a registration on the node which received it, and every other node keeps
   * the group hierarchies and the routes in its own memory. Watching the collection is how they
   * learn a new module, a moved URI, a changed hierarchy or a deleted module without a restart.
   * <p>
   * The startup has read every stored module already. A registration stored between that read and
   * the start of the stream would be missed, so everything stored is read once more as soon as the
   * stream runs.
   *
   * @param event The event which says the application has started
   */
  @EventListener
  public void watchTheStoredRegistrations(
      final ApplicationStartedEvent event) {

    // an update brings the whole document, because only the whole document says what is stored
    registrationsSubscription = changeStreamUtils.subscribe(
        WorkflowModule.class,
        true,
        this::applyChangedRegistration,
        OperationType.INSERT,
        OperationType.UPDATE,
        OperationType.DELETE);
    try {
      if (!registrationsSubscription.await(STREAM_STARTS_WITHIN)) {
        logger.warn(
            "The change stream of the workflow modules did not start within {}. A registration "
                + "another node stores until it starts reaches this node at its next restart only.",
            STREAM_STARTS_WITHIN);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return;
    }
    registerProxiesForWorkflowModules();

  }

  /**
   * Nothing is caught here. A failure is reported by {@code ChangeStreamUtils}, which names the
   * document, and the stream keeps running.
   */
  private void applyChangedRegistration(
      final Message<ChangeStreamDocument<Document>, WorkflowModule> message) {

    final var raw = message.getRaw();
    if ((raw != null) && OperationType.DELETE.getMongoTypes().contains(raw.getOperationTypeString())) {
      forgetDeletedRegistration(raw.getDocumentKey().get("_id").asString().getValue());
      return;
    }
    final var stored = message.getBody();
    if (stored == null) {
      // the document was deleted before its change could be looked up
      return;
    }
    applyStoredRegistration(stored);

  }

  /**
   * A registration is deleted only by hand, in the database. Without this, the node would keep the
   * route and the hierarchy of the module until its next restart. A module which registers again
   * gets both back.
   */
  private void forgetDeletedRegistration(
      final String id) {

    GroupHierarchyService.removeGroupHierarchy(id);
    microserviceProxyRegistry.unregisterMicroservice(id);

  }

  /**
   * Stops watching the stored registrations. Called by Spring when the application stops.
   */
  @PreDestroy
  public void stopWatchingTheStoredRegistrations() {

    if (registrationsSubscription != null) {
      changeStreamUtils.unsubscribe(registrationsSubscription);
    }

  }

  /**
   * Makes what is stored for a workflow module effective on this node: its group hierarchy and
   * the route to it. A route which cannot be built is logged, and the module has no route.
   */
  private void applyStoredRegistration(
      final WorkflowModule workflowModule) {

    GroupHierarchyService.putGroupHierarchy(
        workflowModule.getId(),
        WhatARegistrationMustSay.groupHierarchyOf(workflowModule.getGroupHierarchy()));

    final var wrongId = WhatARegistrationMustSay.whatIsWrongWithTheId(workflowModule.getId());
    final var wrongUri = WhatARegistrationMustSay.whatIsWrongWithTheUri(workflowModule.getUri());
    if ((wrongId != null) || (wrongUri != null)) {
      logger.error(
          "The stored workflow module '{}' has no route, so the cockpit cannot pass requests on to it: {}. "
              + "It gets one when it registers again with a valid id and URI.",
          workflowModule.getId(),
          wrongId != null ? wrongId : wrongUri);
      return;
    }
    try {
      microserviceProxyRegistry.registerMicroservice(workflowModule.getId(), workflowModule.getUri());
    } catch (RuntimeException e) {
      logger.error(
          "The stored workflow module '{}' has no route, so the cockpit cannot pass requests on to it. "
              + "It gets one when it registers again with a valid id and URI.",
          workflowModule.getId(),
          e);
    }

  }

  /**
   * Stores the registration of a workflow module, or updates the one stored before. If another
   * cockpit node writes the same module at the same time, the registration is applied once more
   * on top of what that node wrote. This holds for the first registration of a module too.
   *
   * @param id The id of the workflow module
   * @param uri Where the module answers the cockpit's calls
   * @param taskProviderApiUriPath The path below the URI serving the user-task provider API
   * @param workflowProviderApiUriPath The path below the URI serving the workflow provider API
   * @param accessibleToGroups The groups which may see the module, none to hide it from every user
   * @param groupHierarchy For each group, the groups it stands for
   * @return Whether anything had to be written. A registration which repeats what is already
   *         stored leaves the document untouched
   * @throws io.vanillabp.cockpit.exceptions.BcInvalidRequestException if the id or the URI cannot
   *         become a route. Nothing is stored then.
   */
  public boolean registerOrUpdateWorkflowModule(
      final String id,
      final String uri,
      final String taskProviderApiUriPath,
      final String workflowProviderApiUriPath,
      final List<String> accessibleToGroups,
      final Map<String, Collection<String>> groupHierarchy) {

    final var checkedGroupHierarchy = WhatARegistrationMustSay.withoutNullTargets(groupHierarchy);
    return register(id, uri, taskProviderApiUriPath, workflowProviderApiUriPath, accessibleToGroups,
        stored -> checkedGroupHierarchy);

  }

  /**
   * Stores the registration of a workflow module which cannot say anything about its group
   * hierarchy, and keeps the hierarchy stored before. Version 1 of the BPMS API has no field for
   * it. During a rolling update an old instance of a module may still register over version 1,
   * while a new one registers over version 1.1 with a hierarchy. The old instance must not delete
   * what the new one stored. Apart from that it works like
   * {@link #registerOrUpdateWorkflowModule(String, String, String, String, List, Map)}.
   *
   * @param id The id of the workflow module
   * @param uri Where the module answers the cockpit's calls
   * @param taskProviderApiUriPath The path below the URI serving the user-task provider API
   * @param workflowProviderApiUriPath The path below the URI serving the workflow provider API
   * @param accessibleToGroups The groups which may see the module, none to hide it from every user
   * @return Whether anything had to be written
   * @throws io.vanillabp.cockpit.exceptions.BcInvalidRequestException if the id or the URI cannot
   *         become a route. Nothing is stored then.
   */
  public boolean registerOrUpdateWorkflowModuleKeepingItsGroupHierarchy(
      final String id,
      final String uri,
      final String taskProviderApiUriPath,
      final String workflowProviderApiUriPath,
      final List<String> accessibleToGroups) {

    return register(id, uri, taskProviderApiUriPath, workflowProviderApiUriPath, accessibleToGroups,
        stored -> WhatARegistrationMustSay.groupHierarchyOf(stored.getGroupHierarchy()));

  }

  /**
   * @param groupHierarchyFor The hierarchy to store, taken from the module as it is stored now
   */
  private boolean register(
      final String id,
      final String uri,
      final String taskProviderApiUriPath,
      final String workflowProviderApiUriPath,
      final List<String> accessibleToGroups,
      final Function<WorkflowModule, Map<String, Collection<String>>> groupHierarchyFor) {

    WhatARegistrationMustSay.checkIdAndUri(id, uri);

    try {
      return updateWorkflowModule(id, uri, taskProviderApiUriPath, workflowProviderApiUriPath,
          accessibleToGroups, groupHierarchyFor);
    } catch (OptimisticLockingFailureException | DuplicateKeyException e) {
      // another node registered the same module concurrently: read the now current state and
      // apply the registration once more. If the module was not stored yet, both nodes insert,
      // and the second insert fails with a duplicate key instead of a version conflict.
      return updateWorkflowModule(id, uri, taskProviderApiUriPath, workflowProviderApiUriPath,
          accessibleToGroups, groupHierarchyFor);
    }

  }

  /**
   * @return Whether anything had to be written. A registration which repeats what is already
   *         stored leaves the document untouched
   */
  private boolean updateWorkflowModule(
      final String id,
      final String uri,
      final String taskProviderApiUriPath,
      final String workflowProviderApiUriPath,
      final List<String> accessibleToGroups,
      final Function<WorkflowModule, Map<String, Collection<String>>> groupHierarchyFor) {

    final var workflowModule = workflowModules
        .findById(id)
        .orElseGet(() -> WorkflowModule.withId(id));
    final var groupHierarchy = groupHierarchyFor.apply(workflowModule);

    if (!hasChanged(workflowModule, uri, taskProviderApiUriPath, workflowProviderApiUriPath,
        accessibleToGroups, groupHierarchy)) {
      return false;
    }

    workflowModule.setUri(uri);
    workflowModule.setTaskProviderApiUriPath(taskProviderApiUriPath);
    workflowModule.setWorkflowProviderApiUriPath(workflowProviderApiUriPath);
    workflowModule.setAccessibleToGroups(accessibleToGroups);
    final var modelGroupHierarchy = Optional
        .ofNullable(groupHierarchy)
        .map(hierarchy -> hierarchy
            .entrySet()
            .stream()
            .map(entry -> new GroupHierarchy(entry.getKey(), new LinkedList<>(entry.getValue())))
            .toList())
        .orElse(null);
    workflowModule.setGroupHierarchy(modelGroupHierarchy);

    final var saved = workflowModules.save(workflowModule);
    warnIfHiddenFromEveryUser(saved);

    // only what is stored is made effective, so a failed save leaves this node as it was
    GroupHierarchyService.putGroupHierarchy(saved.getId(), groupHierarchy);
    microserviceProxyRegistry.registerMicroservice(
        saved.getId(),
        saved.getUri());

    return true;

  }

  /**
   * A module which names no groups is dangling and hidden from every user. Most often its
   * developer simply forgot the bean, so the log says which bean to add. A repeated registration
   * which changes nothing is not stored and not logged again, so the warning shows once per change
   * and not at every start of the module.
   */
  private static void warnIfHiddenFromEveryUser(
      final WorkflowModule workflowModule) {

    final var groups = workflowModule.getAccessibleToGroups();
    if ((groups != null) && !groups.isEmpty()) {
      return;
    }
    logger.warn(
        "The workflow module '{}' registered without any group it is accessible to, so it is hidden "
            + "from every user and no user can load its forms. Add a bean which implements "
            + "WorkflowModuleDetailsProvider to the workflow module and name the groups in "
            + "getAccessibleToGroups(): every candidate group of its user tasks and every group "
            + "which may see its cases.",
        workflowModule.getId());

  }

  private boolean hasChanged(
      final WorkflowModule workflowModule,
      final String uri,
      final String taskProviderApiUriPath,
      final String workflowProviderApiUriPath,
      final List<String> accessibleToGroups,
      final Map<String, Collection<String>> groupHierarchy) {

    if ((uri == null) && (workflowModule.getUri() != null)) return true;
    if ((uri != null) && (workflowModule.getUri() == null)) return true;
    if ((uri != null) && !uri.equals(workflowModule.getUri())) return true;
    if ((taskProviderApiUriPath == null) && (workflowModule.getTaskProviderApiUriPath() != null)) return true;
    if ((taskProviderApiUriPath != null) && (workflowModule.getTaskProviderApiUriPath() == null)) return true;
    if ((taskProviderApiUriPath != null) && !taskProviderApiUriPath.equals(workflowModule.getTaskProviderApiUriPath()))
      return true;
    if ((workflowProviderApiUriPath == null) && (workflowModule.getWorkflowProviderApiUriPath() != null)) return true;
    if ((workflowProviderApiUriPath != null) && (workflowModule.getWorkflowProviderApiUriPath() == null)) return true;
    if ((workflowProviderApiUriPath != null) && !workflowProviderApiUriPath
        .equals(workflowModule.getWorkflowProviderApiUriPath()))
      return true;
    if ((accessibleToGroups == null) && (workflowModule.getAccessibleToGroups() != null)) return true;
    if ((accessibleToGroups != null) && (workflowModule.getAccessibleToGroups() == null)) return true;
    if ((accessibleToGroups != null) && !accessibleToGroups.equals(workflowModule.getAccessibleToGroups())) return true;
    if (!Objects.equals(
        asComparableHierarchy(groupHierarchy),
        asComparableHierarchy(workflowModule.getGroupHierarchy())))
      return true;
    return false;

  }

  /**
   * A registration brings the hierarchy as a map, and the document keeps it as a list of
   * entries. Both have to be brought into one shape before they can be compared. Otherwise
   * every re-registration of a module with a hierarchy would look like a change and would
   * rewrite the document.
   */
  private static Map<String, List<String>> asComparableHierarchy(
      final Map<String, Collection<String>> groupHierarchy) {

    if (groupHierarchy == null) {
      return null;
    }
    return groupHierarchy
        .entrySet()
        .stream()
        .collect(Collectors.toMap(Map.Entry::getKey, entry -> List.copyOf(entry.getValue())));

  }

  private static Map<String, List<String>> asComparableHierarchy(
      final List<GroupHierarchy> groupHierarchy) {

    // read the way the startup reads it, so a stored document with a target which is null can
    // still be replaced by a registration
    return asComparableHierarchy(WhatARegistrationMustSay.groupHierarchyOf(groupHierarchy));

  }

  /**
   * One workflow module by its id, with nobody asked whether the caller may see it. Used where
   * the cockpit needs the registration itself, for instance to route a proxied request.
   * Everything answering a person goes through the overload taking a
   * {@link WorkflowModuleVisibility}.
   *
   * @param id The id of the workflow module
   * @return The module, or {@code null} when there is none or the id is {@code null}
   */
  public WorkflowModule getWorkflowModule(
      final String id) {

    if (id == null) {
      return null;
    }
    return workflowModules
        .findById(id)
        .orElse(null);

  }

  /**
   * The module of that id which the given visibility lets through, or {@code null} when there is
   * none. The visibility goes into the query the same way it goes into the query behind the list,
   * so the two cannot drift apart.
   *
   * @param visibility Which modules the caller may reach
   * @param id The id of the workflow module
   * @return The module, or {@code null}
   */
  public WorkflowModule getWorkflowModule(
      final WorkflowModuleVisibility visibility,
      final String id) {

    if (id == null) {
      return null;
    }
    return mongoTemplate.findOne(
        Query.query(new Criteria().andOperator(
            Criteria.where("_id").is(id),
            modulesLetThroughBy(visibility))),
        WorkflowModule.class);

  }

  /**
   * The modules the given visibility lets through, for the module list of the GUI.
   *
   * @param visibility Which modules the caller may reach
   * @return The modules, in no particular order
   */
  public List<WorkflowModule> getWorkflowModules(
      final WorkflowModuleVisibility visibility) {

    return mongoTemplate.find(
        Query.query(modulesLetThroughBy(visibility)),
        WorkflowModule.class);

  }

  /**
   * The one condition behind the module list and behind the request for a single module.
   * <p>
   * A module is dangling when its list of groups is missing or empty. Asking whether the list has
   * a first element covers both cases, and also a list stored as {@code null}. A dangling module
   * never matches {@code $in}, so the groups of a user leave it out on their own.
   */
  private static Criteria modulesLetThroughBy(
      final WorkflowModuleVisibility visibility) {

    final var namesGroups = Criteria.where(FIRST_GROUP).exists(true);
    final var dangling = Criteria.where(FIRST_GROUP).exists(false);

    final var letThroughByGroups = visibility.accessibleToGroups() == null
        ? namesGroups
        : Criteria.where(ACCESSIBLE_TO_GROUPS).in(visibility.accessibleToGroups());

    if (!visibility.letsDanglingWorkflowModulesThrough()) {
      return letThroughByGroups;
    }
    return new Criteria().orOperator(letThroughByGroups, dangling);

  }

}
