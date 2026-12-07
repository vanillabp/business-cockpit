package io.vanillabp.cockpit.config.startup;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/**
 * The auto-configurations of the module {@code commons}, which no longer exists, and the names they
 * have now.
 * <p>
 * Spring Boot refuses an entry of {@code spring.autoconfigure.exclude} only while the class it
 * names is on the class path. The classes below {@code io.vanillabp.cockpit.commons} are gone, so
 * Spring Boot reads such an entry and ignores it. An application which switched something off by an
 * old name then runs it, without a word. So {@link StartupConfigurationCheck} stops the start and
 * names the new class.
 */
final class OldAutoConfigurationNames {

  /** The key which lists the auto-configurations Spring Boot leaves out. */
  static final String EXCLUDE = "spring.autoconfigure.exclude";

  /** The package of the module {@code commons}. Nothing is left below it. */
  static final String OLD_PACKAGE = "io.vanillabp.cockpit.commons.";

  /** Each old name, with the new one. The same table is in the repository's UPGRADE.md. */
  private static final Map<String, String> NEW_NAMES = newNames();

  private static Map<String, String> newNames() {

    final var newNames = new LinkedHashMap<String, String>();
    newNames.put(
        "io.vanillabp.cockpit.commons.mongo.changesets.ChangesetAutoConfiguration",
        "com.phactum.mongodb.changesets.ChangesetAutoConfiguration");
    newNames.put(
        "io.vanillabp.cockpit.commons.mongo.BusinessCockpitMongoDbAutoConfiguration",
        "io.vanillabp.cockpit.mongo.BusinessCockpitMongoDbAutoConfiguration");
    newNames.put(
        "io.vanillabp.cockpit.commons.mongo.ChangesetPropertiesAutoConfiguration",
        "io.vanillabp.cockpit.mongo.ChangesetPropertiesAutoConfiguration");
    return newNames;

  }

  private OldAutoConfigurationNames() {
  }

  /**
   * The entries of {@code spring.autoconfigure.exclude} which name a class of the module
   * {@code commons}. Every other entry is left alone. The key is read the way Spring Boot reads
   * it, so a list separated by commas and a list with an index both count.
   *
   * @param environment The configuration of the application
   * @return One line per old name, with the new name or, if there is none, that the class is gone
   */
  static List<String> excludedIn(
      final Environment environment) {

    return Binder
        .get(environment)
        .bind(EXCLUDE, String[].class)
        .map(Arrays::stream)
        .orElseGet(Stream::empty)
        .map(String::trim)
        .filter(name -> name.startsWith(OLD_PACKAGE))
        .distinct()
        .map(OldAutoConfigurationNames::whatBecameOf)
        .toList();

  }

  private static String whatBecameOf(
      final String oldName) {

    final var newName = NEW_NAMES.get(oldName);
    if (newName == null) {
      return "'%s': this class is gone, and no auto-configuration takes its place.".formatted(oldName);
    }
    return "'%s': the class is now '%s'.".formatted(oldName, newName);

  }

}
