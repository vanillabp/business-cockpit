package io.vanillabp.cockpit.config.startup;

import java.util.stream.Collectors;

import org.springframework.boot.context.properties.bind.UnboundConfigurationPropertiesException;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.Ordered;

/**
 * Explains a key below {@code mongodb.changesets} which ended the start. The changeset library
 * reads {@code mongodb.changesets.mode}, so a developer who knows the library sets it. But the
 * cockpit binds the prefix {@code mongodb} strictly, and it hands its own {@code mongodb.mode} to
 * the library. Without this analyzer the start ends with Spring Boot's report about an unbound
 * key, which does not say which key to use instead.
 * <p>
 * Any other unbound key is left to Spring Boot's own analyzer, because this one answers
 * {@code null} for it.
 * <p>
 * Registered in {@code META-INF/spring.factories}, which is where Spring Boot looks for failure
 * analyzers.
 */
public class ChangesetKeyIsSetFailureAnalyzer extends AbstractFailureAnalyzer<UnboundConfigurationPropertiesException> implements Ordered {

  /**
   * The prefix of the keys the changeset library reads.
   */
  static final ConfigurationPropertyName CHANGESET_KEYS = ConfigurationPropertyName.of("mongodb.changesets");

  /**
   * Creates the analyzer. Spring Boot creates it from {@code META-INF/spring.factories}.
   */
  public ChangesetKeyIsSetFailureAnalyzer() {
  }

  /**
   * Spring Boot asks the analyzers in their order and takes the first answer. Its own analyzer of
   * an unbound key has no order, so without one here the order of the jars on the class path
   * would decide whose report the developer sees.
   */
  @Override
  public int getOrder() {
    return Ordered.HIGHEST_PRECEDENCE;
  }

  @Override
  protected FailureAnalysis analyze(
      final Throwable rootFailure,
      final UnboundConfigurationPropertiesException cause) {

    final var changesetKeys = cause
        .getUnboundProperties()
        .stream()
        .filter(property -> CHANGESET_KEYS.isAncestorOf(property.getName()))
        .sorted()
        .map(ChangesetKeyIsSetFailureAnalyzer::describe)
        .collect(Collectors.joining("\n  "));
    if (changesetKeys.isEmpty()) {
      return null;
    }

    final var description = """
        The configuration sets keys below 'mongodb.changesets':

          %s

        The changeset library reads these keys, but the Business Cockpit does not let them through. \
        It hands the value of its own key 'mongodb.mode' to the library.""".formatted(changesetKeys);

    final var action = """
        Remove the keys below 'mongodb.changesets' and set 'mongodb.mode' instead, for example:

            mongodb:
              mode: AZURE_COSMOS_MONGO_4_2

        The cockpit passes this value on to the changeset library.""";

    return new FailureAnalysis(description, action, cause);

  }

  private static String describe(
      final ConfigurationProperty property) {

    final var origin = property.getOrigin();
    return "'"
        + property.getName()
        + "'"
        + ((origin != null)
            ? " (from "
                + origin
                + ")"
            : "");

  }

}
