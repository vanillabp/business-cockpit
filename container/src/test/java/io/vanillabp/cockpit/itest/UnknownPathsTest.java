package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The container carries no user interface, see decision 63 in the repository's DECISIONS.md. So a
 * path which no API knows, a deep link of a user interface included, gets 404 and not the 500 of
 * the catch-all error handler. An application which puts a shell on its class path gets that shell
 * instead, which {@code SpaNoHandlerFoundExceptionHandlerTest} shows.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class UnknownPathsTest extends ItestBase {

  private java.net.http.HttpResponse<String> get(
      final String path,
      final String cookie) {

    final var request = HttpRequest.newBuilder(URI.create(url(path))).GET();
    if (cookie != null) {
      request.header("Cookie", cookie);
    }
    return send(request.header("Accept", "text/html").build());

  }

  @Test
  void anUnknownPathIsNotFound() {

    final var cookie = loginToGui(USER_MARTIN);

    assertThat(get("/tasklist/some-task-id", cookie).statusCode()).isEqualTo(404);
    assertThat(get("/", cookie).statusCode()).isEqualTo(404);

  }

  /**
   * Everything except a handful of endpoints needs a login, unknown paths included. The browser
   * is expected to authenticate and ask again.
   */
  @Test
  void anUnknownPathWithoutAuthenticationIsRejected() {

    assertThat(get("/tasklist/some-task-id", null).statusCode()).isEqualTo(401);

  }

  /**
   * The security chain lets this path through, and the cockpit itself refuses the request. So a user
   * interface can ask who is signed in, and the browser neither follows a redirect nor asks for a
   * password.
   */
  @Test
  void theCurrentUserWithoutALoginIsAnswered401WithoutALoginPage() {

    final var response = send(HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1/app/current-user")))
        .GET()
        .build());

    assertThat(response.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
    assertThat(response.headers().firstValue(HttpHeaders.LOCATION)).isEmpty();
    assertThat(response.headers().firstValue(HttpHeaders.WWW_AUTHENTICATE)).isEmpty();

  }

  /**
   * The sign-in request carries basic auth, and its response carries the JWT cookie which the
   * cockpit derives the user from. So that request cannot report a user yet. It answers with an
   * empty body instead of an error, and the client asks again with the cookie.
   */
  @Test
  void theSignInRequestSetsTheCookieAndAnswersWithoutAUser() {

    final var response = send(HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1/app/current-user")))
        .header("Authorization", basicAuth(USER_MARTIN, GUI_PASSWORD))
        .GET()
        .build());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEmpty();
    assertThat(response.headers().allValues("set-cookie"))
        .anyMatch(cookie -> cookie.startsWith("bc="));

  }

}
