package io.vanillabp.cockpit.config.startup;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.cloud.CloudPlatform;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.support.ServletContextPropertySource;
import org.springframework.web.context.support.StandardServletEnvironment;

/**
 * Finds out whether Tomcat believes the forwarded headers of every client in a private network.
 * Such a client can then claim any host, scheme, port and client address.
 * <p>
 * Tomcat reads the headers for one of two reasons: the strategy asks for it, or one of the keys
 * {@code server.tomcat.remoteip.remote-ip-header} and
 * {@code server.tomcat.remoteip.protocol-header} is set. The keys work with every strategy. With the
 * strategy {@code framework} and without these keys there is nothing to find here: Spring reads the
 * headers then, and the keys of Tomcat play no part.
 * <p>
 * Spring Boot and Tomcat read the keys named here, the cockpit only looks at them. They are read as
 * text, because the classes behind them differ between Spring Boot 4.1 and 4.2 and the cockpit runs
 * on both.
 */
final class ForwardedHeaders {

  /** Says who reads the forwarded headers. Spring Boot 4.2 deprecates it, but still reads it. */
  static final String STRATEGY = "server.forward-headers-strategy";

  /** Takes the place of {@link #STRATEGY} since Spring Boot 4.2. */
  static final String STRATEGY_SINCE_4_2 = "server.request.header.forwarded.strategy";

  /** The clients whose forwarded headers Tomcat believes. */
  static final String INTERNAL_PROXIES = "server.tomcat.remoteip.internal-proxies";

  private static final String REMOTE_IP_HEADER = "server.tomcat.remoteip.remote-ip-header";

  private static final String PROTOCOL_HEADER = "server.tomcat.remoteip.protocol-header";

  /**
   * Each of these keys makes Tomcat read the forwarded headers, whatever the strategy is. Spring
   * Boot keeps that for applications which are older than the strategy.
   */
  private static final List<String> KEYS_WHICH_MAKE_TOMCAT_READ_THE_HEADERS = List.of(
      REMOTE_IP_HEADER, PROTOCOL_HEADER);

  /** Spring Boot reads {@link #STRATEGY_SINCE_4_2} if it has this class. */
  private static final String STRATEGY_CLASS_SINCE_4_2 = "org.springframework.boot.web.server.autoconfigure.ForwardedHeaderStrategy";

  /** By its name, because an application may run on another server and leave Tomcat out. */
  private static final String TOMCAT_FACTORY = "org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory";

  private ForwardedHeaders() {
  }

  /**
   * Why Tomcat believes the forwarded headers of every client in a private network, as the start of
   * a sentence. Empty if it does not, or if the application says that it wants this.
   * <p>
   * {@code server.tomcat.remoteip.trusted-proxies} plays no part. It adds clients Tomcat believes
   * and takes none away. An empty {@code internal-proxies} counts as set, because Tomcat then
   * believes nobody.
   *
   * @param environment The configuration of the application
   * @param beanFactory The bean definitions of the application, which show the server it runs on
   * @param classLoader Loads the classes of the application
   * @return The reason, or empty if there is nothing to warn about
   */
  static Optional<String> whyEveryPrivateNetworkIsTrusted(
      final Environment environment,
      final ConfigurableListableBeanFactory beanFactory,
      final ClassLoader classLoader) {

    if (CockpitConfiguration.writtenValueOf(environment, INTERNAL_PROXIES)
        .isPresent() || isTrustedOnPurpose(environment) || !startsItsOwnTomcat(environment, beanFactory, classLoader)) {
      return Optional.empty();
    }
    return whyTomcatReadsTheHeaders(environment, classLoader);

  }

  /**
   * The key which switches the headers off in this application. An application which already set one
   * of the two keys has to change that one, because Spring Boot 4.2 refuses to start with both.
   *
   * @param environment The configuration of the application
   * @param classLoader Loads the classes of the application
   * @return The name of the key
   */
  static String strategyKeyToWrite(
      final Environment environment,
      final ClassLoader classLoader) {

    return CockpitConfiguration.isMissing(environment, STRATEGY) && knowsTheKeySince42(classLoader)
        ? STRATEGY_SINCE_4_2
        : STRATEGY;

  }

  /**
   * The keys which make Tomcat read the headers whatever the strategy is. Spring Boot ignores such a
   * key if its value is empty or blank, so it does not count then.
   *
   * @param environment The configuration of the application
   * @return The names of the keys which are set
   */
  static List<String> keysWhichOutweighTheStrategy(
      final Environment environment) {

    return KEYS_WHICH_MAKE_TOMCAT_READ_THE_HEADERS
        .stream()
        .filter(key -> !CockpitConfiguration.isMissing(environment, key))
        .toList();

  }

  /**
   * The names of the headers Tomcat takes the host, the scheme, the port and the address of the
   * client from. An application can change each of them.
   *
   * @param environment The configuration of the application
   * @return The names of the four headers
   */
  static List<String> headersTomcatReads(
      final Environment environment) {

    return List.of(
        CockpitConfiguration.valueOf(environment, "server.tomcat.remoteip.host-header").orElse("X-Forwarded-Host"),
        CockpitConfiguration.valueOf(environment, PROTOCOL_HEADER).orElse("X-Forwarded-Proto"),
        CockpitConfiguration.valueOf(environment, "server.tomcat.remoteip.port-header").orElse("X-Forwarded-Port"),
        CockpitConfiguration.valueOf(environment, REMOTE_IP_HEADER).orElse("X-Forwarded-For"));

  }

  /**
   * Whether the headers are still read once the {@link #keysWhichOutweighTheStrategy} are gone, by
   * Tomcat or by Spring. Only the strategy {@code none} ends that.
   *
   * @param environment The configuration of the application
   * @param classLoader Loads the classes of the application
   * @return {@code true} if the strategy switches the headers on
   */
  static boolean theStrategySwitchesTheHeadersOn(
      final Environment environment,
      final ClassLoader classLoader) {

    return whyTheStrategyLetsTomcatReadTheHeaders(environment, classLoader)
        .isPresent() || springReadsTheHeaders(environment, classLoader);

  }

  /**
   * Whether the strategy is {@code framework}. Spring then believes the headers of every client,
   * whatever Tomcat trusts.
   *
   * @param environment The configuration of the application
   * @param classLoader Loads the classes of the application
   * @return {@code true} if Spring reads the headers
   */
  static boolean springReadsTheHeaders(
      final Environment environment,
      final ClassLoader classLoader) {

    return CockpitConfiguration
        .valueOf(environment, strategyKeyToWrite(environment, classLoader))
        .filter(strategy -> isTheConstant(strategy, "framework"))
        .isPresent();

  }

  private static Optional<String> whyTomcatReadsTheHeaders(
      final Environment environment,
      final ClassLoader classLoader) {

    final var reasons = new ArrayList<String>();
    keysWhichOutweighTheStrategy(environment).forEach(key -> reasons.add("'%s' is set".formatted(key)));
    whyTheStrategyLetsTomcatReadTheHeaders(environment, classLoader).ifPresent(reasons::add);
    return reasons.isEmpty()
        ? Optional.empty()
        : Optional.of(String.join(", and because ", reasons));

  }

  private static Optional<String> whyTheStrategyLetsTomcatReadTheHeaders(
      final Environment environment,
      final ClassLoader classLoader) {

    final var key = strategyKeyToWrite(environment, classLoader);
    final var strategy = CockpitConfiguration.valueOf(environment, key);
    if (strategy.isPresent()) {
      return strategy
          .filter(value -> isTheConstant(value, strategyWhichMeansTomcat(key)))
          .map(value -> "'%s' is '%s'".formatted(key, value));
    }

    return Optional
        .ofNullable(CloudPlatform.getActive(environment))
        .filter(CloudPlatform::isUsingForwardHeaders)
        .map(platform -> "'%s' is not set and Spring Boot found the platform %s".formatted(key, platform));

  }

  /**
   * The value which lets Tomcat read the headers. Spring Boot 4.2 changed it together with the key.
   *
   * @param strategyKey One of the two keys of the strategy
   * @return The value as it is written in the configuration
   */
  static String strategyWhichMeansTomcat(
      final String strategyKey) {

    return STRATEGY_SINCE_4_2.equals(strategyKey)
        ? "web-server"
        : "native";

  }

  /** Spring Boot takes a constant in any case, and with or without dashes and underscores. */
  private static boolean isTheConstant(
      final String value,
      final String constant) {

    return lettersOf(value).equals(lettersOf(constant));

  }

  private static String lettersOf(
      final String text) {

    return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");

  }

  private static boolean isTrustedOnPurpose(
      final Environment environment) {

    return Binder
        .get(environment)
        .bind(CockpitConfiguration.TRUST_FORWARDED_HEADERS_OF_PRIVATE_NETWORKS, Bindable.of(Boolean.class))
        .orElse(false);

  }

  /**
   * The keys of Tomcat only reach the Tomcat which the application starts itself. Another server
   * does not read them, and neither does a Tomcat the application is deployed into. There, the
   * servlet context exists before the first bean.
   * <p>
   * An application which declares its own bean with the return type {@code ServletWebServerFactory} is
   * not recognised and gets no warning. Before the first bean is built, only that type is known.
   */
  private static boolean startsItsOwnTomcat(
      final Environment environment,
      final ConfigurableListableBeanFactory beanFactory,
      final ClassLoader classLoader) {

    if (environment instanceof ConfigurableEnvironment configurable && configurable
        .getPropertySources()
        .get(
            StandardServletEnvironment.SERVLET_CONTEXT_PROPERTY_SOURCE_NAME) instanceof ServletContextPropertySource) {
      return false;
    }
    return ClassUtils.isPresent(TOMCAT_FACTORY, classLoader) && beanFactory
        .getBeanNamesForType(ClassUtils.resolveClassName(TOMCAT_FACTORY, classLoader), true, false).length > 0;

  }

  private static boolean knowsTheKeySince42(
      final ClassLoader classLoader) {

    return ClassUtils.isPresent(STRATEGY_CLASS_SINCE_4_2, classLoader);

  }

}
