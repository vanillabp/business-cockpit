package io.vanillabp.cockpit.config.startup;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.springframework.core.env.Environment;

import io.vanillabp.cockpit.gui.api.v1.GuiSseProperties;
import io.vanillabp.cockpit.mongo.MongoDbProperties;
import io.vanillabp.cockpit.notification.NotificationProperties;
import io.vanillabp.cockpit.support.configuration.IsoDuration;

/**
 * The keys of the cockpit which hold a time and have no check of their own, and the check which
 * accepts only an ISO-8601 duration for them.
 * <p>
 * Spring Boot would read most of them in any form it knows: <code>1500</code> as milliseconds and
 * <code>5s</code> as five seconds. A workflow module on Quarkus reads a number without a unit as
 * seconds. So the cockpit takes one form only, the one both platforms read alike. The lifetimes of
 * the login token and the cache of the user directory are checked by the checks of their features,
 * with the same words.
 */
final class TimeKeys {

  /**
   * What a key accepts at its lower end, and the value it has when it is not written.
   *
   * @param lowest What the key accepts at its lower end
   * @param theDefault The value of the key when it is not written. The message about an empty
   *          value names it
   */
  record TimeKey(
                 IsoDuration.Lowest lowest,
                 Duration theDefault) {
  }

  private static final NotificationProperties NOTIFICATION_DEFAULTS = new NotificationProperties();

  private static final GuiSseProperties GUI_SSE_DEFAULTS = new GuiSseProperties();

  private static final MongoDbProperties MONGODB_DEFAULTS = new MongoDbProperties();

  /**
   * The default of {@code business-cockpit.follow-up.check-rate}. It has no properties class and is
   * written in the placeholder of the scheduler in {@code FollowUpScheduler}, so a change there
   * belongs here as well.
   */
  private static final Duration FOLLOW_UP_CHECK_RATE = Duration.ofMinutes(1);

  /**
   * Each key with what it accepts at its lower end and its default. Zero is allowed where it means
   * something: an update interval of zero sends every change at once, and the cleanup then deletes
   * every sent notification. A scheduler or a timeout of zero would not work.
   */
  static final Map<String, TimeKey> KEYS = new TreeMap<>(Map
      .ofEntries(
          Map.entry("business-cockpit.notification.interval", new TimeKey(
              IsoDuration.Lowest.ONE_MILLISECOND, NOTIFICATION_DEFAULTS.getInterval())),
          Map.entry("business-cockpit.notification.cleanup-interval", new TimeKey(
              IsoDuration.Lowest.ONE_MILLISECOND, NOTIFICATION_DEFAULTS.getCleanupInterval())),
          Map.entry("business-cockpit.notification.cleanup-sent-older-than", new TimeKey(
              IsoDuration.Lowest.ZERO, NOTIFICATION_DEFAULTS.getCleanupSentOlderThan())),
          Map.entry("business-cockpit.notification.recipients-active-within", new TimeKey(
              IsoDuration.Lowest.ONE_MILLISECOND, NOTIFICATION_DEFAULTS.getRecipientsActiveWithin())),
          Map.entry("business-cockpit.follow-up.check-rate", new TimeKey(
              IsoDuration.Lowest.ONE_MILLISECOND, FOLLOW_UP_CHECK_RATE)),
          Map.entry("business-cockpit.gui-sse.update-interval", new TimeKey(
              IsoDuration.Lowest.ZERO, GUI_SSE_DEFAULTS.getUpdateInterval())),
          Map.entry("business-cockpit.gui-sse.collecting-interval", new TimeKey(
              IsoDuration.Lowest.ONE_MILLISECOND, GUI_SSE_DEFAULTS.getCollectingInterval())),
          Map.entry("business-cockpit.gui-sse.filtering-interval", new TimeKey(
              IsoDuration.Lowest.ONE_MILLISECOND, GUI_SSE_DEFAULTS.getFilteringInterval())),
          Map.entry("mongodb.use-timeout", new TimeKey(
              IsoDuration.Lowest.ONE_MILLISECOND, IsoDuration.parse(MONGODB_DEFAULTS.getUseTimeout()))),
          Map.entry("mongodb.change-stream-max-await-time", new TimeKey(
              IsoDuration.Lowest.ONE_MILLISECOND, IsoDuration.parse(MONGODB_DEFAULTS.getChangeStreamMaxAwaitTime())))));

  private TimeKeys() {
    // static helper
  }

  /**
   * Says what is wrong with each of the keys which is set.
   *
   * @param environment The configuration of the application
   * @return One sentence per wrong value, which names the key and says what to write instead
   */
  static List<String> whatIsWrongIn(
      final Environment environment) {

    return KEYS
        .entrySet()
        .stream()
        .map(key -> whatIsWrongWith(environment, key.getKey(), key.getValue().lowest(), key.getValue().theDefault()))
        .flatMap(Optional::stream)
        .toList();

  }

  /**
   * Says what is wrong with one key which holds a time.
   * <p>
   * A key which is not set keeps its default. A key which is set to an empty value or to blanks
   * is wrong: nobody can tell whether it means the default, zero or a value which got lost, so the
   * start asks for a duration or for the key to go.
   *
   * @param environment The configuration of the application
   * @param key The key
   * @param lowest What the key accepts at its lower end
   * @param theDefault The value of the key when it is not written
   * @return A sentence which names the key and says what to write instead, empty if the key is
   *         fine or not set
   */
  static Optional<String> whatIsWrongWith(
      final Environment environment,
      final String key,
      final IsoDuration.Lowest lowest,
      final Duration theDefault) {

    return CockpitConfiguration
        .writtenValueOf(environment, key)
        .flatMap(value -> IsoDuration.whatIsWrongWith(key, value, lowest, theDefault));

  }

}
