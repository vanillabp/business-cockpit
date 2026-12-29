package io.vanillabp.cockpit.config.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import io.vanillabp.cockpit.config.startup.CockpitConfiguration;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * An unknown path gets the shell of the single-page application if the application has one, and
 * a 404 if it has none. The jar of this module carries no shell since the Maven build stopped
 * building the user interface, see decision 62 in the repository's DECISIONS.md.
 */
@ExtendWith(SuppressOutputExtension.class)
class SpaNoHandlerFoundExceptionHandlerTest {

  private SpaNoHandlerFoundExceptionHandler handlerWithShellAt(
      final String defaultFile) {

    return handlerWith(CockpitConfiguration.SPA_DEFAULT_FILE, defaultFile);

  }

  private SpaNoHandlerFoundExceptionHandler handlerWith(
      final String key,
      final String defaultFile) {

    final var handler = new SpaNoHandlerFoundExceptionHandler();
    final var environment = new MockEnvironment();
    if (defaultFile != null) {
      environment.setProperty(key, defaultFile);
    }
    ReflectionTestUtils.setField(handler, "environment", environment);
    ReflectionTestUtils.setField(handler, "resourceLoader", new DefaultResourceLoader());
    return handler;

  }

  @Test
  void anApplicationWithoutAShellAnswersNotFound() {

    final var response = handlerWithShellAt("classpath:/static/index.html").handleNotFound();

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(response.getBody()).isNull();

  }

  /**
   * The library has no value for {@code business-cockpit.spa-default-file}. Without one, an unknown
   * path gets 404 and not an error.
   */
  @Test
  void anApplicationWhichNamesNoShellAnswersNotFound() {

    assertThat(handlerWithShellAt(null).handleNotFound().getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(handlerWithShellAt("").handleNotFound().getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);

  }

  /**
   * A user interface which another server delivers has no shell here, and the application says so
   * with the value {@code none}.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "none", "None"
  })
  void anApplicationWhichSaysThatItHasNoShellAnswersNotFound(
      final String none) {

    final var response = handlerWithShellAt(none).handleNotFound();

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(response.getBody()).isNull();

  }

  @ParameterizedTest
  @ValueSource(strings = {
      CockpitConfiguration.SPA_DEFAULT_FILE, CockpitConfiguration.SPA_DEFAULT_FILE_OF_1_0
  })
  void anApplicationWithAShellAnswersWithItUnderBothNamesOfTheKey(
      final String key) {

    // any file on the class path stands in for a shell here
    final var response = handlerWith(key, "classpath:/api/gui/v1.yaml").handleNotFound();

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.TEXT_HTML);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().exists()).isTrue();

  }

}
