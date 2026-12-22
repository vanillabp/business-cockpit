package io.vanillabp.cockpit.support.security.jwt;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpRequestResponseHolder;
import org.springframework.security.web.context.SecurityContextRepository;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Turns a successful authentication into the JWT cookie the single-page application sends on
 * every later request. It is wired into the HTTP basic configurer, so logging in once by basic
 * authentication is enough. The response to that first request carries the cookie.
 * <p>
 * In the cockpit's own filter chain the cookie is not read back here.
 * {@link PassiveJwtSecurityFilter} reads it, and that filter runs for every request, including
 * the ones no security filter chain protects. The basic authentication filter this repository is
 * handed to only writes. It never asks for a context.
 * <p>
 * Reading is still part of the contract, for an application which makes this repository the
 * context repository of its own chain. That happens in
 * {@link #loadDeferredContext(HttpServletRequest)}, which hands out a
 * {@link DeferredSecurityContext} and not a context. Spring Security resolves it only where
 * something asks who is logged in, so a request which never asks decodes no token. This is the
 * model {@code SecurityContextHolderFilter} works with. It replaced an older one, where a filter
 * wrapped request and response to notice a context being written.
 */
public class JwtSecurityContextRepository implements SecurityContextRepository {

  private final JwtProperties properties;

  private final JwtMapper<? extends AbstractAuthenticationToken> jwtMapper;

  /**
   * Creates the repository.
   *
   * @param properties The token settings, the cookie settings among them
   * @param jwtMapper  Turns the token into an authentication and back
   */
  public JwtSecurityContextRepository(
      final JwtProperties properties,
      final JwtMapper<? extends AbstractAuthenticationToken> jwtMapper) {

    this.properties = properties;
    this.jwtMapper = jwtMapper;

  }

  @Override
  public DeferredSecurityContext loadDeferredContext(
      final HttpServletRequest request) {

    return new DeferredCookieContext(request);

  }

  /**
   * The interface still declares this method, so a caller written against the old model keeps
   * working. It delegates the way Spring Security's own repositories delegate, and it is marked
   * deprecated so that nobody takes it for the place to change.
   *
   * @deprecated use {@link #loadDeferredContext(HttpServletRequest)}
   */
  @Deprecated
  @Override
  public SecurityContext loadContext(
      final HttpRequestResponseHolder requestResponseHolder) {

    return loadDeferredContext(requestResponseHolder.getRequest()).get();

  }

  @Override
  public void saveContext(
      final SecurityContext context,
      final HttpServletRequest request,
      final HttpServletResponse response) {

    jwtMapper
        .toToken(context)
        .ifPresent(
            token -> addCookie(properties, request, response, token.getKey(), token.getValue()));

  }

  @Override
  public boolean containsContext(
      final HttpServletRequest request) {

    return readToken(request).isPresent();

  }

  /**
   * Overwrites the JWT cookie with an already expired one, which makes the browser drop it. Used
   * on logout and whenever a token turns out to be unusable.
   * <p>
   * This method does not see the request, so the cookie is secure only if the configuration says
   * so. Use {@link #clearCookie(JwtProperties, HttpServletRequest, HttpServletResponse)} where the
   * request is at hand.
   *
   * @param properties The token settings, the cookie settings among them
   * @param response   The response which drops the cookie
   */
  public static void clearCookie(
      final JwtProperties properties,
      final HttpServletResponse response) {

    clearCookie(properties, null, response);

  }

  /**
   * Overwrites the JWT cookie with an already expired one, which makes the browser drop it. Used
   * on logout and whenever a token turns out to be unusable. The cookie is secure on the same
   * terms as the one which logged in, see
   * {@link #addCookie(JwtProperties, HttpServletRequest, HttpServletResponse, String, Instant)}.
   *
   * @param properties The token settings, the cookie settings among them
   * @param request    The request the response answers
   * @param response   The response which drops the cookie
   */
  public static void clearCookie(
      final JwtProperties properties,
      final HttpServletRequest request,
      final HttpServletResponse response) {

    // the same attributes as the cookie it replaces. A browser drops a cookie only for a match of
    // name, path and domain, and a cookie without SameSite next to one with it is what a strict
    // browser may refuse to take
    response.addCookie(buildCookie(properties, request, "", Duration.ZERO));

  }

  /**
   * Writes the JWT cookie, which lives as long as the token in it.
   * <p>
   * This method does not see the request, so the cookie is secure only if the configuration says
   * so. Use
   * {@link #addCookie(JwtProperties, HttpServletRequest, HttpServletResponse, String, Instant)}
   * where the request is at hand.
   *
   * @param properties The token settings, the cookie settings among them
   * @param response   The response which carries the cookie
   * @param token      The token
   * @param expiresAt  When the token expires, and so the cookie
   */
  public static void addCookie(
      final JwtProperties properties,
      final HttpServletResponse response,
      final String token,
      final Instant expiresAt) {

    addCookie(properties, null, response, token, expiresAt);

  }

  /**
   * Writes the JWT cookie, which lives as long as the token in it. Used on login and whenever a
   * token is renewed, see {@link JwtRenewalFilter}.
   * <p>
   * The cookie is secure if the configuration says so, and also if the request came over HTTPS.
   * So a cockpit reached over HTTPS never hands out its login for plain HTTP, even where nobody
   * set {@code secure}. On a developer's machine without HTTPS the cookie still works.
   *
   * @param properties The token settings, the cookie settings among them
   * @param request    The request the response answers
   * @param response   The response which carries the cookie
   * @param token      The token
   * @param expiresAt  When the token expires, and so the cookie
   */
  public static void addCookie(
      final JwtProperties properties,
      final HttpServletRequest request,
      final HttpServletResponse response,
      final String token,
      final Instant expiresAt) {

    response.addCookie(
        buildCookie(properties, request, token, Duration.between(Instant.now(), expiresAt)));

  }

  private static Cookie buildCookie(
      final JwtProperties properties,
      final HttpServletRequest request,
      final String token,
      final Duration maxAge) {

    final var cookie = new Cookie(properties.getCookie().getName(), token);
    cookie.setMaxAge((int) maxAge.toSeconds());
    cookie.setPath(properties.getCookie().getPath());
    if (properties.getCookie().getDomain() != null) {
      cookie.setDomain(properties.getCookie().getDomain());
    }
    if (properties.getCookie().isSecure() || ((request != null) && request.isSecure())) {
      cookie.setSecure(true);
    }
    cookie.setHttpOnly(true);
    final var sameSite = properties.getCookie().getSameSite();
    if (sameSite != null) {
      cookie.setAttribute("SameSite", sameSite.attributeValue());
    }
    return cookie;

  }

  private Optional<String> readToken(
      final HttpServletRequest request) {

    final var cookies = request.getCookies();
    if (cookies == null) {
      return Optional.empty();
    }

    // several cookies are chosen from as PassiveJwtSecurityFilter chooses
    final var tokens = Arrays
        .stream(cookies)
        .filter(cookie -> cookie.getName().equals(properties.getCookie().getName()))
        .map(Cookie::getValue)
        .filter(token -> (token != null) && !token.isBlank())
        .toList();
    return jwtMapper.oneLoginOf(tokens);

  }

  /**
   * Decodes the cookie when the context is first asked for and keeps the answer. A request
   * without the cookie gets an empty context and not null, as the interface requires.
   * {@link #isGenerated()} says which of the two a caller got. If the token is expired, or
   * signed with another key, the mapper's exception is thrown where the context is asked for.
   * The deprecated read path threw it in the same place.
   * {@link PassiveJwtSecurityFilter} is what turns such a token into a request without a user.
   * See {@code JwtSecurityContextRepositoryTest}.
   */
  private final class DeferredCookieContext implements DeferredSecurityContext {

    private final HttpServletRequest request;

    private SecurityContext context;

    private boolean generated;

    private DeferredCookieContext(
        final HttpServletRequest request) {

      this.request = request;

    }

    @Override
    public SecurityContext get() {

      if (context == null) {
        context = readToken(request)
            .map(jwtMapper::toSecurityContext)
            .orElseGet(this::emptyContext);
      }
      return context;

    }

    @Override
    public boolean isGenerated() {

      get();
      return generated;

    }

    private SecurityContext emptyContext() {

      generated = true;
      return SecurityContextHolder.getContextHolderStrategy().createEmptyContext();

    }

  }

}
