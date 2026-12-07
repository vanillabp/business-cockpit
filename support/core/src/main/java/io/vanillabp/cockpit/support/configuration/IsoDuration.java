package io.vanillabp.cockpit.support.configuration;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reads a configuration key which holds a time. Such a key accepts only an ISO-8601 duration, such
 * as <code>PT5S</code>, on every platform.
 * <p>
 * Spring Boot and Quarkus read a time differently. A number without a unit means milliseconds to
 * Spring Boot and seconds to Quarkus, and neither says so. Each platform also has a short form of
 * its own, such as <code>5s</code>. So the same line of configuration could mean a thousand times
 * more or less, depending on the platform. That is why the value is read as text and parsed here,
 * and why every other form ends the start. The message shows the ISO form of what was probably
 * meant, so the fix is a copy and paste.
 * <p>
 * The extension of the cockpit ({@code extensions-commons}) has the same class for its own keys,
 * because it compiles against no other module of the cockpit.
 * <p>
 * Copies of this class: io.vanillabp.cockpit.extension.config.IsoDuration, and
 * io.vanillabp.integration.adapter.migration.config.IsoDuration in
 * vanillabp/adapter-platform-integration (migration-adapter/runtime). Keep the messages the same in
 * all three.
 */
public final class IsoDuration {

  /** What a key accepts at its lower end. */
  public enum Lowest {

    /** Zero is allowed, for example to switch something off. */
    ZERO,

    /** The time has to be one millisecond or longer. */
    ONE_MILLISECOND

  }

  /** A number without a unit, which Spring Boot reads as milliseconds and Quarkus as seconds. */
  private static final Pattern BARE_NUMBER = Pattern.compile("[+-]?\\d+");

  /** The short form of Spring Boot and Quarkus, such as <code>5s</code> or <code>300ms</code>. */
  private static final Pattern SHORT_FORM = Pattern.compile("([+-]?\\d+)\\s*(ns|us|ms|s|m|h|d)",
      Pattern.CASE_INSENSITIVE);

  private IsoDuration() {
    // static helper
  }

  /**
   * Says what is wrong with the value of a key which has no fixed default.
   *
   * @param key The full name of the key, as the developer writes it
   * @param text The value as it was written
   * @param lowest What the key accepts at its lower end
   * @return A sentence which names the key and says what to write instead, empty if the value is
   *         fine
   */
  public static Optional<String> whatIsWrongWith(
      final String key,
      final String text,
      final Lowest lowest) {

    return whatIsWrongWith(key, text, lowest, null);

  }

  /**
   * Says what is wrong with the value of a key which holds a time, and names the default in the
   * message about an empty value.
   * <p>
   * An empty value is refused on every platform. Spring Boot hands it over as an empty text, while
   * Quarkus drops it and the default would win without a word. The message tells the developer to
   * remove the key, and which value they get then.
   *
   * @param key The full name of the key, as the developer writes it
   * @param text The value as it was written
   * @param lowest What the key accepts at its lower end
   * @param theDefault The value the key has when it is not written, or <code>null</code> if the key
   *          has no fixed default
   * @return A sentence which names the key and says what to write instead, empty if the value is
   *         fine
   */
  public static Optional<String> whatIsWrongWith(
      final String key,
      final String text,
      final Lowest lowest,
      final Duration theDefault) {

    final var value = text == null
        ? ""
        : text.trim();
    if (value.isEmpty()) {
      return Optional.of(isEmpty(key, theDefault));
    }
    if (BARE_NUMBER.matcher(value).matches()) {
      if (value.startsWith("-")) {
        return Optional
            .of("'%s' is %s, a negative number without a unit. Write an ISO-8601 duration of %s."
                .formatted(key, value, whatTheLowestValueIs(lowest)));
      }
      return Optional
          .of(
              "'%s' is %s, a number without a unit. Spring Boot would read it as milliseconds and Quarkus as seconds, so it is read as neither. Write an ISO-8601 duration: '%s' if you meant %s milliseconds."
                  .formatted(key, value, isoOf(value, ChronoUnit.MILLIS), value));
    }
    final var shortForm = SHORT_FORM.matcher(value);
    if (shortForm.matches()) {
      if (value.startsWith("-")) {
        return Optional
            .of("'%s' is '%s', which is negative. Write an ISO-8601 duration of %s."
                .formatted(key, value, whatTheLowestValueIs(lowest)));
      }
      return Optional
          .of("'%s' is '%s'. Write it as an ISO-8601 duration: '%s'."
              .formatted(key, value, isoOf(shortForm.group(1), unitOf(shortForm.group(2)))));
    }
    final Duration duration;
    try {
      duration = Duration.parse(value);
    } catch (DateTimeParseException e) {
      return Optional
          .of(
              "'%s' is '%s', which is no ISO-8601 duration. Write one such as 'PT5S' for five seconds, 'PT5M' for five minutes or 'P1D' for one day."
                  .formatted(key, value));
    }
    final long millis;
    try {
      millis = duration.toMillis();
    } catch (ArithmeticException e) {
      return Optional
          .of("'%s' is '%s', which is longer than can be counted. Write at most '%s'."
              .formatted(key, value, Duration.ofMillis(Long.MAX_VALUE)));
    }
    if (duration.isNegative()) {
      return Optional
          .of("'%s' is '%s', which is negative. Write %s."
              .formatted(key, value, whatTheLowestValueIs(lowest)));
    }
    if ((lowest == Lowest.ONE_MILLISECOND) && (millis < 1)) {
      return Optional
          .of("'%s' is '%s', which is shorter than one millisecond. Write %s."
              .formatted(key, value, whatTheLowestValueIs(lowest)));
    }
    return Optional.empty();

  }

  /**
   * Parses a value which {@link #whatIsWrongWith} accepted.
   *
   * @param text The value as it was written
   * @return The duration
   * @throws IllegalArgumentException If the value is no ISO-8601 duration. Call
   *           {@link #whatIsWrongWith} first to get a message which says what to write instead.
   */
  public static Duration parse(
      final String text) {

    try {
      return Duration.parse(text.trim());
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException("'%s' is no ISO-8601 duration".formatted(text), e);
    }

  }

  /**
   * The message about an empty value. Every platform and every key words it the same way.
   *
   * @param key The full name of the key, as the developer writes it
   * @param theDefault The value the key has when it is not written, or <code>null</code> if the key
   *          has no fixed default
   * @return The sentence
   */
  public static String isEmpty(
      final String key,
      final Duration theDefault) {

    if (theDefault == null) {
      return "'%s' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.".formatted(key);
    }
    return "'%s' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default '%s'."
        .formatted(key, written(theDefault));

  }

  /**
   * The ISO form a developer writes. {@link Duration#toString()} writes days as hours,
   * <code>PT168H</code>, while a developer writes <code>P7D</code>.
   *
   * @param duration The duration to write
   * @return Whole days as <code>P7D</code>, everything else as {@link Duration#toString()}
   */
  public static String written(
      final Duration duration) {

    if (!duration.isZero() && ((duration.toSeconds() % 86_400) == 0) && (duration.getNano() == 0)) {
      return "P%dD".formatted(duration.toDays());
    }
    return duration.toString();

  }

  private static String whatTheLowestValueIs(
      final Lowest lowest) {

    return lowest == Lowest.ZERO
        ? "'PT0S' or more"
        : "a duration of one millisecond or longer, such as 'PT5S'";

  }

  private static String isoOf(
      final String amount,
      final ChronoUnit unit) {

    try {
      final var number = Long.parseLong(amount);
      if (unit == ChronoUnit.DAYS) {
        // Duration writes days as hours, PT168H, while P7D is what a developer writes. ofDays
        // throws for a number of days no duration can hold
        return "P%dD".formatted(Duration.ofDays(number).toDays());
      }
      return Duration.of(number, unit).toString();
    } catch (ArithmeticException | NumberFormatException e) {
      // a number this large is no time anybody meant, so show the form with a small one
      return "PT5S";
    }

  }

  private static ChronoUnit unitOf(
      final String unit) {

    return switch (unit.toLowerCase(Locale.ROOT)) {
      case "ns" -> ChronoUnit.NANOS;
      case "us" -> ChronoUnit.MICROS;
      case "ms" -> ChronoUnit.MILLIS;
      case "s" -> ChronoUnit.SECONDS;
      case "m" -> ChronoUnit.MINUTES;
      case "h" -> ChronoUnit.HOURS;
      default -> ChronoUnit.DAYS;
    };

  }

}
