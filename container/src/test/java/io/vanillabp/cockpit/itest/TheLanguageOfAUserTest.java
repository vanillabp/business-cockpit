package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.jayway.jsonpath.JsonPath;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The user interface stores the language its user picked at the cockpit, and gets it back at the next
 * login in another browser.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheLanguageOfAUserTest extends ItestBase {

  private static final String CURRENT_USER = "/app/current-user";

  private static final String LANGUAGE = "/app/current-user/language";

  @AfterEach
  void noLanguagePicked() {

    guiPut(loginToGui(USER_MARTIN), LANGUAGE, "{ \"language\": null }");

  }

  @Test
  void theLanguagePickedInOneBrowserIsThereInTheNext() {

    final var martin = loginToGui(USER_MARTIN);
    assertThat(guiGet(martin, CURRENT_USER).body()).doesNotContain("\"language\"");

    assertThat(guiPut(martin, LANGUAGE, "{ \"language\": \"de-AT\" }").statusCode()).isEqualTo(204);

    assertThat((String) JsonPath.read(guiGet(loginToGui(USER_MARTIN), CURRENT_USER).body(), "$.language"))
        .isEqualTo("de-AT");
    assertThat(guiGet(loginToGui(USER_PETRA), CURRENT_USER).body())
        .as("another user")
        .doesNotContain("\"language\"");

    assertThat(guiPut(martin, LANGUAGE, "{ \"language\": null }").statusCode()).isEqualTo(204);
    assertThat(guiGet(martin, CURRENT_USER).body()).doesNotContain("\"language\"");

  }

  @Test
  void aValueWhichIsNoLanguageTagIsRefusedWithAMessage() {

    final var refused = guiPut(loginToGui(USER_MARTIN), LANGUAGE, "{ \"language\": \"german\" }");

    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(refused.body()).contains("'language' has to be a language tag like 'de' or 'de-AT'");

  }

  /** The path of the user signed in is open to everybody, and this one below it is not. */
  @Test
  void nobodySignedInStoresNothing() {

    final var response = send(HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1"
            + LANGUAGE)))
        .header("Content-Type", "application/json")
        .PUT(HttpRequest.BodyPublishers.ofString("{ \"language\": \"de\" }"))
        .build());

    assertThat(response.statusCode()).isEqualTo(401);

  }

}
