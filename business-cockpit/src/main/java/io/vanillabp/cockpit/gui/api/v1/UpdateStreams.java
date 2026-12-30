package io.vanillabp.cockpit.gui.api.v1;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.vanillabp.cockpit.config.properties.ApplicationProperties;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;

/**
 * The open update streams, one per browser tab, and the way a change gets to the ones it concerns.
 *
 * <p>A change goes through three steps. First it is collected as it happens, for nobody in
 * particular. Then, once per filtering tick, the changes collected since the last tick are matched
 * against every stream. A stream gets a change if one of its views lets the change through. It
 * also gets it if its browser already shows the entity, so the browser learns that it has to drop
 * it. Last, once per collecting tick, the matched changes are written to the browsers.
 *
 * <p>Which stream may see what is answered by one {@link UpdateStreamAudience} per kind of entity,
 * from the same visibility the lists use. The audience also tells the workflow module of each
 * changed entity, and every event of the entity names it from then on. An event names who made
 * its own change where the change event of MongoDB said it. Only where it did not, the event
 * names who made the latest change, as the audience read it, see decision 102 in the
 * repository's DECISIONS.md. An event of a kind no audience decides about, and an event without
 * an entity id, reaches every stream. The ping is such an event: it says nothing about a case.
 *
 * <p>If somebody lost the sight of an entity by a change, every other stream gets a hint without the
 * id, {@value #NO_LONGER_VISIBLE}. Its browser may show the entity, because another instance of the
 * cockpit answered its list. That instance cannot tell this one what the browser shows.
 *
 * <p>When the cockpit ends a stream on purpose, it says why with the event
 * {@value UpdateEmitter#CLOSING}. So a browser can tell that from a lost connection.
 */
public class UpdateStreams {

  private static final Logger logger = LoggerFactory.getLogger(UpdateStreams.class);

  /**
   * The stream stays open until the sign-in it was opened with expires, see
   * {@link #subscribe(UserDetails, Optional)}. Where the sign-in names no end, the stream stays
   * open for as long as the browser keeps the tab open. Both are far longer than the default
   * timeout of an asynchronous request. A timeout would close the stream of a client which is
   * perfectly healthy.
   */
  private static final long NO_SSE_TIMEOUT = Long.MAX_VALUE;

  /** The name of the event which says that a row may be gone, see {@link RowHash}. */
  public static final String NO_LONGER_VISIBLE = "NoLongerVisible";

  private static final Duration LONGEST_WAIT_AT_THE_SHUTDOWN = Duration.ofSeconds(2);

  private static final PingEvent pingEvent = new PingEvent();

  private final GuiSseProperties properties;

  private final TaskScheduler taskScheduler;

  private final Map<String, UpdateStreamAudience> audiences;

  private final int maxKnownIdsPerStream;

  private final int maxStreamsPerUser;

  private final RowHash rowHash;

  /** The number of a stream, handed out in the order the streams are opened. */
  private final AtomicLong lastStreamNumber = new AtomicLong();

  /** The open streams by their number, so the oldest comes first. */
  private final Map<Long, UpdateEmitter> updateEmitters = new ConcurrentSkipListMap<>();

  private final Object collectedChangesLock = new Object();

  private Map<String, List<GuiEvent>> collectedChanges = new LinkedHashMap<>();

  /**
   * Creates the streams. A limit of known ids or of streams per user below one is replaced by its
   * default, with a warning which names the property to fix.
   *
   * @param properties The configuration of the cockpit, of which the {@code gui-sse} part counts
   * @param taskScheduler Runs the first ping of a new stream and ends a stream when its sign-in
   *        expires
   * @param audiences One audience per kind of entity, which decides who may see a change
   */
  public UpdateStreams(
      final ApplicationProperties properties,
      final TaskScheduler taskScheduler,
      final List<UpdateStreamAudience> audiences) {

    this.properties = properties.getGuiSse();
    this.taskScheduler = taskScheduler;
    this.rowHash = new RowHash(() -> properties.getJwt().getHmacSHA256());
    this.audiences = audiences
        .stream()
        .collect(Collectors.toMap(
            UpdateStreamAudience::kindOfEntity, Function.identity()));
    this.maxKnownIdsPerStream = atLeastOne(
        "max-known-ids-per-stream", this.properties.getMaxKnownIdsPerStream(),
        GuiSseProperties.DEFAULT_MAX_KNOWN_IDS_PER_STREAM);
    this.maxStreamsPerUser = atLeastOne(
        "max-streams-per-user", this.properties.getMaxStreamsPerUser(), GuiSseProperties.DEFAULT_MAX_STREAMS_PER_USER);

  }

  /**
   * No limit works below one. With no known ids every answer would overflow, and each overflow asks
   * the browser to load its lists again. With no streams nobody would get a live update. The
   * cockpit starts anyway, with the default, and says which key to fix.
   */
  private static int atLeastOne(
      final String key,
      final int configured,
      final int theDefault) {

    if (configured > 0) {
      return configured;
    }
    logger.warn(
        "Property 'business-cockpit.gui-sse.{}' is {}, but it has to be at least 1. Using the "
            + "default of {} instead. Set the property to a positive number, or remove it to use "
            + "the default.",
        key,
        configured,
        theDefault);
    return theDefault;

  }

  /**
   * Opens a stream for one browser tab. If the person then has more streams at this instance than
   * {@link GuiSseProperties#getMaxStreamsPerUser()} allows, their oldest ones end.
   *
   * @param user The person signed in, with the rights resolved for this sign-in
   * @param signInExpiresAt When the sign-in expires. The stream ends then, and the browser opens a
   *        new one, which carries the rights of the new sign-in. That is how a change of rights,
   *        a substitute for example, reaches the stream without the person signing in again
   * @return The emitter which Spring MVC keeps open as the response to the browser
   */
  public SseEmitter subscribe(
      final UserDetails user,
      final Optional<Instant> signInExpiresAt) {

    final var id = lastStreamNumber.incrementAndGet();

    final var sseEmitter = new SseEmitter(NO_SSE_TIMEOUT);
    final var updateEmitter = UpdateEmitter
        .withEmitter(sseEmitter)
        .user(user)
        .maxItemsPerUpdate(properties.getMaxItemsPerUpdate())
        .updateInterval(properties.getUpdateInterval().toMillis());
    audiences.forEach((
        kind,
        audience) -> {
      audience.viewsOf(user).forEach(view -> updateEmitter.addView(kind, view));
      // a new stream knows nothing of what its browser shows. The page may have loaded a
      // list before the stream was opened, and after a reconnect the browser shows the
      // lists of the stream before. The answer to the reload tells the stream about both.
      updateEmitter.reload(kind);
    });

    logger.debug("Register update emitter '{}' of user '{}'", id, user.getId());
    updateEmitters.put(id, updateEmitter);

    // whichever way the stream ends, the emitter must not be written to any more
    sseEmitter.onCompletion(() -> updateEmitters.remove(id));
    sseEmitter.onTimeout(() -> updateEmitters.remove(id));
    sseEmitter.onError(error -> updateEmitters.remove(id));

    closeTheOldestStreamsAboveTheLimit(user);

    taskScheduler.schedule(
        () -> sendTheFirstPing(id, updateEmitter),
        Instant.now().plusMillis(300));

    signInExpiresAt.ifPresent(expiresAt -> taskScheduler.schedule(
        () -> {
          logger.debug("Sign-in of update emitter '{}' expired", id);
          closeUpdateEmitter(id, ClosingReason.SIGN_IN_EXPIRED);
        },
        expiresAt));

    return sseEmitter;

  }

  private void closeTheOldestStreamsAboveTheLimit(
      final UserDetails user) {

    final var fromOldestToNewest = numbersOfTheStreamsOf(user.getId());
    fromOldestToNewest
        .stream()
        .limit(Math.max(0, fromOldestToNewest.size() - maxStreamsPerUser))
        .forEach(id -> {
          logger.debug("User '{}' has more than {} update streams, so stream '{}' is closed",
              user.getId(), maxStreamsPerUser, id);
          closeUpdateEmitter(id, ClosingReason.TOO_MANY_STREAMS);
        });

  }

  private List<Long> numbersOfTheStreamsOf(
      final String userId) {

    return updateEmitters
        .entrySet()
        .stream()
        .filter(stream -> stream.getValue().belongsTo(userId))
        .map(Map.Entry::getKey)
        .toList();

  }

  /**
   * Ends every stream this person has at this instance of the cockpit, because they logged out.
   * {@link CloseUpdateStreamsAtLogout} calls it.
   *
   * @param userId The id of the person
   */
  public void closeStreamsOf(
      final String userId) {

    numbersOfTheStreamsOf(userId).forEach(id -> closeUpdateEmitter(id, ClosingReason.LOGOUT));

  }

  /**
   * Tells the streams of this person that one of their lists was answered with these ids, from
   * this view. Every stream of the person learns it, because a request of a list does not say
   * which tab it comes from.
   *
   * @param kindOfEntity The kind of entity the list shows
   * @param user The person whose list was answered. Nothing happens for {@code null}
   * @param view The view the list was answered from
   * @param ids The ids of the entities in the answer
   */
  public void listAnswered(
      final String kindOfEntity,
      final UserDetails user,
      final Object view,
      final Collection<String> ids) {

    if (user == null) {
      return;
    }
    updateEmitters
        .values()
        .stream()
        .filter(stream -> stream.belongsTo(user.getId()))
        .forEach(stream -> stream.rememberAnswer(
            kindOfEntity, view, ids, maxKnownIdsPerStream));

  }

  /**
   * Collects a change for the next filtering tick, without deciding who it concerns yet.
   *
   * @param guiEvent The change
   */
  @EventListener(classes = GuiEvent.class)
  public void collectChange(
      final GuiEvent guiEvent) {

    synchronized (collectedChangesLock) {
      collectedChanges
          .computeIfAbsent(guiEvent.getKindOfEntity(), kind -> new LinkedList<>())
          .add(guiEvent);
    }

  }

  /**
   * Matches the changes collected since the last tick against the open streams. Nothing is asked
   * of the database when nothing was collected.
   *
   * <p>The placeholder spells the key the way the configuration spells it, see decision 30 in
   * the repository's DECISIONS.md.
   */
  @Scheduled(fixedDelayString = "${business-cockpit.gui-sse.filtering-interval:PT0.25S}")
  public void filterCollectedChanges() {

    final Map<String, List<GuiEvent>> changes;
    synchronized (collectedChangesLock) {
      changes = collectedChanges;
      collectedChanges = new LinkedHashMap<>();
    }

    final var streams = List.copyOf(updateEmitters.values());
    streams.forEach(this::queueReloads);
    if (streams.isEmpty()) {
      return;
    }

    changes.forEach((
        kind,
        events) -> handOverToWhomItConcerns(kind, events, streams));

  }

  private void queueReloads(
      final UpdateEmitter stream) {

    stream
        .takeKindsToReload()
        .stream()
        .map(audiences::get)
        .filter(Objects::nonNull)
        .map(UpdateStreamAudience::reloadEvent)
        .forEach(stream::collectEvent);

  }

  private void handOverToWhomItConcerns(
      final String kindOfEntity,
      final List<GuiEvent> events,
      final List<UpdateEmitter> streams) {

    final var audience = audiences.get(kindOfEntity);
    if (audience == null) {
      streams.forEach(stream -> events.forEach(stream::collectEvent));
      return;
    }

    final var changedIds = events
        .stream()
        .map(GuiEvent::getEntityId)
        .filter(Objects::nonNull)
        .collect(Collectors.toSet());
    final var whatTheStreamsMaySee = changedIds.isEmpty()
        ? UpdateStreamAudience.WhatTheStreamsMaySee.NOTHING
        : audience.whatEachStreamMaySee(streams, changedIds);
    final var visible = whatTheStreamsMaySee.idsEachStreamMaySee();
    final var eventsNamingTheirModule = events
        .stream()
        .map(event -> event.getEntityId() == null
            ? event
            : namingWhatTheTickRead(audience, event, whatTheStreamsMaySee))
        .toList();

    final var lostToSight = events
        .stream()
        .filter(GuiEvent::hasSomebodyLostSight)
        .map(GuiEvent::getEntityId)
        .collect(Collectors.toSet());

    streams.forEach(stream -> {
      final var concerned = new HashSet<String>(visible.getOrDefault(stream, Set.of()));
      // a change the person may not see any more, of an entity the browser still shows
      concerned.addAll(stream.whichOfTheseTheBrowserShows(kindOfEntity, changedIds));
      eventsNamingTheirModule
          .stream()
          .filter(event -> (event.getEntityId() == null) || concerned.contains(event.getEntityId()))
          .forEach(stream::collectEvent);
      lostToSight
          .stream()
          .filter(id -> !concerned.contains(id))
          .map(id -> hintThatARowMayBeGone(kindOfEntity, stream.getUser(), id))
          .forEach(stream::collectEvent);
    });

  }

  /**
   * Tells a browser that an entity its person may not see is one which somebody lost the sight of.
   * The browser may show it, if another instance of the cockpit answered its list. It gets no id,
   * because the person may never have known the entity.
   */
  private GuiEvent hintThatARowMayBeGone(
      final String kindOfEntity,
      final UserDetails user,
      final String entityId) {

    return new GuiEvent(
        NO_LONGER_VISIBLE, null, new NoLongerVisibleEvent()
            .name(kindOfEntity)
            .rowHash(rowHashOf(kindOfEntity, user, entityId)));

  }

  /**
   * The value by which a browser recognizes a row without its id, see {@link RowHash}. The lists
   * give it to each of their entries.
   *
   * @param kindOfEntity The kind of entity the list shows
   * @param user The person the list is answered for
   * @param entityId The id of the entity
   * @return The value, the same at every instance of the cockpit
   */
  public String rowHashOf(
      final String kindOfEntity,
      final UserDetails user,
      final String entityId) {

    return rowHash.of(user.getId(), kindOfEntity, entityId);

  }

  /**
   * The event of one entity, naming the workflow module of the entity. An event which does not
   * say who made its change names who made the latest change, as the tick read it. Both are
   * missing for an entity the cockpit no longer holds.
   */
  private static GuiEvent namingWhatTheTickRead(
      final UpdateStreamAudience audience,
      final GuiEvent event,
      final UpdateStreamAudience.WhatTheStreamsMaySee whatTheTickRead) {

    final var withModule = event.withWorkflowModuleId(
        whatTheTickRead.workflowModuleOfEachEntity().get(event.getEntityId()));
    final var initiator = whatTheTickRead.initiatorOfEachEntity().get(event.getEntityId());
    return initiator == null
        ? withModule
        : audience.namingItsInitiator(withModule, initiator);

  }

  /**
   * Looks at every open stream and writes out what has been matched to it. A stream whose last
   * flush is less than its update interval ago is skipped, see
   * {@link UpdateEmitter#consumeEvents()}.
   *
   * <p>Each stream is written to on a thread of its own, so a stalled browser holds up nobody else.
   * While such a write has not ended, the stream is skipped and its events wait. If too many wait,
   * the stream ends. Its browser takes that for a lost connection. It connects again and loads its
   * lists.
   *
   * <p>The placeholder spells the property key the way the configuration spells it. Spring's
   * relaxed binding turns {@code business-cockpit.gui-sse.collecting-interval} into
   * {@link GuiSseProperties#getCollectingInterval()}, but it does not help a placeholder in an
   * annotation. That one is looked up by its exact name. A camel-case name found nothing, so the
   * default of 250 milliseconds was the only value which ever counted.
   */
  @Scheduled(fixedDelayString = "${business-cockpit.gui-sse.collecting-interval:PT0.25S}")
  public void deliverMatchedChanges() {

    updateEmitters.forEach((
        id,
        updateEmitter) -> {
      final var tooFarBehind = updateEmitter.numberOfEventsIfTooFarBehind();
      if (tooFarBehind > 0) {
        logger.warn(
            "Update stream '{}' is {} events behind, because its browser does not read them. The "
                + "stream is closed, and the browser loads its lists again once it is back.",
            id,
            tooFarBehind);
        updateEmitters.remove(id);
        // it waits for the write which hangs
        Thread.startVirtualThread(updateEmitter::complete);
        return;
      }
      if (updateEmitter.hasEventsWaiting()) {
        writeOnAThreadOfItsOwn(
            updateEmitter, () -> deliver(id, updateEmitter, updateEmitter.consumeEvents()));
      }
    });

  }

  /**
   * Writes to one browser without waiting for it. Nothing happens while an earlier write to this
   * browser has not ended.
   */
  private static void writeOnAThreadOfItsOwn(
      final UpdateEmitter updateEmitter,
      final Runnable write) {

    if (!updateEmitter.startDelivery()) {
      return;
    }
    Thread.startVirtualThread(() -> {
      try {
        write.run();
      } finally {
        updateEmitter.deliveryEnded();
      }
    });

  }

  private void deliver(
      final Long id,
      final UpdateEmitter updateEmitter,
      final List<GuiEvent> matchedChanges) {

    final var byKind = matchedChanges
        .stream()
        .collect(Collectors.groupingBy(
            GuiEvent::getKindOfEntity, LinkedHashMap::new, Collectors.toList()));
    for (final var changes : byKind.entrySet()) {
      try {
        if (!updateEmitter.send(changes.getKey(), changes.getValue())) {
          removeUpdateEmitter(id);
          return;
        }
      } catch (IOException e) {
        // the stream is still open, but it cannot be written to any more
        logger.warn("Could not send update event to stream '{}', so it is closed", id, e);
        removeUpdateEmitter(id);
        return;
      } catch (Exception e) {
        logger.warn("Could not send update event", e);
      }
    }

  }

  /**
   * An update stream never ends by itself, so the clients have to be told when the application
   * shuts down. This reacts to the context closing and not to the bean being destroyed. The web
   * server refuses to shut down while requests are still in flight, and an open event stream is
   * such a request.
   *
   * <p>All streams are closed at the same time, and this waits a moment for them, so the browsers
   * learn it before the web server stops. A stalled browser does not get the message in time. It
   * holds up neither the others nor the shutdown any longer than that.
   */
  @EventListener(classes = ContextClosedEvent.class)
  public void closeUpdateStreams() {

    final var closing = updateEmitters
        .keySet()
        .stream()
        .map(id -> closeUpdateEmitter(id, ClosingReason.SHUTDOWN))
        .toArray(CompletableFuture[]::new);
    try {
      CompletableFuture
          .allOf(closing)
          .get(LONGEST_WAIT_AT_THE_SHUTDOWN.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException | ExecutionException e) {
      logger.debug("Not every update stream could be closed before the shutdown goes on", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }

  }

  /**
   * An idle server-sent-event channel is closed, so the client is pinged to keep it open. A stream
   * which is being written to is not idle and gets no ping.
   */
  @Scheduled(fixedDelayString = "PT27S")
  public void cleanupUpdateEmitters() {

    updateEmitters.forEach((
        id,
        updateEmitter) -> writeOnAThreadOfItsOwn(updateEmitter, () -> {
          if (!pingUpdateEmitter(id, updateEmitter)) {
            removeUpdateEmitter(id);
          }
        }));

  }

  /**
   * The open streams, for a test or a measurement which looks at them from outside.
   *
   * @return A copy of the open streams
   */
  public Collection<UpdateEmitter> openStreams() {

    return List.copyOf(updateEmitters.values());

  }

  /**
   * The first ping makes the browser treat the text/event-stream request as answered. The lock
   * fetchApi.ts created is then released, so the user interface does not hang after an error.
   *
   * <p>It is written on a thread of its own, and after a write which is on its way. So a browser
   * which stalls that early does not hold up the scheduler.
   *
   * <p>The browser may have closed the tab before the ping is due. Then the stream is over, and
   * that is no reason for a warning. A warning is only for a stream which is still open and
   * cannot be written to, because its browser keeps waiting.
   */
  private void sendTheFirstPing(
      final Long id,
      final UpdateEmitter updateEmitter) {

    if (updateEmitters.get(id) != updateEmitter) {
      // the stream ended already: the browser went away, the sign-in expired or the cockpit
      // shuts down
      return;
    }
    Thread.startVirtualThread(() -> {
      try {
        if (!updateEmitter.send("ping", pingEvent)) {
          removeUpdateEmitter(id);
        }
      } catch (Exception e) {
        logger.warn(
            "Could not send the first ping to update stream '{}', so its browser may hang",
            id,
            e);
      }
    });

  }

  private boolean pingUpdateEmitter(
      final Long id,
      final UpdateEmitter updateEmitter) {

    try {
      return updateEmitter.send("ping", pingEvent);
    } catch (IOException e) {
      // the stream is still open, but it cannot be written to any more
      logger.warn(
          "Could not ping update stream '{}', so it is closed",
          id,
          e);
      return false;
    } catch (Exception e) {
      logger.warn(
          "Could not ping SSE emitter '{}'!",
          id,
          e);
      return true; // the client may still be there
    }

  }

  /**
   * Ends a stream whose browser is still there, so the browser is told why. The stream gets no event
   * any more once this returns. Telling the browser happens on a thread of its own, because it waits
   * for a write which is on its way. If that browser is stalled, neither the logout nor the tab which
   * opens a new stream may wait for it.
   *
   * @return Done once the browser is told and the stream has ended
   */
  private CompletableFuture<Void> closeUpdateEmitter(
      final Long id,
      final ClosingReason reason) {

    final var closed = updateEmitters.remove(id);
    return closed == null
        ? CompletableFuture.completedFuture(null)
        : CompletableFuture.runAsync(() -> closed.close(reason), Thread::startVirtualThread);

  }

  /** Drops a stream which cannot be written to any more. */
  private void removeUpdateEmitter(
      final Long id) {

    final var removed = updateEmitters.remove(id);
    if (removed != null) {
      removed.complete();
    }

  }

}
