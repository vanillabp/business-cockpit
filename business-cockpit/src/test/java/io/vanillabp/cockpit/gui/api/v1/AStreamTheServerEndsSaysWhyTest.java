package io.vanillabp.cockpit.gui.api.v1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.vanillabp.cockpit.config.properties.ApplicationProperties;
import io.vanillabp.cockpit.gui.api.v1.UpdateStreamFixtures.Person;
import io.vanillabp.cockpit.support.security.BcUnauthorizedException;
import io.vanillabp.cockpit.support.security.jwt.JwtAuthenticationToken;
import io.vanillabp.cockpit.support.security.usercontext.UserContext;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A browser cannot tell a stream which the server ended from a connection which broke. So the
 * server sends the event {@code CLOSING} before it ends a stream on purpose, and the event says
 * why.
 *
 * <p>The stream is opened through Spring MVC, and the tests read what the browser gets.
 */
@ExtendWith(SuppressOutputExtension.class)
class AStreamTheServerEndsSaysWhyTest {

  private static final Person MARTIN = Person.of("martin", "accounting");

  @RestController
  static class ControllerLikeTheGuiApi {

    private final UpdateStreams streams;

    private Optional<Instant> signInExpiresAt = Optional.empty();

    ControllerLikeTheGuiApi(
        final UpdateStreams streams) {

      this.streams = streams;

    }

    @GetMapping("/gui/api/v1/updates")
    public SseEmitter updates() {

      return streams.subscribe(MARTIN, signInExpiresAt);

    }

  }

  private TaskScheduler taskScheduler;

  private UpdateStreams streams;

  private ControllerLikeTheGuiApi controller;

  private MockMvc cockpit;

  @BeforeEach
  void noStreamOpenYet() {

    taskScheduler = mock(TaskScheduler.class);
    streams = new UpdateStreams(new ApplicationProperties(), taskScheduler, List.of());
    controller = new ControllerLikeTheGuiApi(streams);
    cockpit = MockMvcBuilders
        .standaloneSetup(controller)
        .setMessageConverters(new JacksonJsonHttpMessageConverter())
        .build();

  }

  @AfterEach
  void nobodyIsSignedIn() {

    SecurityContextHolder.clearContext();

  }

  @Test
  void aStreamWhoseSignInExpiresSaysSoBeforeItEnds() throws Exception {

    final var expiresAt = Instant.now().plusSeconds(3_600);
    controller.signInExpiresAt = Optional.of(expiresAt);
    final var browser = openStream();

    final var endOfTheSignIn = ArgumentCaptor.forClass(Runnable.class);
    verify(taskScheduler).schedule(endOfTheSignIn.capture(), eq(expiresAt));
    endOfTheSignIn.getValue().run();

    assertThatItWasClosedBecauseOf("SIGN_IN_EXPIRED", browser);
    assertThat(streams.openStreams()).isEmpty();

  }

  @Test
  void aStreamOfACockpitWhichShutsDownSaysSoBeforeItEnds() throws Exception {

    final var browser = openStream();
    final var secondBrowser = openStream();

    streams.closeUpdateStreams();

    assertThatItWasClosedBecauseOf("SHUTDOWN", browser);
    assertThatItWasClosedBecauseOf("SHUTDOWN", secondBrowser);
    assertThat(streams.openStreams()).isEmpty();

  }

  /** The browser is gone, so nobody reads the event, and that is no reason for a warning. */
  @Test
  void aBrowserWhichIsGoneAlreadyGetsNoEventAndLeavesNoWarning(
      final CapturedOutput output) throws Exception {

    final var emitter = mock(SseEmitter.class);
    doThrow(new IOException("Broken pipe")).when(emitter).send(any(SseEmitter.SseEventBuilder.class));

    UpdateEmitter.withEmitter(emitter).close(ClosingReason.SHUTDOWN);

    verify(emitter).complete();
    assertThat(output.getAllOfThisTest()).doesNotContain(" WARN ").doesNotContain(" ERROR ");

  }

  /**
   * The cockpit accepts a token for a minute after it expired, because clocks differ. A stream
   * opened in that minute would end at once and tell its browser to connect again, over and over.
   */
  @Test
  void anExpiredSignInOpensNoStream() {

    final var login = new LoginApiController();
    final var userContext = mock(UserContext.class);
    when(userContext.getUserLoggedInDetails()).thenReturn(MARTIN);
    ReflectionTestUtils.setField(login, "userContext", userContext);
    ReflectionTestUtils.setField(login, "updateStreams", streams);
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
        Jwt
            .withTokenValue("token")
            .header("alg", "HS256")
            .subject("martin")
            .expiresAt(Instant.now().minusSeconds(5))
            .build(), List.of()));

    assertThatThrownBy(login::updatesSubscription).isInstanceOf(BcUnauthorizedException.class);
    assertThat(streams.openStreams()).isEmpty();

  }

  private MockHttpServletResponse openStream() throws Exception {

    return cockpit.perform(get("/gui/api/v1/updates")).andReturn().getResponse();

  }

  private static void assertThatItWasClosedBecauseOf(
      final String reason,
      final MockHttpServletResponse browser) throws Exception {

    final var events = browser.getContentAsString().strip().split("\n\n");
    assertThat(events[events.length - 1])
        .as("the last event of the stream")
        .contains("event:CLOSING\n")
        .containsPattern("\"reason\"\\s*:\\s*\""
            + reason
            + "\"");

  }

}
