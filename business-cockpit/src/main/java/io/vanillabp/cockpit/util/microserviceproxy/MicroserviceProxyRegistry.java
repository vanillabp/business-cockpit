package io.vanillabp.cockpit.util.microserviceproxy;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions;
import org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions;
import org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Serves every workflow module registered at the cockpit under {@code /wm/<module-id>/**} by
 * proxying the request to the module's own URI. The single-page application therefore loads module
 * assets and calls module APIs through the cockpit's origin.
 * <p>
 * Modules register while the application runs, so the set of routes changes as it runs. The
 * servlet gateway collects its {@code RouterFunction} beans once during startup and never asks the
 * application context again. So this registry is one stable bean, and it delegates to a router
 * function which it swaps out on every registration. {@code RouterFunctionMapping} calls
 * {@link #route(ServerRequest)} for every request and caches no outcome, which is what makes the
 * swap take effect at once.
 * <p>
 * The path reaches the module as the browser sent it, still encoded. A business id with a slash,
 * written as {@code %2F} in one segment of the path, stays one segment. The rewrite of the gateway
 * decodes the path before it replaces the prefix, which turned {@code %2F} into a slash, so the
 * route rewrites the path itself. The server lets an encoded slash in only below the proxy, see
 * {@link EncodedSlashesBelowTheProxyFirewall}.
 */
public class MicroserviceProxyRegistry implements RouterFunction<ServerResponse> {

  private static final Logger logger = LoggerFactory.getLogger(
      MicroserviceProxyRegistry.class);

  /** The path below which the cockpit serves the workflow modules. The module id follows it. */
  public static final String WORKFLOW_MODULES_PATH_PREFIX = "/wm/";

  /** Matches nothing. An empty gateway route builder would throw, so this is the initial state. */
  private static final RouterFunction<ServerResponse> NO_ROUTES = request -> Optional.empty();

  /** The URI of each workflow module which has a route, by the module id. */
  private final Map<String, String> routes = new HashMap<>();

  /** The route of each workflow module, by the module id, so a change builds one route only. */
  private final Map<String, RouterFunction<ServerResponse>> builtRoutes = new HashMap<>();

  private final AtomicReference<RouterFunction<ServerResponse>> currentRoutes = new AtomicReference<>(NO_ROUTES);

  /**
   * Starts with no routes. The workflow modules are added when they register.
   */
  public MicroserviceProxyRegistry() {

  }

  @Override
  public Optional<HandlerFunction<ServerResponse>> route(
      final ServerRequest request) {

    return currentRoutes.get().route(request);

  }

  @Override
  public void accept(
      final RouterFunctions.Visitor visitor) {

    currentRoutes.get().accept(visitor);

  }

  /**
   * Adds a route for a workflow module, or changes the URI of its route. The route of the module
   * is built first, and only a route which could be built replaces the one before. So a URI which
   * cannot become a route leaves every route as it was.
   *
   * @param id The id of the workflow module
   * @param uri The URI the workflow module is reached at
   * @throws IllegalArgumentException if the id or the URI cannot become a route. Nothing is changed
   *         then.
   */
  public synchronized void registerMicroservice(
      final String id,
      final String uri) {

    if (Objects.equals(uri, routes.get(id))) {
      return;
    }

    final var route = buildRoute(id, uri);
    routes.put(id, uri);
    builtRoutes.put(id, route);
    logger.info("Register microservice proxy for workflow module: {}", id);

    currentRoutes.set(builtRoutes
        .values()
        .stream()
        .reduce(RouterFunction::and)
        .orElse(NO_ROUTES));

  }

  /**
   * Removes the route of a workflow module whose registration was deleted. A module without a route
   * is left as it is.
   *
   * @param id The id of the workflow module
   */
  public synchronized void unregisterMicroservice(
      final String id) {

    if (routes.remove(id) == null) {
      return;
    }
    builtRoutes.remove(id);
    logger.info("Unregister microservice proxy for workflow module: {}", id);

    currentRoutes.set(builtRoutes
        .values()
        .stream()
        .reduce(RouterFunction::and)
        .orElse(NO_ROUTES));

  }

  private RouterFunction<ServerResponse> buildRoute(
      final String id,
      final String uriAsString) {

    final var proxyPath = WORKFLOW_MODULES_PATH_PREFIX
        + id
        + "/";
    if (uriAsString == null) {
      throw new IllegalArgumentException("The workflow module '"
          + id
          + "' has no URI.");
    }
    // throws an IllegalArgumentException for a URI which cannot be parsed
    final var uri = URI.create(uriAsString);
    // the target URI contributes scheme, host and port only, so whatever path it carries has to
    // become part of the rewritten path
    final var targetPath = (uri.getRawPath() == null) || uri.getRawPath().isEmpty()
        ? "/"
        : uri.getRawPath().endsWith("/")
            ? uri.getRawPath()
            : uri.getRawPath()
                + "/";

    return GatewayRouterFunctions
        .route(id)
        .route(RequestPredicates.path(proxyPath
            + "**"), HandlerFunctions.http())
        .before(replaceThePrefixOfTheEncodedPath(proxyPath, targetPath))
        .before(BeforeFilterFunctions.uri(uri))
        .build();

  }

  /**
   * Replaces the prefix {@code /wm/<id>/} of the path with the path of the module's URI. Every
   * other part of the path stays as the browser sent it, still encoded.
   *
   * @param proxyPath The prefix of the module below the cockpit, with a slash at the end
   * @param targetPath The encoded path of the module's URI, with a slash at the end
   * @return The filter which rewrites the URI of the request
   */
  static Function<ServerRequest, ServerRequest> replaceThePrefixOfTheEncodedPath(
      final String proxyPath,
      final String targetPath) {

    return request -> {
      final var encodedPath = request.requestPath().pathWithinApplication().value();
      if (!encodedPath.startsWith(proxyPath)) {
        return request;
      }
      // the gateway's forwarded headers read where the request came from
      MvcUtils.addOriginalRequestUrl(request, request.uri());
      final var rewrittenUri = UriComponentsBuilder
          .fromUri(request.uri())
          .replacePath(targetPath + encodedPath.substring(proxyPath.length()))
          // the path is still encoded, so it is taken as it is and not encoded a second time
          .build(true)
          .toUri();
      return ServerRequest.from(request).uri(rewrittenUri).build();
    };

  }

}
