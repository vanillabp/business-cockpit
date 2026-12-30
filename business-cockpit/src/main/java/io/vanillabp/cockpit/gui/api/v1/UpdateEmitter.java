package io.vanillabp.cockpit.gui.api.v1;

import java.io.IOException;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.util.DisconnectedClientHelper;

import io.vanillabp.cockpit.support.security.usercontext.UserDetails;

/**
 * One subscribed browser tab: the open server-sent-event stream, the person it was opened for, and
 * the events waiting for it since the last delivery. Events are buffered rather than sent one by
 * one, so a burst of changes produces one update instead of hundreds.
 *
 * <p>The stream also remembers what its browser shows. These are the ids the lists of its person
 * were answered with, and the views they were answered from. The ids are how a stream learns that
 * a task was taken away from its person: the change is no longer visible to them, but the browser
 * still shows it, so it needs the wake-up call to drop it. The views are what the stream asks with
 * when it decides which changes concern its person.
 */
public class UpdateEmitter {

  /** The name of the last event of a stream which the cockpit ends on purpose. */
  public static final String CLOSING = "CLOSING";

  private static final Duration PAUSE_AFTER_TOO_MANY_STREAMS = Duration.ofMinutes(1);

  /** How many events wait at most while a write does not end, see {@link #numberOfEventsIfTooFarBehind()}. */
  static final int MOST_EVENTS_WAITING_BEHIND_A_WRITE = 1_000;

  private static final Logger logger = LoggerFactory.getLogger(UpdateEmitter.class);

  private final SseEmitter emitter;

  /** Stable monitor: the event list itself is replaced on every delivery. */
  private final Object eventsLock = new Object();

  private final Object memoryLock = new Object();

  /**
   * Held by whoever writes to the browser. A write to a stalled browser can take long. It is no
   * monitor, because a virtual thread which waits for a monitor keeps its platform thread on Java 21.
   */
  private final ReentrantLock writing = new ReentrantLock();

  /** Whether a tick handed something to the browser which is not written yet. */
  private final AtomicBoolean deliveryIsOnItsWay = new AtomicBoolean();

  private long updateInterval;

  private int maxItemsPerUpdate;

  private UserDetails user;

  private long lastCommit;

  private List<GuiEvent> events;

  private final Map<String, Set<String>> idsTheBrowserShows = new HashMap<>();

  private final Map<String, Set<Object>> viewsOfTheBrowser = new HashMap<>();

  private final Set<String> kindsToReload = new LinkedHashSet<>();

  private UpdateEmitter(
      final SseEmitter emitter) {

    this.emitter = emitter;

  }

  /**
   * A new stream around the given emitter, with no events waiting.
   *
   * @param emitter The open server-sent-event stream of the browser tab
   * @return The new stream
   */
  public static UpdateEmitter withEmitter(
      final SseEmitter emitter) {

    final var result = new UpdateEmitter(emitter);
    result.events = new LinkedList<>();
    return result;

  }

  /**
   * Sets how many events one delivery carries at most. The rest waits for the next delivery.
   *
   * @param maxItemsPerUpdate The number of events
   * @return This stream
   */
  public UpdateEmitter maxItemsPerUpdate(
      final int maxItemsPerUpdate) {
    this.maxItemsPerUpdate = maxItemsPerUpdate;
    return this;
  }

  /**
   * The open server-sent-event stream of the browser tab.
   *
   * @return The emitter
   */
  public SseEmitter getEmitter() {
    return emitter;
  }

  /**
   * The person the stream was opened for, with the rights they had at that moment. The stream
   * ends when their sign-in expires, so newer rights arrive with the next stream.
   *
   * @return The person
   */
  public UserDetails getUser() {
    return user;
  }

  /**
   * Sets the person the stream is opened for.
   *
   * @param user The person, with the rights of this sign-in
   * @return This stream
   */
  public UpdateEmitter user(
      final UserDetails user) {
    this.user = user;
    return this;
  }

  /**
   * Whether the stream was opened for the person with this id.
   *
   * @param userId The id of the person
   * @return {@code true} if it was
   */
  public boolean belongsTo(
      final String userId) {

    return (user != null) && Objects.equals(user.getId(), userId);

  }

  /**
   * Sets the least time between two deliveries to the browser.
   *
   * @param updateInterval The time in milliseconds
   * @return This stream
   */
  public UpdateEmitter updateInterval(
      long updateInterval) {
    this.updateInterval = updateInterval;
    return this;
  }

  /**
   * Remembers that a list of this stream's person was answered with these ids, out of this view.
   *
   * <p>The ids of all kinds count against {@code maxKnownIds}. Above it the stream keeps only the
   * ids of this answer and forgets the rest. Every kind which lost an id is reloaded, because
   * the browser may still show what the stream forgot. Keeping this answer stops a loop. The
   * answer to the reload has the same ids, so it does not go over the limit again. Only one
   * answer which is above the limit on its own does, and even then it loses nothing.
   *
   * @param kindOfEntity The kind of entity the list shows
   * @param view The view the list was answered from
   * @param ids The ids of the entities in the answer
   * @param maxKnownIds How many ids of all kinds the stream remembers at most
   */
  public void rememberAnswer(
      final String kindOfEntity,
      final Object view,
      final Collection<String> ids,
      final int maxKnownIds) {

    synchronized (memoryLock) {
      viewsOfTheBrowser
          .computeIfAbsent(kindOfEntity, kind -> new LinkedHashSet<>())
          .add(view);
      idsTheBrowserShows
          .computeIfAbsent(kindOfEntity, kind -> new HashSet<>())
          .addAll(ids);
      if (numberOfIdsTheBrowserShows() <= maxKnownIds) {
        return;
      }
      final var answer = Set.copyOf(ids);
      idsTheBrowserShows.forEach((
          kind,
          known) -> {
        final var before = known.size();
        if (kind.equals(kindOfEntity)) {
          known.retainAll(answer);
        } else {
          known.clear();
        }
        if (known.size() < before) {
          kindsToReload.add(kind);
        }
      });
    }

  }

  private int numberOfIdsTheBrowserShows() {

    return idsTheBrowserShows
        .values()
        .stream()
        .mapToInt(Set::size)
        .sum();

  }

  /**
   * Of these ids, the ones the browser of this stream was told about by one of its lists.
   *
   * @param kindOfEntity The kind of entity
   * @param ids The ids to look for
   * @return The ids the browser shows, a new set
   */
  public Set<String> whichOfTheseTheBrowserShows(
      final String kindOfEntity,
      final Collection<String> ids) {

    synchronized (memoryLock) {
      final var known = idsTheBrowserShows.get(kindOfEntity);
      if ((known == null) || known.isEmpty()) {
        return Set.of();
      }
      final var result = new HashSet<String>();
      ids.stream().filter(known::contains).forEach(result::add);
      return result;
    }

  }

  /**
   * The views the lists of this stream's person were answered from, and the view the stream
   * started with.
   *
   * @param kindOfEntity The kind of entity
   * @return A copy of the views
   */
  public Set<Object> viewsOf(
      final String kindOfEntity) {

    synchronized (memoryLock) {
      return Set.copyOf(
          viewsOfTheBrowser.getOrDefault(kindOfEntity, Set.of()));
    }

  }

  /**
   * Adds a view the stream asks with when it decides which changes of this kind concern its
   * person.
   *
   * @param kindOfEntity The kind of entity
   * @param view The view
   */
  public void addView(
      final String kindOfEntity,
      final Object view) {

    synchronized (memoryLock) {
      viewsOfTheBrowser
          .computeIfAbsent(kindOfEntity, kind -> new LinkedHashSet<>())
          .add(view);
    }

  }

  /**
   * Asks the lists of this kind in the browser to load everything they show again.
   *
   * @param kindOfEntity The kind of entity
   */
  public void reload(
      final String kindOfEntity) {

    synchronized (memoryLock) {
      kindsToReload.add(kindOfEntity);
    }

  }

  /**
   * Returns the kinds whose lists have to be loaded again and then forgets them, so each reload
   * is asked for only once.
   *
   * @return The kinds of entity
   */
  public Set<String> takeKindsToReload() {

    synchronized (memoryLock) {
      if (kindsToReload.isEmpty()) {
        return Set.of();
      }
      final var result = Set.copyOf(kindsToReload);
      kindsToReload.clear();
      return result;
    }

  }

  /**
   * Writes one named event to the browser.
   *
   * <p>A browser goes away all the time: the user closes a tab or reloads the page. That is no
   * error, so it is answered with {@code false} and the caller drops the stream without a word.
   * Everything else which stops the event is a real failure and is thrown, so the caller can say
   * so in the log.
   *
   * @param name The name of the event, which a list in the browser listens to
   * @param payload The data of the event
   *
   * @return Whether the client is still there. A client which closed the stream cannot be told
   *         anything any more, and its emitter has to be dropped
   * @throws IOException The stream is still open, but the event could not be written to it
   * @throws IllegalStateException The event could not be turned into text, for example
   */
  public boolean send(
      final String name,
      final Object payload) throws IOException {

    return write(SseEmitter
        .event()
        .id(UUID.randomUUID().toString())
        .name(name)
        .data(payload));

  }

  private boolean write(
      final SseEmitter.SseEventBuilder event) throws IOException {

    // SseEmitter is not safe for concurrent writes. A tick writes only if no other tick does, but
    // the first ping and the end of the stream may come in between
    writing.lock();
    try {
      try {
        emitter.send(event);
        return true;
      } catch (IOException | IllegalStateException e) {
        if (theStreamHasEnded(e)) {
          return false;
        }
        throw e;
      }
    } finally {
      writing.unlock();
    }

  }

  /**
   * Whether a failed write only says that the stream is over. Spring refuses every write to an
   * emitter which has completed, with an {@link IllegalStateException} which has no cause. A write
   * which failed on its way carries the reason as its cause. When that reason is a lost
   * connection, the client went away. Spring's own {@link DisconnectedClientHelper} tells that
   * from other failures, the same way Spring MVC does when it decides what to log.
   */
  private static boolean theStreamHasEnded(
      final Exception failure) {

    if ((failure instanceof IllegalStateException) && (failure.getCause() == null)) {
      return true;
    }
    return DisconnectedClientHelper.isClientDisconnectedException(failure);

  }

  /**
   * Ends the stream on purpose and tells the browser why. Without the event the browser would take
   * the end for a lost connection. If the event cannot be written, the stream ends without it.
   *
   * <p>An {@code EventSource} connects again by itself after a few seconds, whatever the event
   * says. If the stream ended because its person has too many, the tabs would push each other out
   * all the time. So that event also asks the browser to wait for a minute.
   *
   * <p>It waits for a write which is on its way. So do not call it on a thread somebody waits for,
   * a request for example: a stalled browser would hold that up as well.
   *
   * @param reason Why the stream ends, and so what the browser does next
   */
  public void close(
      final ClosingReason reason) {

    // one lock for both, so CLOSING is the last event
    writing.lock();
    try {
      try {
        final var closing = SseEmitter
            .event()
            .id(UUID.randomUUID().toString())
            .name(CLOSING);
        if (reason == ClosingReason.TOO_MANY_STREAMS) {
          closing.reconnectTime(PAUSE_AFTER_TOO_MANY_STREAMS.toMillis());
        }
        write(closing.data(new ClosingEvent().reason(reason)));
      } catch (Exception e) {
        logger.debug("Could not tell the browser why its update stream ends", e);
      }
      complete();
    } finally {
      writing.unlock();
    }

  }

  /** Ends the stream. An error while ending it is ignored, the stream is gone either way. */
  public void complete() {

    writing.lock();
    try {
      try {
        emitter.complete();
      } catch (Exception e) {
        // the stream is gone either way
      }
    } finally {
      writing.unlock();
    }

  }

  /**
   * Puts an event in the queue for the next delivery. {@code null} is ignored.
   *
   * @param event The event
   */
  public void collectEvent(
      final GuiEvent event) {

    if (event == null) {
      return;
    }

    synchronized (eventsLock) {
      events.add(event);
    }

  }

  /**
   * Asks to write what a tick has for this browser. Only one tick at a time may do that, so the
   * events keep their order, and a stalled browser keeps one thread and not one per tick.
   *
   * @return Whether the caller may write. Then it calls {@link #deliveryEnded()} afterwards. If not,
   *         an earlier write has not ended, and the events stay in the queue
   */
  boolean startDelivery() {

    return deliveryIsOnItsWay.compareAndSet(false, true);

  }

  /** What the last {@link #startDelivery()} allowed is written, or it failed. */
  void deliveryEnded() {

    deliveryIsOnItsWay.set(false);

  }

  /**
   * How many events wait, if that is more than a stream may collect while its browser does not read.
   *
   * @return The number of events, or zero if the stream may go on
   */
  int numberOfEventsIfTooFarBehind() {

    synchronized (eventsLock) {
      return deliveryIsOnItsWay.get() && (events.size() > MOST_EVENTS_WAITING_BEHIND_A_WRITE)
          ? events.size()
          : 0;
    }

  }

  /**
   * Whether there is anything to write.
   *
   * @return {@code true} if events wait, also if the update interval is not over
   */
  boolean hasEventsWaiting() {

    synchronized (eventsLock) {
      return !events.isEmpty();
    }

  }

  /**
   * Takes the events for a delivery out of the queue. It returns nothing when the last delivery
   * is less than the update interval ago, and never more than the maximum per update.
   *
   * @return The events to write, maybe none
   */
  public List<GuiEvent> consumeEvents() {

    synchronized (eventsLock) {
      if (events.isEmpty()) {
        return List.of();
      }

      final var now = System.currentTimeMillis();
      final var elapsed = now - lastCommit;
      if (elapsed > updateInterval) {
        lastCommit = now;
        final List<GuiEvent> result;
        if (events.size() > maxItemsPerUpdate) {
          result = List.copyOf(events.subList(0, maxItemsPerUpdate));
          events = new LinkedList<>(events.subList(maxItemsPerUpdate, events.size()));
        } else {
          result = events;
          events = new LinkedList<>();
        }
        return result;
      }

      return List.of();
    }

  }

}
