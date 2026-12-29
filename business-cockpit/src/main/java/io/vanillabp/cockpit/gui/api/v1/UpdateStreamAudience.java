package io.vanillabp.cockpit.gui.api.v1;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.vanillabp.cockpit.support.security.usercontext.UserDetails;

/**
 * Decides for one kind of entity which open update streams may learn about a change. It answers
 * with the visibility the lists of that kind use, so a stream gets a wake-up call only for what
 * its person could find in one of their lists.
 *
 * <p>It is asked once per filtering tick, for all streams at once. The cockpit's audiences read the
 * changed entities with one query and decide for each stream in memory, so the database load does
 * not grow with the number of open tabs. The memory of what a browser already shows is not decided
 * here, see {@link UpdateStreams}.
 */
public interface UpdateStreamAudience {

  /**
   * The kind of entity this audience decides about. It is the source of the {@link GuiEvent}s
   * it is asked about.
   *
   * @return The kind of entity
   */
  String kindOfEntity();

  /**
   * The view every person has on entities of this kind, whatever lists the application has.
   *
   * @param user The person the stream is opened for
   * @return The widest view this person has on entities of this kind
   */
  Object widestViewOf(
      UserDetails user);

  /**
   * The views a stream starts with, before any list of its person has answered: the default view
   * and what the lists of the application may show. The views the lists answer with are added.
   *
   * @param user The person the stream is opened for
   * @return The views, at least {@link #widestViewOf(UserDetails)}
   */
  default Collection<Object> viewsOf(
      final UserDetails user) {

    return List.of(widestViewOf(user));

  }

  /**
   * Of the ids changed since the last tick, the ones each stream may see through one of its
   * views, the workflow module of each changed entity and who made its latest change. All of it
   * comes from the one query of the tick.
   *
   * @param streams The open streams
   * @param changedIds The ids of the entities which changed since the last tick
   * @return What each stream may see, and the workflow modules
   */
  WhatTheStreamsMaySee whatEachStreamMaySee(
      Collection<UpdateEmitter> streams,
      Set<String> changedIds);

  /**
   * The same event, naming who made the change. An event which names somebody already keeps what
   * it names: the change event of MongoDB said who made this one change, or the producer knew
   * better than the stored entity, a job of the cockpit for example. A payload this audience does
   * not know stays as it is.
   *
   * @param event The event of an entity of this kind
   * @param initiator Who made the latest change of the entity, as the tick read it
   * @return The event naming the initiator
   */
  GuiEvent namingItsInitiator(
      GuiEvent event,
      InitiatorOfAChange initiator);

  /**
   * The wake-up call which makes a list of this kind load everything it shows again.
   *
   * @return The event to send
   */
  GuiEvent reloadEvent();

  /**
   * The answer of {@link #whatEachStreamMaySee(Collection, Set)}.
   *
   * @param idsEachStreamMaySee For each stream, the ids it may see. A stream which may see none of
   *        them may be missing
   * @param workflowModuleOfEachEntity The workflow module of each changed entity, by its id. An
   *        entity the cockpit no longer holds is missing
   * @param initiatorOfEachEntity Who made the latest change of each changed entity, by its id. An
   *        entity the cockpit no longer holds is missing. It is only used for an event which
   *        does not say who made its own change, on Azure Cosmos DB for example. Several such
   *        events of one entity in one tick all name the initiator of the latest change
   */
  record WhatTheStreamsMaySee(
                              Map<UpdateEmitter, Set<String>> idsEachStreamMaySee,
                              Map<String, String> workflowModuleOfEachEntity,
                              Map<String, InitiatorOfAChange> initiatorOfEachEntity) {

    /** The answer for a tick in which nothing the audience could read changed. */
    public static final WhatTheStreamsMaySee NOTHING = new WhatTheStreamsMaySee(Map.of(), Map.of(), Map.of());

  }

}
