package io.vanillabp.cockpit.support.rest.httpservice;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpComponentsClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpCookieHandling;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.boot.http.client.JdkClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.ApiversionProperties;
import org.springframework.boot.http.client.autoconfigure.HttpClientSettingsPropertyMapper;
import org.springframework.boot.http.client.autoconfigure.PropertiesApiVersionInserter;
import org.springframework.boot.ssl.NoSuchSslBundleException;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.util.ClassUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.HttpServiceGroup;

import io.vanillabp.cockpit.support.configuration.IsoDuration;

/**
 * Configures every HTTP service group of the application from the keys below the group's prefix
 * (see {@link HttpServiceGroupPrefix}), and adds what Spring Boot has no key for:
 * <ul>
 * <li>A missing or broken {@code base-url} stops the start and names the key. Spring Boot would
 * build the client and fail only at the first request.</li>
 * <li>The path of an API, declared by a client module as an {@link HttpServiceApiPath} bean, is
 * added to the {@code base-url} of every group with an interface of that API. So {@code base-url}
 * is the address of the server only. A {@code base-url} which ends with the path stops the start,
 * because each call would hold it twice.</li>
 * <li>A proxy, with or without login: {@code proxy.*}.</li>
 * <li>{@code verify-ssl: false}, which trusts every server.</li>
 * <li>Retries ({@code retry.*}) and logging with bodies ({@code log}).</li>
 * <li>The number of connections to the server at the same time: {@code connection-pool-size}.</li>
 * <li>A bearer token of the OAuth client credentials grant: {@code oauth.*}.</li>
 * <li>A group follows redirects unless its own {@code redirects} key says otherwise.
 * {@code spring.http.clients.redirects}, the key for all clients of the application, does not
 * reach it, because Spring Cloud Gateway sets that key to {@code dont-follow} for its routes. The
 * gateway also hands the request factory of that key to every client through a
 * {@code RestClientCustomizer}, so {@link RequestFactoryAfterTheCustomizers} puts the factory of
 * the group back after the customizers.</li>
 * <li>A group which sends the cookie of the user's request along, see
 * {@link ForwardsTheUsersCookie}, keeps no cookies of its own. {@code spring.http.clients.cookie-handling}
 * does not reach it, and its own key {@code cookie-handling} stops the start unless it is
 * {@code disable}: the one HTTP client of the group would keep one store of cookies for all
 * users.</li>
 * <li>A key below the prefix which no setting reads stops the start, so a typo does not go
 * unnoticed.</li>
 * </ul>
 * It runs right after Spring Boot's own configurer, which applies
 * {@code spring.http.serviceclient.<group>.*}, and before {@code RestClientCustomizer} beans and
 * the application's own configurers, so those can still change everything but the request factory
 * of a group, which {@link RequestFactoryAfterTheCustomizers} puts back after the customizers.
 * <p>
 * Every problem of every group is collected first. Then one {@link HttpServiceClientsMisconfigured}
 * lists them all, so a developer sees every missing key after one restart.
 */
public class HttpServiceClientConventions implements RestClientHttpServiceGroupConfigurer {

  /** Spring Boot's properties configurer has HIGHEST_PRECEDENCE + 10, its customizer configurer 0. */
  public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 20;

  /**
   * The timeouts of the REST client of version 1, for a group which sets none, neither itself
   * nor for all clients in {@code spring.http.clients.*}. Without them the JDK's HttpClient waits
   * without end.
   */
  static final HttpClientSettings DEFAULT_SETTINGS = HttpClientSettings.defaults()
      .withTimeouts(Duration.ofMillis(1500), Duration.ofSeconds(10));

  private static final Logger logger = LoggerFactory.getLogger(HttpServiceClientConventions.class);

  /**
   * The keys of a group which hold a time, and what each accepts at its lower end. A timeout of
   * zero would wait without end, and a token without a lifetime would be fetched for every
   * request. A pause of zero between retries and a token renewed only when it expires both work.
   */
  static final Map<String, IsoDuration.Lowest> TIME_KEYS = Map
      .of(
          "connect-timeout", IsoDuration.Lowest.ONE_MILLISECOND,
          "read-timeout", IsoDuration.Lowest.ONE_MILLISECOND,
          "retry.period", IsoDuration.Lowest.ZERO,
          "retry.max-period", IsoDuration.Lowest.ZERO,
          "oauth.renew-before", IsoDuration.Lowest.ZERO,
          "oauth.lifetime-without-expires-in", IsoDuration.Lowest.ONE_MILLISECOND);


  private static final String OAUTH_CLASS = "org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor";

  private final Environment environment;

  private final @Nullable SslBundles sslBundles;

  private final HttpClientSettingsPropertyMapper settingsMapper;

  private final ClientHttpRequestFactoryBuilder<?> requestFactoryBuilder;

  private final Map<String, String> prefixes;

  private final List<HttpServiceApiPath> apiPaths;

  private final List<ForwardsTheUsersCookie> cookieForwarders;

  /**
   * The settings a group gets for what it does not set itself. Its timeouts are the defaults which
   * the message about an empty timeout names.
   */
  private final HttpClientSettings forAllClients;

  /** The request factory each group got, for {@link RequestFactoryAfterTheCustomizers}. */
  private final Map<String, ClientHttpRequestFactory> requestFactories = new ConcurrentHashMap<>();

  /**
   * Creates the conventions. Two prefixes for one group stop the start here already.
   *
   * @param environment           where the keys are read from
   * @param sslBundles            the SSL bundles of the application, or {@code null} if it has none
   * @param defaultSettings       the settings for all clients, from {@code spring.http.clients.*}
   * @param requestFactoryBuilder Spring Boot's, so its {@code ClientHttpRequestFactoryBuilderCustomizer}
   *                              beans apply. {@code null} builds with the JDK's HttpClient.
   * @param prefixes              where the keys of the groups live which do not use Spring Boot's
   *                              place
   * @param apiPaths              the paths of APIs which the groups with their interfaces add to
   *                              their address
   */
  public HttpServiceClientConventions(
      final Environment environment,
      final @Nullable SslBundles sslBundles,
      final @Nullable HttpClientSettings defaultSettings,
      final @Nullable ClientHttpRequestFactoryBuilder<?> requestFactoryBuilder,
      final List<HttpServiceGroupPrefix> prefixes,
      final List<HttpServiceApiPath> apiPaths) {

    this(environment, sslBundles, defaultSettings, requestFactoryBuilder, prefixes, apiPaths, List.of());

  }

  /**
   * Creates the conventions. Two prefixes for one group stop the start here already.
   *
   * @param environment           where the keys are read from
   * @param sslBundles            the SSL bundles of the application, or {@code null} if it has none
   * @param defaultSettings       the settings for all clients, from {@code spring.http.clients.*}
   * @param requestFactoryBuilder Spring Boot's, so its {@code ClientHttpRequestFactoryBuilderCustomizer}
   *                              beans apply. {@code null} builds with the JDK's HttpClient.
   * @param prefixes              where the keys of the groups live which do not use Spring Boot's
   *                              place
   * @param apiPaths              the paths of APIs which the groups with their interfaces add to
   *                              their address
   * @param cookieForwarders      say which groups send the cookie of the user's request along, so
   *                              they keep no cookies of their own
   */
  public HttpServiceClientConventions(
      final Environment environment,
      final @Nullable SslBundles sslBundles,
      final @Nullable HttpClientSettings defaultSettings,
      final @Nullable ClientHttpRequestFactoryBuilder<?> requestFactoryBuilder,
      final List<HttpServiceGroupPrefix> prefixes,
      final List<HttpServiceApiPath> apiPaths,
      final List<ForwardsTheUsersCookie> cookieForwarders) {

    this.cookieForwarders = List.copyOf(cookieForwarders);
    this.environment = environment;
    this.sslBundles = sslBundles;
    // a group follows redirects unless its own 'redirects' key says otherwise, whatever
    // 'spring.http.clients.redirects' says for all clients: Spring Cloud Gateway sets that key to
    // 'dont-follow' for its routes, and that must not change how the clients of support behave
    forAllClients = defaultSettings == null
        ? DEFAULT_SETTINGS
        : defaultSettings.orElse(DEFAULT_SETTINGS);
    this.settingsMapper = new HttpClientSettingsPropertyMapper(sslBundles, forAllClients
        .withRedirects(HttpRedirects.FOLLOW));
    this.requestFactoryBuilder = requestFactoryBuilder == null
        ? ClientHttpRequestFactoryBuilder.jdk()
        : requestFactoryBuilder;
    this.apiPaths = List.copyOf(apiPaths);
    this.prefixes = new HashMap<>();
    final var declaredTwice = new TreeSet<String>();
    prefixes.forEach(prefix -> {
      final var earlier = this.prefixes.put(prefix.group(), prefix.prefix());
      if ((earlier != null) && !earlier.equals(prefix.prefix())) {
        declaredTwice.add("""
            The HTTP service group '%s' has two prefixes, '%s' and '%s'. Keep one of the two \
            HttpServiceGroupPrefix beans. To give two workflow modules different keys for the same \
            API, import the API into one group per module, each with a prefix of its own."""
            .formatted(prefix.group(), earlier, prefix.prefix()));
      }
    });
    if (!declaredTwice.isEmpty()) {
      throw new HttpServiceClientsMisconfigured(List.copyOf(declaredTwice));
    }

  }

  @Override
  public int getOrder() {
    return ORDER;
  }

  /**
   * The request factory the keys of a group built.
   *
   * @param group the name of the HTTP service group
   * @return the factory, or empty for a group these conventions did not configure
   */
  Optional<ClientHttpRequestFactory> requestFactoryOf(
      final String group) {

    return Optional.ofNullable(requestFactories.get(group));

  }

  @Override
  public void configureGroups(
      final Groups<RestClient.Builder> groups) {

    final var problems = new ArrayList<String>();
    final var configured = new HashSet<String>();
    groups.forEachClient((
        group,
        builder) -> {
      configured.add(group.name());
      problems.addAll(configure(group, builder));
    });

    final var unknownGroups = new TreeSet<>(prefixes.keySet());
    unknownGroups.removeAll(configured);
    unknownGroups.forEach(group -> problems.add("""
        An HttpServiceGroupPrefix names the HTTP service group '%s', but there is no such group. \
        The groups are %s. Check the name in '@ImportHttpServices(group = ...)'."""
        .formatted(group, new TreeSet<>(configured))));

    if (!problems.isEmpty()) {
      throw new HttpServiceClientsMisconfigured(problems);
    }

  }

  /** The prefix of the group's keys. */
  String prefixOf(
      final String groupName) {

    return prefixes.getOrDefault(groupName, HttpServiceGroupPrefix.springBootPrefixOf(groupName));

  }

  /** Configures one group and answers its problems, or nothing if there are none. */
  private List<String> configure(
      final HttpServiceGroup group,
      final RestClient.Builder builder) {

    final var name = group.name();
    final var prefix = prefixOf(name);
    final var problems = new ArrayList<String>();

    UnreadKeys.below(environment, prefix).forEach(key -> problems.add("""
        The key '%s' of the HTTP service group '%s' is read by nobody. Check its spelling. The \
        support README lists every key."""
        .formatted(key, name)));
    final var springBootPrefix = HttpServiceGroupPrefix.springBootPrefixOf(name);
    if (!prefix.equals(springBootPrefix) && UnreadKeys.anyBelow(environment, springBootPrefix)) {
      problems.add("""
          The HTTP service group '%s' reads its keys below '%s', but there are keys below '%s' as \
          well. Move them below '%s'."""
          .formatted(name, prefix, springBootPrefix, prefix));
    }

    // read as text first, because Spring Boot's binding would take 1500 as milliseconds and 5s
    // as five seconds, while Quarkus reads the same text differently
    final var timesWhichAreNoIsoDuration = timesWhichAreNoIsoDuration(prefix);
    problems.addAll(timesWhichAreNoIsoDuration);

    final HttpServiceGroupProperties keys;
    try {
      keys = Binder.get(environment)
          .bind(prefix, Bindable.of(HttpServiceGroupProperties.class))
          .orElseGet(HttpServiceGroupProperties::new);
    } catch (RuntimeException e) {
      // a time the binding cannot read was named above already, with what to write instead
      if (timesWhichAreNoIsoDuration.isEmpty()) {
        problems.add("""
            The keys of the HTTP service group '%s' below '%s' cannot be read: %s"""
            .formatted(name, prefix, messagesOf(e)));
      }
      return problems;
    }

    final var apiPath = apiPathOf(group, problems);
    if (checkBaseUrl(name, prefix, keys, problems) && (apiPath != null)) {
      checkBaseUrlLeavesOutTheApiPath(name, prefix, keys, apiPath, problems);
    }
    checkProxy(name, prefix, keys, problems);
    checkRetry(name, prefix, keys, problems);
    final var useOAuth = keys.getOauth().getTokenUri() != null;
    if (useOAuth) {
      checkOAuth(name, prefix, keys, problems);
    }
    final var forwardsTheUsersCookie = forwardsTheUsersCookie(group);
    if (forwardsTheUsersCookie) {
      checkNoCookieHandling(name, prefix, keys, problems);
    }
    final var requestFactory = requestFactory(name, prefix, keys, forwardsTheUsersCookie, problems);
    if (!problems.isEmpty()) {
      return problems;
    }

    builder.requestFactory(requestFactory);
    requestFactories.put(name, requestFactory);
    builder.baseUrl(apiPath == null
        ? keys.getBaseUrl()
        : withoutTrailingSlash(keys.getBaseUrl()) + apiPath);
    if (!keys.getDefaultHeader().isEmpty()) {
      builder.defaultHeaders(headers -> headers.putAll(keys.getDefaultHeader()));
    }
    final var apiVersion = keys.getApiversion();
    if (apiVersion.getDefaultVersion() != null) {
      builder.defaultApiVersion(apiVersion.getDefaultVersion());
    }
    if (hasApiVersionInsert(apiVersion.getInsert())) {
      builder.apiVersionInserter(PropertiesApiVersionInserter.get(apiVersion.getInsert()));
    }

    // The first interceptor is the outermost: a retry runs OAuth and logging again.
    final var retry = keys.getRetry();
    if (retry.isEnabled()) {
      builder.requestInterceptor(
          new RetryInterceptor(retry.getMaxAttempts(), retry.getPeriod(), retry.getMaxPeriod(), useOAuth));
    }
    final var proxyLogin = proxyLoginOf(keys.getProxy());
    if (proxyLogin != null) {
      builder.requestInterceptor(proxyLogin);
    }
    if (useOAuth) {
      builder.requestInterceptor(
          ClientCredentials.interceptor(name, prefix, keys.getOauth(), requestFactory, proxyLogin));
    }
    if (keys.isLog()) {
      logger.warn("""
          The HTTP service group '{}' writes each request and each answer to the log with its whole \
          body, because '{}.log' is true. A body may hold personal data. Use this to look for a \
          mistake, and remove the key afterwards.""",
          name, prefix);
      builder.bufferContent((
          uri,
          method) -> true);
      builder.requestInterceptor(new LoggingInterceptor(name));
    }
    return problems;

  }

  /** Says what is wrong with each key of the group which holds a time and is set. */
  private List<String> timesWhichAreNoIsoDuration(
      final String prefix) {

    final var binder = Binder.get(environment);
    return TIME_KEYS
        .entrySet()
        .stream()
        .sorted(Map.Entry.comparingByKey())
        .flatMap(timeKey -> {
          final var key = prefix
              + "."
              + timeKey.getKey();
          return binder
              .bind(key, Bindable.of(String.class))
              .map(text -> IsoDuration.whatIsWrongWith(key, text, timeKey.getValue(), defaultOf(timeKey.getKey())))
              .orElse(Optional.empty())
              .stream();
        })
        .toList();

  }

  /**
   * The value a key of {@link #TIME_KEYS} has when a group does not write it. The timeouts come
   * from {@code spring.http.clients.*} if the application sets them there, the rest from the
   * defaults of the keys.
   */
  private Duration defaultOf(
      final String timeKey) {

    final var defaults = new HttpServiceGroupProperties();
    return switch (timeKey) {
      case "connect-timeout" -> forAllClients.connectTimeout();
      case "read-timeout" -> forAllClients.readTimeout();
      case "retry.period" -> defaults.getRetry().getPeriod();
      case "retry.max-period" -> defaults.getRetry().getMaxPeriod();
      case "oauth.renew-before" -> defaults.getOauth().getRenewBefore();
      case "oauth.lifetime-without-expires-in" -> defaults.getOauth().getLifetimeWithoutExpiresIn();
      default -> throw new IllegalArgumentException("'%s' is no key of TIME_KEYS".formatted(timeKey));
    };

  }

  /** Answers whether the address is a complete http or https address. */
  private static boolean checkBaseUrl(
      final String name,
      final String prefix,
      final HttpServiceGroupProperties keys,
      final List<String> problems) {

    final var baseUrl = keys.getBaseUrl();
    if ((baseUrl == null) || baseUrl.isBlank()) {
      problems.add("""
          The HTTP service group '%s' has no address. Set '%s.base-url' to where the service \
          answers, for example 'https://inventory.example.com/api'."""
          .formatted(name, prefix));
      return false;
    }
    final var placeholder = baseUrl.indexOf("${");
    if (placeholder >= 0) {
      final var end = baseUrl.indexOf('}', placeholder);
      final var unresolved = end < 0 ? baseUrl.substring(placeholder + 2) : baseUrl.substring(placeholder + 2, end);
      problems.add("""
          The address '%s' of the HTTP service group '%s' holds a placeholder nothing resolves. Set \
          the key or environment variable '%s', or write the address into '%s.base-url'."""
          .formatted(baseUrl, name, unresolved.split(":", 2)[0], prefix));
      return false;
    }
    try {
      final var uri = URI.create(baseUrl);
      if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()) || (uri
          .getHost() == null)) {
        throw new IllegalArgumentException("no http or https address");
      }
    } catch (IllegalArgumentException e) {
      problems.add("""
          The address '%s' in '%s.base-url' is no complete http or https address. Write it with \
          scheme and host, for example 'https://inventory.example.com/api'."""
          .formatted(baseUrl, prefix));
      return false;
    }
    return true;

  }

  /**
   * The path of the API the interfaces of the group belong to, or {@code null} if none of them
   * belongs to an API with an {@link HttpServiceApiPath}. Interfaces of two APIs with different
   * paths cannot share one address, so they are a problem.
   */
  private @Nullable String apiPathOf(
      final HttpServiceGroup group,
      final List<String> problems) {

    final var paths = new TreeSet<String>();
    group.httpServiceTypes().forEach(type -> apiPaths
        .stream()
        .filter(apiPath -> apiPath.covers(type))
        .forEach(apiPath -> paths.add(apiPath.path())));
    if (paths.size() > 1) {
      problems.add("""
          The HTTP service group '%s' holds interfaces of APIs with the paths %s, but a group has one \
          address. Import the interfaces of each API into a group of its own."""
          .formatted(group.name(), paths));
      return null;
    }
    return paths.isEmpty() ? null : paths.first();

  }

  /**
   * The group adds the path of its API to the address itself. A {@code base-url} which ends with it
   * as well sends every call to {@code /gui/api/v1/gui/api/v1/...}, and the mistake shows only as a
   * 404 at the first call.
   */
  private static void checkBaseUrlLeavesOutTheApiPath(
      final String name,
      final String prefix,
      final HttpServiceGroupProperties keys,
      final String apiPath,
      final List<String> problems) {

    final var baseUrl = withoutTrailingSlash(keys.getBaseUrl());
    if (!withoutTrailingSlash(URI.create(baseUrl).getPath()).endsWith(apiPath)) {
      return;
    }
    problems.add("""
        The address '%s' in '%s.base-url' ends with '%s', the path of the API which the HTTP service \
        group '%s' adds to the address itself. Set '%s.base-url' to the address without it: '%s'."""
        .formatted(keys.getBaseUrl(), prefix, apiPath, name, prefix, baseUrl.substring(0, baseUrl.length() - apiPath
            .length())));

  }

  private static String withoutTrailingSlash(
      final @Nullable String text) {

    if (text == null) {
      return "";
    }
    var result = text;
    while (result.endsWith("/")) {
      result = result.substring(0, result.length() - 1);
    }
    return result;

  }

  private boolean forwardsTheUsersCookie(
      final HttpServiceGroup group) {

    return group
        .httpServiceTypes()
        .stream()
        .anyMatch(type -> cookieForwarders
            .stream()
            .anyMatch(forwarder -> forwarder.forwardsTheUsersCookieOf(type)));

  }

  /**
   * A group which forwards the user's cookie must keep no cookies of its own. Its one HTTP client
   * serves every user, so a stored cookie of one user would go out with the calls of the others.
   */
  private static void checkNoCookieHandling(
      final String name,
      final String prefix,
      final HttpServiceGroupProperties keys,
      final List<String> problems) {

    final var cookieHandling = keys.getCookieHandling();
    if ((cookieHandling == null) || (cookieHandling == HttpCookieHandling.DISABLE)) {
      return;
    }
    problems.add("""
        The HTTP service group '%s' sends the cookie of the user's request along, so it keeps no \
        cookies of its own. With '%s.cookie-handling: %s' its one HTTP client would keep one store \
        of cookies for all users, and a cookie the server sets in its answer to one user would go \
        out with the calls of other users. Remove the key, or set it to 'disable'."""
        .formatted(name, prefix, cookieHandling.name().toLowerCase(Locale.ROOT).replace('_', '-')));

  }

  private static void checkProxy(
      final String name,
      final String prefix,
      final HttpServiceGroupProperties keys,
      final List<String> problems) {

    final var proxy = keys.getProxy();
    if (proxy.getHost() == null) {
      if ((proxy.getPort() != null) || (proxy.getUsername() != null)) {
        problems.add("""
            The HTTP service group '%s' has proxy keys, but no '%s.proxy.host'. Set it, or remove \
            the other keys below '%s.proxy'."""
            .formatted(name, prefix, prefix));
      }
      return;
    }
    if (proxy.getPort() == null) {
      problems.add("""
          The proxy '%s' of the HTTP service group '%s' has no port. Set '%s.proxy.port'."""
          .formatted(proxy.getHost(), name, prefix));
    }

  }

  private static void checkRetry(
      final String name,
      final String prefix,
      final HttpServiceGroupProperties keys,
      final List<String> problems) {

    final var retry = keys.getRetry();
    if (retry.isEnabled() && (retry.getMaxAttempts() < 1)) {
      problems.add("""
          The HTTP service group '%s' has '%s.retry.max-attempts: %d'. Set at least 1, which \
          sends each request once."""
          .formatted(name, prefix, retry.getMaxAttempts()));
    }

  }

  private static void checkOAuth(
      final String name,
      final String prefix,
      final HttpServiceGroupProperties keys,
      final List<String> problems) {

    if (!ClassUtils.isPresent(OAUTH_CLASS, HttpServiceClientConventions.class.getClassLoader())) {
      problems.add("""
          The HTTP service group '%s' has '%s.oauth.token-uri', but Spring Security's OAuth client \
          is missing. Add the dependency 'org.springframework.security:spring-security-oauth2-client'."""
          .formatted(name, prefix));
      return;
    }
    final var oauth = keys.getOauth();
    if ((oauth.getClientId() == null) || oauth.getClientId().isBlank()) {
      problems.add("""
          The HTTP service group '%s' has an OAuth token endpoint, but no client id. Set \
          '%s.oauth.client-id'."""
          .formatted(name, prefix));
    }
    if ((oauth.getClientSecret() == null) || oauth.getClientSecret().isBlank()) {
      problems.add("""
          The HTTP service group '%s' has an OAuth token endpoint, but no client secret. Set \
          '%s.oauth.client-secret'."""
          .formatted(name, prefix));
    }
    final var method = oauth.getClientAuthenticationMethod();
    if (!HttpServiceGroupProperties.OAuth.CLIENT_SECRET_POST
        .equals(method) && !HttpServiceGroupProperties.OAuth.CLIENT_SECRET_BASIC.equals(method)) {
      problems.add("""
          The HTTP service group '%s' has '%s.oauth.client-authentication-method: %s'. Set '%s' \
          to send client id and secret in the form, or '%s' to send them in an HTTP basic \
          authentication header."""
          .formatted(name, prefix, method, HttpServiceGroupProperties.OAuth.CLIENT_SECRET_POST,
              HttpServiceGroupProperties.OAuth.CLIENT_SECRET_BASIC));
    }

  }

  /**
   * Spring Boot builds one request factory per group from its keys, but it reads them only below
   * {@code spring.http.serviceclient}, and it has no proxy, no {@code verify-ssl} and no size of the
   * connection pool. So the factory is built again here: from the group's keys, with the proxy and
   * the pool. The login for the proxy is added by {@link ProxyLogin}. A group which forwards the
   * user's cookie gets no cookie handling, whatever the keys for all clients say.
   */
  private @Nullable ClientHttpRequestFactory requestFactory(
      final String name,
      final String prefix,
      final HttpServiceGroupProperties keys,
      final boolean forwardsTheUsersCookie,
      final List<String> problems) {

    final var ownBundle = keys.getSsl().getBundle();
    HttpClientSettings settings;
    try {
      settings = keys.isVerifySsl()
          ? settingsMapper.map(keys)
          : settingsMapper.map(keys).withSslBundle(TrustEveryServer.bundle(bundleOrNull(ownBundle)));
      if (forwardsTheUsersCookie) {
        settings = settings.withCookieHandling(HttpCookieHandling.DISABLE);
      }
    } catch (NoSuchSslBundleException | IllegalStateException e) {
      problems.add("""
          The HTTP service group '%s' names the SSL bundle '%s' in '%s.ssl.bundle', but there is no \
          such bundle. Add it below 'spring.ssl.bundle.jks.%s' or 'spring.ssl.bundle.pem.%s'."""
          .formatted(name, ownBundle, prefix, ownBundle, ownBundle));
      return null;
    }
    if (!keys.isVerifySsl()) {
      logger.warn("""
          The HTTP service group '{}' trusts every server, because '{}.verify-ssl' is false. Use \
          this for test systems only.""",
          name, prefix);
    }

    final var builder = withConnectionPool(name, prefix, keys, problems);
    if (builder == null) {
      return null;
    }
    final var proxy = keys.getProxy();
    if (proxy.getHost() == null) {
      return builder.build(settings);
    }
    if (!(builder instanceof JdkClientHttpRequestFactoryBuilder jdkBuilder)) {
      problems.add("""
          The HTTP service group '%s' has a proxy, which works with the JDK's HttpClient only, but \
          the application sends with %s. Set 'spring.http.clients.imperative.factory: jdk'."""
          .formatted(name, builder.getClass().getSimpleName()));
      return null;
    }
    if (proxy.getPort() == null) {
      return null;
    }
    return jdkBuilder
        .withProxySelector(ProxySelector.of(new InetSocketAddress(proxy.getHost(), proxy.getPort())))
        .build(settings);

  }

  /**
   * The builder of the request factory, with the size of the connection pool if the group sets one.
   * The JDK's HttpClient opens as many connections as there are requests, so it needs no size.
   * Apache HttpClient 5 gets the size for each server and in total. The other HTTP libraries are
   * refused, so a key never seems to work while it does nothing.
   */
  private @Nullable ClientHttpRequestFactoryBuilder<?> withConnectionPool(
      final String name,
      final String prefix,
      final HttpServiceGroupProperties keys,
      final List<String> problems) {

    final var poolSize = keys.getConnectionPoolSize();
    if (poolSize == null) {
      return requestFactoryBuilder;
    }
    if (poolSize < 1) {
      problems.add("""
          The HTTP service group '%s' has '%s.connection-pool-size: %d'. Set at least 1, or remove the \
          key to keep the default of the HTTP library."""
          .formatted(name, prefix, poolSize));
      return null;
    }
    if (requestFactoryBuilder instanceof JdkClientHttpRequestFactoryBuilder) {
      return requestFactoryBuilder;
    }
    if (requestFactoryBuilder instanceof HttpComponentsClientHttpRequestFactoryBuilder httpComponents) {
      return HttpComponentsConnectionPool.ofSize(httpComponents, poolSize);
    }
    problems.add("""
        The HTTP service group '%s' has '%s.connection-pool-size', which works with the JDK's \
        HttpClient and Apache HttpClient 5 only, but the application sends with %s. Set \
        'spring.http.clients.imperative.factory' to 'jdk' or 'http-components', or remove the key."""
        .formatted(name, prefix, requestFactoryBuilder.getClass().getSimpleName()));
    return null;

  }

  private static @Nullable ProxyLogin proxyLoginOf(
      final HttpServiceGroupProperties.Proxy proxy) {

    if ((proxy.getHost() == null) || (proxy.getUsername() == null)) {
      return null;
    }
    return new ProxyLogin(proxy.getUsername(), proxy.getPassword() == null ? "" : proxy.getPassword());

  }

  private @Nullable SslBundle bundleOrNull(
      final @Nullable String bundleName) {

    if (bundleName == null) {
      return null;
    }
    if (sslBundles == null) {
      throw new IllegalStateException("no SSL bundles");
    }
    return sslBundles.getBundle(bundleName);

  }

  private static boolean hasApiVersionInsert(
      final ApiversionProperties.Insert insert) {

    return (insert.getHeader() != null) || (insert.getQueryParameter() != null) || (insert
        .getPathSegment() != null) || (insert.getMediaTypeParameter() != null);

  }

  private static String messagesOf(
      final Throwable e) {

    final var messages = new ArrayList<String>();
    final Set<Throwable> seen = new HashSet<>();
    for (Throwable cause = e; (cause != null) && seen.add(cause); cause = cause.getCause()) {
      if (cause.getMessage() != null) {
        messages.add(cause.getMessage());
      }
    }
    return String.join(": ", messages);

  }

}
