package io.vanillabp.cockpit.security;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.web.util.WebUtils;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.crypto.DirectEncrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;

import io.vanillabp.cockpit.support.security.jwt.JwtProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Keeps a login in progress in the browser, from the redirect to the OpenID Connect provider until
 * the provider sends the browser back. Spring Security keeps it in the HTTP session, and that
 * session lives in the memory of one instance. Behind a load balancer the browser may come back to
 * another instance, and that one would know nothing of the login. With the cookie, any instance
 * with the same signing key can finish it.
 * <p>
 * The cookie is encrypted and not only signed, because it holds the PKCE (proof key for code
 * exchange) verifier. Its key is derived from the signing key of the login token, with a label of
 * its own. So the two never share a key, and nobody has to configure a second one.
 * <p>
 * The cookie is {@code SameSite=Lax}. {@code Strict} would not work, because the browser comes back
 * from the site of the provider. Its path is the path of the callback, so the proxy never hands it
 * to a workflow module.
 * <p>
 * A browser keeps one login in progress, as it did with the HTTP session. If somebody starts a
 * login in two tabs, only the one started last can be finished.
 * <p>
 * If a callback cannot be matched to a login, Spring Security sends the browser to
 * {@code /login?error} and logs nothing. So this class logs why.
 */
class KeepTheLoginInProgressInACookie implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

  /** The name of the cookie. */
  static final String LOGIN_COOKIE = "bc-login";

  /** The path of every callback, and so of the cookie. The id of the registration follows it. */
  static final String CALLBACK_PATH = "/login/oauth2/code";

  /** How long somebody has to log in at the provider, a second factor included. */
  static final Duration TIME_TO_LOG_IN = Duration.ofMinutes(10);

  private static final Logger logger = LoggerFactory.getLogger(KeepTheLoginInProgressInACookie.class);

  /**
   * Another label gives another key. Whoever changes what the cookie holds changes the label as
   * well, so an instance of another version cannot decrypt the cookie and says so.
   */
  private static final String LABEL_OF_THE_KEY = "business-cockpit login in progress";

  private static final String AUTHORIZATION_URI = "authorization_uri";

  private static final String ADDITIONAL_PARAMETERS = "additional_parameters";

  /** Holds the id of the registration, the nonce and the PKCE verifier. */
  private static final String ATTRIBUTES = "attributes";

  private final JwtProperties jwtProperties;

  private final Clock clock;

  /**
   * Creates the repository.
   *
   * @param jwtProperties The settings of the login token: the signing key and the cookie
   */
  KeepTheLoginInProgressInACookie(
      final JwtProperties jwtProperties) {

    this(jwtProperties, Clock.systemUTC());

  }

  /**
   * Creates the repository with a clock of its own.
   *
   * @param jwtProperties The settings of the login token: the signing key and the cookie
   * @param clock The clock which says whether a login took too long
   */
  KeepTheLoginInProgressInACookie(
      final JwtProperties jwtProperties,
      final Clock clock) {

    this.jwtProperties = jwtProperties;
    this.clock = clock;

  }

  @Override
  public void saveAuthorizationRequest(
      final OAuth2AuthorizationRequest login,
      final HttpServletRequest request,
      final HttpServletResponse response) {

    if (login == null) {
      sendTheCookie(request, response, "", Duration.ZERO);
      return;
    }
    sendTheCookie(request, response, encrypted(login), TIME_TO_LOG_IN);

  }

  @Override
  public OAuth2AuthorizationRequest loadAuthorizationRequest(
      final HttpServletRequest request) {

    try {
      return loginOf(request);
    } catch (NoLoginInProgressException e) {
      return null;
    }

  }

  /**
   * Hands out the login the callback belongs to and removes the cookie. A callback of another login
   * leaves the cookie alone, because the login in it can still be finished, in another tab for
   * example.
   */
  @Override
  public OAuth2AuthorizationRequest removeAuthorizationRequest(
      final HttpServletRequest request,
      final HttpServletResponse response) {

    try {
      final var login = loginOf(request);
      sendTheCookie(request, response, "", Duration.ZERO);
      return login;
    } catch (NoLoginInProgressException e) {
      logger.warn("A login at the OpenID Connect provider cannot be finished: {}", e.getMessage());
      if (e.theCookieIsUseless) {
        sendTheCookie(request, response, "", Duration.ZERO);
      }
      return null;
    }

  }

  private OAuth2AuthorizationRequest loginOf(
      final HttpServletRequest request) throws NoLoginInProgressException {

    final var cookie = WebUtils.getCookie(request, LOGIN_COOKIE);
    if (cookie == null) {
      throw new NoLoginInProgressException(
          """
              The callback carries no cookie '%s'. Either the login took longer than %d minutes, or \
              the browser does not keep the cookie, or nobody started a login."""
              .formatted(LOGIN_COOKIE, TIME_TO_LOG_IN.toMinutes()), false);
    }

    final var kept = decrypted(cookie.getValue());
    if (!clock.instant().isBefore(kept.finishBefore())) {
      throw new NoLoginInProgressException(
          "The login took longer than %d minutes.".formatted(TIME_TO_LOG_IN.toMinutes()), true);
    }
    if (!kept.login().getState().equals(request.getParameter(OAuth2ParameterNames.STATE))) {
      throw new NoLoginInProgressException(
          "The 'state' of the callback belongs to another login than the cookie '%s'."
              .formatted(LOGIN_COOKIE), false);
    }
    return kept.login();

  }

  private String encrypted(
      final OAuth2AuthorizationRequest login) {

    // the address of the redirect is left out. The builder puts it together again, and without it
    // the cookie stays far below the 4096 bytes a browser takes
    final var claims = new JWTClaimsSet.Builder()
        .expirationTime(Date.from(clock.instant().plus(TIME_TO_LOG_IN)))
        .claim(AUTHORIZATION_URI, login.getAuthorizationUri())
        .claim(OAuth2ParameterNames.CLIENT_ID, login.getClientId())
        .claim(OAuth2ParameterNames.REDIRECT_URI, login.getRedirectUri())
        .claim(OAuth2ParameterNames.SCOPE, List.copyOf(login.getScopes()))
        .claim(OAuth2ParameterNames.STATE, login.getState())
        .claim(ADDITIONAL_PARAMETERS, new HashMap<>(login.getAdditionalParameters()))
        .claim(ATTRIBUTES, new HashMap<>(login.getAttributes()))
        .build();
    final var token = new EncryptedJWT(new JWEHeader(JWEAlgorithm.DIR, EncryptionMethod.A256GCM), claims);
    try {
      token.encrypt(new DirectEncrypter(keyOfTheCookie()));
    } catch (JOSEException e) {
      throw new IllegalStateException("Could not encrypt the login in progress", e);
    }
    return token.serialize();

  }

  private LoginInProgress decrypted(
      final String value) throws NoLoginInProgressException {

    try {
      final var token = EncryptedJWT.parse(value);
      token.decrypt(new DirectDecrypter(keyOfTheCookie()));
      final var claims = token.getJWTClaimsSet();
      final var login = OAuth2AuthorizationRequest
          .authorizationCode()
          .authorizationUri(claims.getStringClaim(AUTHORIZATION_URI))
          .clientId(claims.getStringClaim(OAuth2ParameterNames.CLIENT_ID))
          .redirectUri(claims.getStringClaim(OAuth2ParameterNames.REDIRECT_URI))
          .scopes(new LinkedHashSet<>(claims.getStringListClaim(OAuth2ParameterNames.SCOPE)))
          .state(claims.getStringClaim(OAuth2ParameterNames.STATE))
          .additionalParameters(claims.getJSONObjectClaim(ADDITIONAL_PARAMETERS))
          .attributes(claims.getJSONObjectClaim(ATTRIBUTES))
          .build();
      return new LoginInProgress(login, claims.getExpirationTime().toInstant());
    } catch (ParseException | JOSEException e) {
      // the cause may repeat what the browser sent, so it stays out of the log
      throw new NoLoginInProgressException(
          """
              The cookie '%s' cannot be decrypted. Either somebody changed it, or the instance which \
              started the login has another 'business-cockpit.jwt.hmacSHA256-base64' than this one."""
              .formatted(LOGIN_COOKIE), true);
    }

  }

  private SecretKey keyOfTheCookie() {

    try {
      final var signingKey = Mac.getInstance("HmacSHA256");
      signingKey.init(new SecretKeySpec(jwtProperties.getHmacSHA256(), "HmacSHA256"));
      return new SecretKeySpec(
          signingKey.doFinal(LABEL_OF_THE_KEY.getBytes(StandardCharsets.UTF_8)), "AES");
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      throw new IllegalStateException("Could not derive the key of the cookie '"
          + LOGIN_COOKIE
          + "'", e);
    }

  }

  /** A lifetime of zero makes the browser drop the cookie. */
  private void sendTheCookie(
      final HttpServletRequest request,
      final HttpServletResponse response,
      final String value,
      final Duration lifetime) {

    response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie
        .from(LOGIN_COOKIE, value)
        .httpOnly(true)
        // on the same terms as the cookie of the login token
        .secure(jwtProperties.getCookie().isSecure() || request.isSecure())
        .sameSite("Lax")
        .path(request.getContextPath() + CALLBACK_PATH)
        .maxAge(lifetime)
        .build()
        .toString());

  }

  /**
   * What the cookie holds.
   *
   * @param login What the cockpit asked the provider for
   * @param finishBefore When the login has taken too long
   */
  private record LoginInProgress(OAuth2AuthorizationRequest login, Instant finishBefore) {
  }

  /** Says why the login of a callback is not known. Its message goes to the log. */
  private static final class NoLoginInProgressException extends Exception {

    private static final long serialVersionUID = 1L;

    /** Whether no later callback can use the cookie either. */
    private final boolean theCookieIsUseless;

    private NoLoginInProgressException(
        final String reason,
        final boolean theCookieIsUseless) {

      super(reason);
      this.theCookieIsUseless = theCookieIsUseless;

    }

  }

}
