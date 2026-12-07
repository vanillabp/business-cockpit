package io.vanillabp.cockpit.support.configuration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Collection;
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

  /** What a key accepts at its lower end. A negative time is never accepted. */
  public enum Lowest {

    /** Zero is allowed, for example to switch something off. */
    ZERO,

    /**
     * The time has to be one millisecond or longer, because the consumer cannot work with
     * zero: a scheduler cannot run at an interval of zero, for example.
     */
    ONE_MILLISECOND

  }

  /** A number without a unit, which Spring Boot reads as milliseconds and Quarkus as seconds. */
  private static final Pattern NUMBER_WITHOUT_A_UNIT = Pattern.compile("[+-]?\\d+(\\.\\d+)?");

  /** The short form of Spring Boot and Quarkus, such as <code>5s</code> or <code>300ms</code>. */
  private static final Pattern SHORT_FORM = Pattern.compile("([+-]?\\d+(?:\\.\\d+)?)\\s*(ns|us|ms|s|m|h|d)",
      Pattern.CASE_INSENSITIVE);

  private static final BigDecimal NANOS_PER_MILLISECOND = BigDecimal.valueOf(1_000_000L);

  private static final BigDecimal NANOS_PER_SECOND = BigDecimal.valueOf(1_000_000_000L);

  private IsoDuration() {
    // static helper
  }

  /**
   * Says what is wrong with the value of a key which holds a time.
   *
   * @param key The full name of the key, as the developer writes it
   * @param text The value as it was written, before any conversion
   * @param lowest What the key accepts at its lower end
   * @return A sentence which names the key and says what to write instead, empty if the value
   *         is fine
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
   * An empty value is refused on every platform. Spring Boot hands it over as an empty text,
   * while SmallRye drops it and the default would win without a word. So a developer who
   * cleared a value to switch something off would get the default instead, and on Spring Boot
   * the start would end. The message tells them to remove the key, and which value they then
   * get.
   *
   * @param key The full name of the key, as the developer writes it
   * @param text The value as it was written, before any conversion
   * @param lowest What the key accepts at its lower end
   * @param theDefault The value the key has when it is not written, or <code>null</code> if the
   *          key has no fixed default, for example because it takes the value of a wider level
   * @return A sentence which names the key and says what to write instead, empty if the value
   *         is fine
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
    if (NUMBER_WITHOUT_A_UNIT
        .matcher(value)
        .matches()) {
      return Optional.of(aNumberWithoutAUnit(key, value, lowest));
    }
    final var shortForm = SHORT_FORM.matcher(value);
    if (shortForm.matches()) {
      final var iso = isoOf(shortForm.group(1), shortForm.group(2));
      if (iso.isNegative()) {
        return Optional
            .of("'%s' is '%s', which is negative. Write %s."
                .formatted(key, value, whatTheLowestValueIs(lowest)));
      }
      if ((lowest == Lowest.ONE_MILLISECOND) && (iso.compareTo(Duration.ofMillis(1)) < 0)) {
        return Optional
            .of("'%s' is '%s', which is %s. Write %s."
                .formatted(key, value, iso.isZero()
                    ? "zero"
                    : "shorter than one millisecond", whatTheLowestValueIs(lowest)));
      }
      return Optional
          .of("'%s' is '%s'. Write it as an ISO-8601 duration: '%s'."
              .formatted(key, value, written(iso, shortForm.group(2))));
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
    if (duration.isNegative()) {
      return Optional
          .of("'%s' is '%s', which is negative. Write %s."
              .formatted(key, value, whatTheLowestValueIs(lowest)));
    }
    try {
      duration.toMillis();
    } catch (ArithmeticException e) {
      return Optional
          .of("'%s' is '%s', which is longer than VanillaBP can count. Write at most '%s'."
              .formatted(key, value, Duration.ofMillis(Long.MAX_VALUE)));
    }
    if ((lowest == Lowest.ONE_MILLISECOND) && (duration.compareTo(Duration.ofMillis(1)) < 0)) {
      return Optional
          .of("'%s' is '%s', which is %s. Write %s."
              .formatted(key, value, duration.isZero()
                  ? "zero"
                  : "shorter than one millisecond", whatTheLowestValueIs(lowest)));
    }
    return Optional.empty();

  }

  /**
   * Parses a value which {@link #whatIsWrongWith} accepted.
   *
   * @param text The value as it was written
   * @return The duration, or <code>null</code> if the text is <code>null</code> or empty
   * @throws IllegalArgumentException If the value is no ISO-8601 duration. Call
   *           {@link #whatIsWrongWith} first to get a message which says what to write
   *           instead.
   */
  public static Duration parse(
      final String text) {

    if ((text == null) || text.isBlank()) {
      return null;
    }
    try {
      return Duration.parse(text.trim());
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException("'%s' is no ISO-8601 duration".formatted(text), e);
    }

  }

  /**
   * The one message which ends the start for every key whose time is not written as an
   * ISO-8601 duration. A platform collects the sentences of {@link #whatIsWrongWith} for all
   * keys first, so one restart is enough to fix them all.
   *
   * @param problems The sentences of {@link #whatIsWrongWith}, at least one
   * @return The exception to throw. The sentences are sorted, so the message reads the same on
   *         every start
   */
  public static IllegalStateException refusal(
      final Collection<String> problems) {

    return new IllegalStateException(
        """
            A key which holds a time takes an ISO-8601 duration only, such as 'PT10S', 'PT5M' or 'P7D'. \
            Spring Boot and Quarkus read the other forms differently, so VanillaBP reads none of them. \
            Change these values:
              %s"""
            .formatted(String.join("\n  ", problems
                .stream()
                .distinct()
                .sorted()
                .toList())));

  }

  /**
   * The message about an empty value. Every platform and every key words it the same way.
   *
   * @param key The full name of the key, as the developer writes it
   * @param theDefault The value the key has when it is not written, or <code>null</code> if the
   *          key has no fixed default
   * @return The sentence
   */
  public static String isEmpty(
      final String key,
      final Duration theDefault) {

    if (theDefault == null) {
      return "'%s' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key."
          .formatted(key);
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

    if (!duration.isZero() && (duration.toSeconds() % 86_400 == 0) && (duration.getNano() == 0)) {
      return "P%dD".formatted(duration.toDays());
    }
    return duration.toString();

  }

  private static String aNumberWithoutAUnit(
      final String key,
      final String value,
      final Lowest lowest) {

    final var amount = new BigDecimal(value);
    if (amount.signum() < 0) {
      return "'%s' is %s, a negative number without a unit. Write an ISO-8601 duration of %s."
          .formatted(key, value, whatTheLowestValueIs(lowest));
    }
    if (amount.signum() == 0) {
      return lowest == Lowest.ZERO
          ? "'%s' is %s, a number without a unit. Write it as an ISO-8601 duration: 'PT0S'.".formatted(key, value)
          : "'%s' is %s, a number without a unit. Write an ISO-8601 duration of %s."
              .formatted(key, value, whatTheLowestValueIs(lowest));
    }
    final var asMilliseconds = isoOf(value, "ms");
    final var asSeconds = isoOf(value, "s");
    final var millisecondsAreTooShort = (lowest == Lowest.ONE_MILLISECOND) && (asMilliseconds
        .compareTo(Duration.ofMillis(1)) < 0);
    if (millisecondsAreTooShort) {
      return "'%s' is %s, a number without a unit. Spring Boot reads such a number as milliseconds and Quarkus as seconds, so VanillaBP reads neither. Write an ISO-8601 duration: '%s' if you meant %s seconds."
          .formatted(key, value, asSeconds, value);
    }
    return "'%s' is %s, a number without a unit. Spring Boot reads such a number as milliseconds and Quarkus as seconds, so VanillaBP reads neither. Write an ISO-8601 duration: '%s' if you meant %s milliseconds, or '%s' if you meant %s seconds."
        .formatted(key, value, asMilliseconds, value, asSeconds, value);

  }

  private static String whatTheLowestValueIs(
      final Lowest lowest) {

    return lowest == Lowest.ZERO
        ? "'PT0S' or more"
        : "one millisecond or longer, such as 'PT5S'";

  }

  /**
   * The ISO form a developer writes. {@link Duration#toString()} writes days as hours,
   * <code>PT168H</code>, while <code>P7D</code> is what a developer meant by <code>7d</code>.
   */
  private static String written(
      final Duration duration,
      final String unit) {

    if ("d".equalsIgnoreCase(unit) && (duration.toSeconds() % 86_400 == 0) && (duration.getNano() == 0)) {
      return "P%dD".formatted(duration.toDays());
    }
    return duration.toString();

  }

  private static Duration isoOf(
      final String amount,
      final String unit) {

    final var nanos = new BigDecimal(amount).multiply(nanosOf(unit));
    try {
      final var seconds = nanos
          .divideToIntegralValue(NANOS_PER_SECOND)
          .longValueExact();
      final var rest = nanos
          .subtract(BigDecimal
              .valueOf(seconds)
              .multiply(NANOS_PER_SECOND))
          .setScale(0, RoundingMode.HALF_UP)
          .longValueExact();
      return Duration.ofSeconds(seconds, rest);
    } catch (ArithmeticException e) {
      // a number this large is no time anybody meant, so show the longest which can be counted
      return Duration.ofMillis(Long.MAX_VALUE);
    }

  }

  private static BigDecimal nanosOf(
      final String unit) {

    return switch (unit.toLowerCase(Locale.ROOT)) {
      case "ns" -> BigDecimal.ONE;
      case "us" -> BigDecimal.valueOf(1_000L);
      case "ms" -> NANOS_PER_MILLISECOND;
      case "s" -> NANOS_PER_SECOND;
      case "m" -> NANOS_PER_SECOND.multiply(BigDecimal.valueOf(60));
      case "h" -> NANOS_PER_SECOND.multiply(BigDecimal.valueOf(3_600));
      default -> NANOS_PER_SECOND.multiply(BigDecimal.valueOf(86_400));
    };

  }

}
