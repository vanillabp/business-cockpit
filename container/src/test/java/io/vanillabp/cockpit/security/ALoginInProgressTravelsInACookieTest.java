package io.vanillabp.cockpit.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jwt.EncryptedJWT;

import io.vanillabp.cockpit.support.security.jwt.JwtProperties;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.servlet.http.Cookie;

/**
 * The edges of the cookie which keeps a login in progress: its attributes, its key, its lifetime
 * and what happens to it when a callback cannot use it. That a login works across two instances is
 * shown by {@code ALoginAtAnOpenIdConnectProviderTest} against running applications.
 */
@ExtendWith(SuppressOutputExtension.class)
class ALoginInProgressTravelsInACookieTest {

  private static final Instant NOW = Instant.parse("2026-06-01T10:00:00Z");

  private static final String VERIFIER = "the-verifier-nobody-may-read";

  private static final OAuth2AuthorizationRequest LOGIN = OAuth2AuthorizationRequest
      .authorizationCode()
      .authorizationUri("https://provider.example.com/authorize")
      .clientId("business-cockpit")
      .redirectUri("https://cockpit.example.com/login/oauth2/code/provider")
      .scope("openid", "profile")
      .state("the-state")
      .additionalParameters(Map.of("code_challenge", "the-challenge", "nonce", "the-hash"))
      .attributes(Map.of("registration_id", "provider", "code_verifier", VERIFIER, "nonce", "the-nonce"))
      .build();

  private final JwtProperties properties = propertiesWithTheKey(1);

  @Test
  void anotherInstanceReadsTheWholeLogin() {

    final var cookie = startALogin(new MockHttpServletRequest());

    final var login = instanceAt(NOW.plusSeconds(60)).loadAuthorizationRequest(callback("the-state", cookie));

    assertThat(login)
        .usingRecursiveComparison()
        // the address of the redirect is put together again, maybe with its parameters in another
        // order, and nothing reads it after the redirect
        .ignoringFields("authorizationRequestUri")
        .isEqualTo(LOGIN);

  }

  @Test
  void theBrowserSendsTheCookieWithTheCallbackOnly() {

    final var cookie = startALogin(new MockHttpServletRequest());

    assertThat(cookie.getPath()).isEqualTo("/login/oauth2/code");
    assertThat(cookie.isHttpOnly()).isTrue();
    assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax");
    assertThat(cookie.getMaxAge()).isEqualTo((int) Duration.ofMinutes(10).toSeconds());
    assertThat(cookie.getSecure()).isFalse();
    assertThat(cookie.getValue().length()).as("a browser takes 4096 bytes").isLessThan(2000);

  }

  @Test
  void thePathOfTheCookieStartsWithTheContextPath() {

    final var request = new MockHttpServletRequest();
    request.setContextPath("/cockpit");

    assertThat(startALogin(request).getPath()).isEqualTo("/cockpit/login/oauth2/code");

  }

  @Test
  void theCookieIsSecureIfConfiguredAndForEveryRequestOverHttps() {

    final var overHttps = new MockHttpServletRequest();
    overHttps.setSecure(true);
    assertThat(startALogin(overHttps).getSecure()).isTrue();

    properties.getCookie().setSecure(true);
    assertThat(startALogin(new MockHttpServletRequest()).getSecure()).isTrue();

  }

  @Test
  void theCookieDoesNotShareItsKeyWithTheLoginToken() throws Exception {

    final var value = startALogin(new MockHttpServletRequest()).getValue();

    assertThat(value).doesNotContain(Base64.getUrlEncoder().withoutPadding().encodeToString(VERIFIER.getBytes()));
    final var token = EncryptedJWT.parse(value);
    final var signingKey = new DirectDecrypter(properties.getHmacSHA256());
    assertThat(catchThrowable(() -> token.decrypt(signingKey)))
        .isInstanceOf(JOSEException.class);

  }

  @Test
  void aLoginWhichIsFinishedTakesItsCookieAway() {

    final var response = new MockHttpServletResponse();

    final var login = instanceAt(NOW).removeAuthorizationRequest(
        callback("the-state", startALogin(new MockHttpServletRequest())), response);

    assertThat(login).isNotNull();
    assertThatTheCookieIsRemovedBy(response);

  }

  @Test
  void aLoginWhichTookTooLongIsOver(
      final CapturedOutput output) {

    final var response = new MockHttpServletResponse();
    final var cookie = startALogin(new MockHttpServletRequest());

    final var tooLate = instanceAt(NOW.plus(Duration.ofMinutes(10)));
    assertThat(tooLate.loadAuthorizationRequest(callback("the-state", cookie))).isNull();
    assertThat(tooLate.removeAuthorizationRequest(callback("the-state", cookie), response)).isNull();

    assertThatTheCookieIsRemovedBy(response);
    assertThat(output.getAllOfThisTest()).contains("The login took longer than 10 minutes");

  }

  @Test
  void aCookieOfAnotherSigningKeyIsUselessAndTheLogNamesTheKeyToCheck(
      final CapturedOutput output) {

    final var response = new MockHttpServletResponse();
    final var cookie = startALogin(new MockHttpServletRequest());

    final var withAnotherKey = new KeepTheLoginInProgressInACookie(propertiesWithTheKey(2), clockAt(NOW));
    assertThat(withAnotherKey.removeAuthorizationRequest(callback("the-state", cookie), response)).isNull();

    assertThatTheCookieIsRemovedBy(response);
    assertThat(output.getAllOfThisTest())
        .contains("cannot be decrypted")
        .contains("business-cockpit.jwt.hmacSHA256-base64");

  }

  @Test
  void aCookieWhichIsNoTokenAtAllIsUselessAndItsTextStaysOutOfTheLog(
      final CapturedOutput output) {

    final var response = new MockHttpServletResponse();

    assertThat(instanceAt(NOW).removeAuthorizationRequest(
        callback("the-state", new Cookie("bc-login", "written-by-somebody")), response)).isNull();

    assertThatTheCookieIsRemovedBy(response);
    assertThat(output.getAllOfThisTest())
        .contains("cannot be decrypted")
        .doesNotContain("written-by-somebody");

  }

  /** The login in the cookie may still be finished in another tab. */
  @Test
  void aCallbackOfAnotherLoginLeavesTheCookieAlone(
      final CapturedOutput output) {

    final var response = new MockHttpServletResponse();
    final var cookie = startALogin(new MockHttpServletRequest());

    assertThat(instanceAt(NOW).removeAuthorizationRequest(callback("another", cookie), response)).isNull();
    assertThat(instanceAt(NOW).removeAuthorizationRequest(callback(null, cookie), response)).isNull();

    assertThat(response.getCookies()).isEmpty();
    assertThat(output.getAllOfThisTest())
        .contains("belongs to another login")
        .doesNotContain("the-state");

  }

  @Test
  void noLoginToSaveRemovesTheCookie() {

    final var response = new MockHttpServletResponse();

    instanceAt(NOW).saveAuthorizationRequest(null, new MockHttpServletRequest(), response);

    assertThatTheCookieIsRemovedBy(response);

  }

  private Cookie startALogin(
      final MockHttpServletRequest request) {

    final var response = new MockHttpServletResponse();
    instanceAt(NOW).saveAuthorizationRequest(LOGIN, request, response);
    return response.getCookie("bc-login");

  }

  private KeepTheLoginInProgressInACookie instanceAt(
      final Instant now) {

    return new KeepTheLoginInProgressInACookie(properties, clockAt(now));

  }

  private static Clock clockAt(
      final Instant now) {

    return Clock.fixed(now, ZoneOffset.UTC);

  }

  private static MockHttpServletRequest callback(
      final String state,
      final Cookie cookie) {

    final var request = new MockHttpServletRequest("GET", "/login/oauth2/code/provider");
    request.setCookies(cookie);
    if (state != null) {
      request.setParameter("state", state);
    }
    return request;

  }

  private static void assertThatTheCookieIsRemovedBy(
      final MockHttpServletResponse response) {

    final var cookie = response.getCookie("bc-login");
    assertThat(cookie).isNotNull();
    assertThat(cookie.getMaxAge()).isZero();
    assertThat(cookie.getPath()).isEqualTo("/login/oauth2/code");

  }

  private static JwtProperties propertiesWithTheKey(
      final int firstByte) {

    final var key = new byte[32];
    key[0] = (byte) firstByte;
    final var properties = new JwtProperties();
    properties.setHmacSHA256Base64(Base64.getEncoder().encodeToString(key));
    return properties;

  }

}
