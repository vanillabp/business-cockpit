package io.vanillabp.cockpit.tasklist.api;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import io.vanillabp.cockpit.gui.api.v1.GuiEvent;
import io.vanillabp.cockpit.gui.api.v1.InitiatorOfAChange;
import io.vanillabp.cockpit.gui.api.v1.UpdateEmitter;
import io.vanillabp.cockpit.gui.api.v1.UpdateStreamAudience;
import io.vanillabp.cockpit.gui.api.v1.UserTaskEvent;
import io.vanillabp.cockpit.gui.api.v1.ViewsOfTheLists;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility.TaskFacts;
import io.vanillabp.cockpit.tasklist.model.UserTask;

/**
 * Decides which update streams learn about a changed user task. Per filtering tick it reads the
 * changed tasks once, with only the fields the visibility looks at and the workflow module. Then
 * it asks every stream's views in memory. So the database sees one query per tick, however many tabs are open.
 */
public class UserTaskStreamAudience implements UpdateStreamAudience {

  /** The kind of entity this audience decides about, as the update streams name it. */
  public static final String KIND_OF_ENTITY = "UserTask";

  private final MongoTemplate mongoTemplate;

  private final ViewsOfTheLists<UserTaskListView> viewsOfTheLists;

  /**
   * Creates the audience.
   *
   * @param mongoTemplate Used to read the changed tasks
   * @param lists The lists of the application, each of which may show more than the default view
   */
  public UserTaskStreamAudience(
      final MongoTemplate mongoTemplate,
      final ObjectProvider<UserTaskListView> lists) {

    this.mongoTemplate = mongoTemplate;
    this.viewsOfTheLists = new ViewsOfTheLists<>(lists);

  }

  @Override
  public String kindOfEntity() {

    return KIND_OF_ENTITY;

  }

  @Override
  public Object widestViewOf(
      final UserDetails user) {

    return UserTaskVisibility.everythingTheUserMayWorkOn(user);

  }

  @Override
  public Collection<Object> viewsOf(
      final UserDetails user) {

    return viewsOfTheLists.startingWith(widestViewOf(user), list -> list.viewOf(user));

  }

  @Override
  public WhatTheStreamsMaySee whatEachStreamMaySee(
      final Collection<UpdateEmitter> streams,
      final Set<String> changedIds) {

    final var changedTasks = factsOf(changedIds);
    final var result = new HashMap<UpdateEmitter, Set<String>>();
    if (changedTasks.isEmpty()) {
      return WhatTheStreamsMaySee.NOTHING;
    }
    streams.forEach(stream -> {
      final var views = stream
          .viewsOf(KIND_OF_ENTITY)
          .stream()
          .filter(UserTaskVisibility.class::isInstance)
          .map(UserTaskVisibility.class::cast)
          .toList();
      final var visible = changedTasks
          .stream()
          .filter(task -> views.stream().anyMatch(view -> view.letsThrough(task)))
          .map(TaskFacts::id)
          .collect(Collectors.toSet());
      if (!visible.isEmpty()) {
        result.put(stream, visible);
      }
    });
    final var workflowModules = new HashMap<String, String>();
    changedTasks
        .stream()
        .filter(task -> task.workflowModuleId() != null)
        .forEach(task -> workflowModules.put(task.id(), task.workflowModuleId()));
    final var initiators = new HashMap<String, InitiatorOfAChange>();
    changedTasks
        .forEach(task -> initiators.put(task.id(), InitiatorOfAChange.fromStored(task.initiator())));
    return new WhatTheStreamsMaySee(result, workflowModules, initiators);

  }

  /**
   * The changed tasks, with the fields the visibility reads and the workflow module. A task
   * deleted in the meantime is missing, and only a stream whose browser shows it learns about it.
   *
   * @param ids The ids of the changed tasks
   * @return The facts of the tasks found
   */
  public List<TaskFacts> factsOf(
      final Collection<String> ids) {

    final var query = new Query(Criteria.where("id").in(ids));
    TaskFacts.fieldNames().forEach(query.fields()::include);
    return mongoTemplate.find(query, TaskFacts.class, UserTask.COLLECTION_NAME);

  }

  @Override
  public GuiEvent namingItsInitiator(
      final GuiEvent event,
      final InitiatorOfAChange initiator) {

    if (!(event.getEvent() instanceof UserTaskEvent payload) || (payload.getInitiatorKind() != null)) {
      return event;
    }
    return event.withEvent(new UserTaskEvent()
        .name(payload.getName())
        .id(payload.getId())
        .type(payload.getType())
        .initiator(initiator.id())
        .initiatorKind(initiator.kind()));

  }

  @Override
  public GuiEvent reloadEvent() {

    return new GuiEvent(
        KIND_OF_ENTITY, null, new UserTaskEvent()
            .name(KIND_OF_ENTITY)
            .id("")
            .type(UserTaskEvent.TypeEnum.RELOAD));

  }

}
