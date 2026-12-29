package io.vanillabp.cockpit.workflowlist.api;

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
import io.vanillabp.cockpit.gui.api.v1.ViewsOfTheLists;
import io.vanillabp.cockpit.gui.api.v1.WorkflowEvent;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.workflowlist.WorkflowVisibility;
import io.vanillabp.cockpit.workflowlist.WorkflowVisibility.WorkflowFacts;
import io.vanillabp.cockpit.workflowlist.model.Workflow;

/**
 * Decides which update streams learn about a changed workflow. Per filtering tick it reads the
 * changed workflows once, with only the fields the visibility looks at and the workflow module.
 * Then it asks every stream's views in memory. So the database sees one query per tick, however many tabs are open.
 */
public class WorkflowStreamAudience implements UpdateStreamAudience {

  /** The kind of entity this audience decides about, as the update streams name it. */
  public static final String KIND_OF_ENTITY = "Workflow";

  private final MongoTemplate mongoTemplate;

  private final ViewsOfTheLists<WorkflowListView> viewsOfTheLists;

  /**
   * Creates the audience.
   *
   * @param mongoTemplate Used to read the changed workflows
   * @param lists The lists of the application, each of which may show more than the default view
   */
  public WorkflowStreamAudience(
      final MongoTemplate mongoTemplate,
      final ObjectProvider<WorkflowListView> lists) {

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

    return WorkflowVisibility.workflowsAddressedTo(user);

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

    final var changedWorkflows = factsOf(changedIds);
    final var result = new HashMap<UpdateEmitter, Set<String>>();
    if (changedWorkflows.isEmpty()) {
      return WhatTheStreamsMaySee.NOTHING;
    }
    streams.forEach(stream -> {
      final var views = stream
          .viewsOf(KIND_OF_ENTITY)
          .stream()
          .filter(WorkflowVisibility.class::isInstance)
          .map(WorkflowVisibility.class::cast)
          .toList();
      final var visible = changedWorkflows
          .stream()
          .filter(workflow -> views.stream().anyMatch(view -> view.letsThrough(workflow)))
          .map(WorkflowFacts::id)
          .collect(Collectors.toSet());
      if (!visible.isEmpty()) {
        result.put(stream, visible);
      }
    });
    final var workflowModules = new HashMap<String, String>();
    changedWorkflows
        .stream()
        .filter(workflow -> workflow.workflowModuleId() != null)
        .forEach(workflow -> workflowModules.put(workflow.id(), workflow.workflowModuleId()));
    final var initiators = new HashMap<String, InitiatorOfAChange>();
    changedWorkflows
        .forEach(workflow -> initiators.put(workflow.id(),
            InitiatorOfAChange.fromStored(workflow.initiatorOfLatestChange())));
    return new WhatTheStreamsMaySee(result, workflowModules, initiators);

  }

  /**
   * The changed workflows, with the fields the visibility reads and the workflow module. A
   * workflow deleted in the meantime is missing, and only a stream whose browser shows it learns
   * about it.
   *
   * @param ids The ids of the changed workflows
   * @return The facts of the workflows found
   */
  public List<WorkflowFacts> factsOf(
      final Collection<String> ids) {

    final var query = new Query(Criteria.where("id").in(ids));
    WorkflowFacts.fieldNames().forEach(query.fields()::include);
    return mongoTemplate.find(query, WorkflowFacts.class, Workflow.COLLECTION_NAME);

  }

  @Override
  public GuiEvent namingItsInitiator(
      final GuiEvent event,
      final InitiatorOfAChange initiator) {

    if (!(event.getEvent() instanceof WorkflowEvent payload) || (payload.getInitiatorKind() != null)) {
      return event;
    }
    return event.withEvent(new WorkflowEvent()
        .name(payload.getName())
        .id(payload.getId())
        .type(payload.getType())
        .initiator(initiator.id())
        .initiatorKind(initiator.kind()));

  }

  @Override
  public GuiEvent reloadEvent() {

    return new GuiEvent(
        KIND_OF_ENTITY, null, new WorkflowEvent()
            .name(KIND_OF_ENTITY)
            .id("")
            .type(WorkflowEvent.TypeEnum.RELOAD));

  }

}
