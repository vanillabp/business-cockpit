package io.vanillabp.cockpit.extension.quarkus;

import java.util.Optional;

import org.eclipse.microprofile.config.Config;

import io.vanillabp.cockpit.extension.config.CockpitSettings;
import io.vanillabp.cockpit.extension.config.ConfigurationKeys;

/**
 * Puts the keys which hold a time and are written with an empty value back into the settings.
 * <p>
 * MicroProfile Config treats an empty value as a value which is not there, so the mapping
 * {@link CockpitOverlayProperties} cannot tell <code>connect-timeout=</code> from a key nobody
 * wrote. Spring Boot hands the empty text over, and the core refuses it, because only a key which
 * is not set keeps its default. To refuse it on Quarkus as well, this class reads the value each
 * time key has before any conversion. That value still shows the empty text.
 */
final class EmptyTimeValues {

  private EmptyTimeValues() {
  }

  /**
   * The settings, with every time key which the mapping missed because its value is empty.
   * <p>
   * A section which the mapping did not build at all is left out. The core reads the timeouts of a
   * section only together with its address, and a section with an address is always built.
   *
   * @param settings What the mapping read
   * @param config The configuration of the application, which still has the keys with an empty
   *          value
   * @return The settings with the empty values as written
   */
  static CockpitSettings addedTo(
      final CockpitSettings settings,
      final Config config) {

    final var rest = settings.rest();
    if (rest == null) {
      return settings;
    }
    return new CockpitSettings(
        settings.userTasksEnabled(), settings.workflowListEnabled(), settings.templateLoaderPath(), settings
            .initiatorSource(), new CockpitSettings.Rest(
                rest.baseUrl(), orEmptyValue(rest.connectTimeout(), ConfigurationKeys.REST_CONNECT_TIMEOUT,
                    config), orEmptyValue(rest.readTimeout(), ConfigurationKeys.REST_READ_TIMEOUT, config), rest
                        .verifySsl(), rest
                            .sslTruststoreFilename(), rest.sslTruststorePassword(), rest.proxy(), withEmptyValues(
                                rest.authentication(), config)), settings.kafka(), settings.workflowModules());

  }

  private static CockpitSettings.Authentication withEmptyValues(
      final CockpitSettings.Authentication authentication,
      final Config config) {

    if ((authentication == null) || (authentication.oauth() == null)) {
      return authentication;
    }
    final var oauth = authentication.oauth();
    return new CockpitSettings.Authentication(
        authentication.basic(), authentication.username(), authentication.password(), new CockpitSettings.OAuth(
            oauth.baseUrl(), oauth.clientId(), oauth.clientSecret(), oauth.basic(), orEmptyValue(
                oauth.connectTimeout(), ConfigurationKeys.REST_OAUTH_PREFIX + ConfigurationKeys.CONNECT_TIMEOUT,
                config), orEmptyValue(
                    oauth.readTimeout(), ConfigurationKeys.REST_OAUTH_PREFIX + ConfigurationKeys.READ_TIMEOUT,
                    config), oauth.verifySsl(), oauth.sslTruststoreFilename(), oauth.sslTruststorePassword(), oauth
                        .proxy()));

  }

  /**
   * The value the mapping read, or the empty value as written if the mapping saw none.
   */
  private static String orEmptyValue(
      final String mapped,
      final String key,
      final Config config) {

    if (mapped != null) {
      return mapped;
    }
    return Optional
        .ofNullable(config.getConfigValue(ConfigurationKeys.globalKey(key)).getRawValue())
        .filter(String::isBlank)
        .orElse(null);

  }

}
