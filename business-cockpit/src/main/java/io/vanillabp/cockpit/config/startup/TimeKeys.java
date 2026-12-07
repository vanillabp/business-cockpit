package io.vanillabp.cockpit.config.startup;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.springframework.core.env.Environment;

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
   * Each key and what it accepts at its lower end. Zero is allowed where it means something: an
   * update interval of zero sends every change at once, and the cleanup then deletes every sent
   * notification. A scheduler or a timeout of zero would not work.
   */
  static final Map<String, IsoDuration.Lowest> KEYS = new TreeMap<>(Map
      .ofEntries(
          Map.entry("business-cockpit.notification.interval", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("business-cockpit.notification.cleanup-interval", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("business-cockpit.notification.cleanup-sent-older-than", IsoDuration.Lowest.ZERO),
          Map.entry("business-cockpit.notification.recipients-active-within", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("business-cockpit.follow-up.check-rate", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("business-cockpit.gui-sse.update-interval", IsoDuration.Lowest.ZERO),
          Map.entry("business-cockpit.gui-sse.collecting-interval", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("business-cockpit.gui-sse.filtering-interval", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("mongodb.use-timeout", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("mongodb.change-stream-max-await-time", IsoDuration.Lowest.ONE_MILLISECOND)));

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
        .map(key -> whatIsWrongWith(environment, key.getKey(), key.getValue()))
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
   * @return A sentence which names the key and says what to write instead, empty if the key is
   *         fine or not set
   */
  static Optional<String> whatIsWrongWith(
      final Environment environment,
      final String key,
      final IsoDuration.Lowest lowest) {

    return CockpitConfiguration
        .writtenValueOf(environment, key)
        .flatMap(value -> IsoDuration.whatIsWrongWith(key, value, lowest));

  }

}
