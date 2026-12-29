package io.vanillabp.cockpit.gui.api.v1;

import java.time.Duration;

/**
 * The settings of the update streams which tell the browsers about changes, found under
 * {@code business-cockpit.gui-sse}. All intervals are ISO-8601 durations, such as {@code PT0.25S}.
 */
public class GuiSseProperties {

  /** The default for {@link #getMaxKnownIdsPerStream()}, used as well when it is set below one. */
  public static final int DEFAULT_MAX_KNOWN_IDS_PER_STREAM = 2_000;

  /** The default for {@link #getMaxStreamsPerUser()}, used as well when it is set below one. */
  public static final int DEFAULT_MAX_STREAMS_PER_USER = 20;

  /** Creates the settings with their defaults. Spring binds the configured values afterwards. */
  public GuiSseProperties() {
  }

  private Duration updateInterval = Duration.ofMillis(500);

  private Duration collectingInterval = Duration.ofMillis(250);

  private Duration filteringInterval = Duration.ofMillis(250);

  private int maxItemsPerUpdate = 100;

  private int maxKnownIdsPerStream = DEFAULT_MAX_KNOWN_IDS_PER_STREAM;

  private int maxStreamsPerUser = DEFAULT_MAX_STREAMS_PER_USER;

  /**
   * How often the changes matched to the streams are written to the browsers.
   * The scheduler reads the key {@code business-cockpit.gui-sse.collecting-interval} itself, so
   * this value is there for binding and reading only.
   *
   * @return The interval
   */
  public Duration getCollectingInterval() {
    return collectingInterval;
  }

  /**
   * Sets how often the matched changes are written to the browsers.
   *
   * @param collectingInterval The interval
   */
  public void setCollectingInterval(
      Duration collectingInterval) {
    this.collectingInterval = collectingInterval;
  }

  /**
   * How often the changes collected since the last time are checked against
   * the open streams. Each check asks the database once per kind of entity, whatever the number
   * of open streams, and only when something was collected. The scheduler reads the key
   * {@code business-cockpit.gui-sse.filtering-interval} itself, so this value is there for binding
   * and reading only.
   *
   * @return The interval
   */
  public Duration getFilteringInterval() {
    return filteringInterval;
  }

  /**
   * Sets how often the collected changes are checked against the open streams.
   *
   * @param filteringInterval The interval
   */
  public void setFilteringInterval(
      Duration filteringInterval) {
    this.filteringInterval = filteringInterval;
  }

  /**
   * The least time between two updates written to the same browser. Changes
   * which come in faster wait for the next update.
   *
   * @return The interval
   */
  public Duration getUpdateInterval() {
    return updateInterval;
  }

  /**
   * Sets the least time between two updates written to the same browser.
   *
   * @param updateInterval The interval
   */
  public void setUpdateInterval(
      Duration updateInterval) {
    this.updateInterval = updateInterval;
  }

  /**
   * How many changes one update to a browser carries at most. The rest waits for the next
   * update.
   *
   * @return The number of changes
   */
  public int getMaxItemsPerUpdate() {
    return maxItemsPerUpdate;
  }

  /**
   * Sets how many changes one update to a browser carries at most.
   *
   * @param maxItemsPerUpdate The number of changes
   */
  public void setMaxItemsPerUpdate(
      int maxItemsPerUpdate) {
    this.maxItemsPerUpdate = maxItemsPerUpdate;
  }

  /**
   * How many ids of user tasks and workflows together a stream remembers as shown in its
   * browser. Above that the stream forgets the older ones and asks the browser to load its lists
   * again.
   *
   * @return The number of ids
   */
  public int getMaxKnownIdsPerStream() {
    return maxKnownIdsPerStream;
  }

  /**
   * Sets how many ids a stream remembers as shown in its browser.
   *
   * @param maxKnownIdsPerStream The number of ids, at least one
   */
  public void setMaxKnownIdsPerStream(
      int maxKnownIdsPerStream) {
    this.maxKnownIdsPerStream = maxKnownIdsPerStream;
  }

  /**
   * How many update streams one user may have open at one instance of the cockpit. Each open
   * browser tab has one. If a user opens one more, their oldest stream ends.
   *
   * @return The number of streams
   */
  public int getMaxStreamsPerUser() {
    return maxStreamsPerUser;
  }

  /**
   * Sets how many update streams one user may have open at one instance of the cockpit.
   *
   * @param maxStreamsPerUser The number of streams, at least one
   */
  public void setMaxStreamsPerUser(
      int maxStreamsPerUser) {
    this.maxStreamsPerUser = maxStreamsPerUser;
  }

}
