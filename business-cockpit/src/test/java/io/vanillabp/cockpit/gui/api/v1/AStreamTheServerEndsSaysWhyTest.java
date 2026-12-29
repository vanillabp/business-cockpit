package io.vanillabp.cockpit.gui.api.v1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.web.DelegatingServletOutputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.jwt.BadJwtException;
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
import io.vanillabp.cockpit.support.security.jwt.JwtSecurityContextRepository;
import io.vanillabp.cockpit.support.security.jwt.JwtUserDetailsProvider;
import io.vanillabp.cockpit.support.security.usercontext.UserContext;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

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

  private static final Person PETRA = Person.of("petra", "sales");

  @RestController
  static class ControllerLikeTheGuiApi {

    private final UpdateStreams streams;

    private Person user = MARTIN;

    private Optional<Instant> signInExpiresAt = Optional.empty();

    ControllerLikeTheGuiApi(
        final UpdateStreams streams) {

      this.streams = streams;

    }

    @GetMapping("/gui/api/v1/updates")
    public SseEmitter updates() {

      return streams.subscribe(user, signInExpiresAt);

    }

  }

  private TaskScheduler taskScheduler;

  private UpdateStreams streams;

  private ControllerLikeTheGuiApi controller;

  private MockMvc cockpit;

  private final Map<ServletResponse, Semaphore> stalledBrowsers = new ConcurrentHashMap<>();

  @BeforeEach
  void noStreamOpenYet() {

    openACockpitWith(new ApplicationProperties());

  }

  private void openACockpitWith(
      final ApplicationProperties properties) {

    taskScheduler = mock(TaskScheduler.class);
    streams = new UpdateStreams(properties, taskScheduler, List.of());
    controller = new ControllerLikeTheGuiApi(streams);
    cockpit = MockMvcBuilders
        .standaloneSetup(controller)
        .setMessageConverters(new JacksonJsonHttpMessageConverter())
        .addFilters(connectionWhichCanStall())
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

  @Test
  void theOldestStreamsOfAUserEndAboveTheLimit() throws Exception {

    limitTheStreamsPerUserTo("2");
    controller.user = PETRA;
    final var petra = openStream();
    controller.user = MARTIN;
    final var oldest = openStream();
    final var second = openStream();
    assertThat(oldest.getContentAsString()).as("two streams are allowed").doesNotContain("CLOSING");

    final var third = openStream();

    assertThatItWasClosedBecauseOf("TOO_MANY_STREAMS", oldest);
    assertThat(oldest.getContentAsString())
        .as("an EventSource connects again by itself, so it is asked to wait")
        .contains("retry:60000\n");
    for (final var stillOpen : List.of(petra, second, third)) {
      assertThat(stillOpen.getContentAsString()).doesNotContain("CLOSING");
    }
    assertThat(streams.openStreams()).hasSize(3);

  }

  @Test
  void aUserHasTwentyStreamsUnlessConfiguredOtherwise() throws Exception {

    for (var opened = 0; opened < 21; ++opened) {
      openStream();
    }

    assertThat(streams.openStreams()).hasSize(20);

  }

  @Test
  void aLimitBelowOneIsReplacedByTheDefaultAndTheLogNamesTheKey(
      final CapturedOutput output) throws Exception {

    limitTheStreamsPerUserTo("0");
    openStream();
    openStream();

    assertThat(streams.openStreams()).hasSize(2);
    assertThat(output.getAllOfThisTest())
        .contains("'business-cockpit.gui-sse.max-streams-per-user' is 0")
        .contains("default of 20");

  }

  @Test
  void aLogoutEndsTheStreamsOfItsUserOnly() throws Exception {

    final var first = openStream();
    final var second = openStream();
    controller.user = PETRA;
    final var petra = openStream();

    logout(token("martin"));

    assertThatItWasClosedBecauseOf("LOGOUT", first);
    assertThatItWasClosedBecauseOf("LOGOUT", second);
    assertThat(first.getContentAsString()).doesNotContain("retry:");
    assertThat(petra.getContentAsString()).doesNotContain("CLOSING");
    assertThat(streams.openStreams()).hasSize(1);

  }

  @Test
  void aLogoutWithoutALoginEndsNoStream() throws Exception {

    openStream();

    logout(null);

    assertThat(streams.openStreams()).hasSize(1);

  }

  /** Neither an expired token nor a user directory which fails may keep somebody logged in. */
  @Test
  void aLogoutGoesOnIfTheLoginCannotBeRead(
      final CapturedOutput output) throws Exception {

    openStream();

    logoutWhichReadsTheCookieBy(new BadJwtException("expired"));
    assertThat(output.getAllOfThisTest()).doesNotContain(" WARN ");

    logoutWhichReadsTheCookieBy(new IllegalStateException("the directory is down"));
    assertThat(output.getAllOfThisTest()).contains("Could not close the update streams at a logout");
    assertThat(streams.openStreams()).hasSize(1);

  }

  private void logoutWhichReadsTheCookieBy(
      final RuntimeException failure) {

    final var cookie = mock(JwtSecurityContextRepository.class);
    when(cookie.loadDeferredContext(any())).thenThrow(failure);
    new CloseUpdateStreamsAtLogout(streams, cookie, new JwtUserDetailsProvider())
        .logout(new MockHttpServletRequest(), new MockHttpServletResponse(), null);

  }

  private void logout(
      final Authentication login) {

    final var cookie = mock(JwtSecurityContextRepository.class);
    final var context = mock(DeferredSecurityContext.class);
    when(context.get()).thenReturn(new SecurityContextImpl());
    when(cookie.loadDeferredContext(any())).thenReturn(context);
    new CloseUpdateStreamsAtLogout(streams, cookie, new JwtUserDetailsProvider())
        .logout(new MockHttpServletRequest(), new MockHttpServletResponse(), login);

  }

  private static JwtAuthenticationToken token(
      final String userId) {

    return new JwtAuthenticationToken(
        Jwt.withTokenValue("token").header("alg", "HS256").subject(userId).build(), List.of());

  }

  private void limitTheStreamsPerUserTo(
      final String limit) {

    openACockpitWith(new Binder(new MapConfigurationPropertySource(Map.of(
        "business-cockpit.gui-sse.max-streams-per-user", limit)))
        .bind("business-cockpit", ApplicationProperties.class)
        .get());

  }

  /**
   * The ping is on its way to a browser which reads nothing any more, so the write does not come
   * back. Whoever ends that stream must not wait for it.
   */
  @Test
  @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void aStalledBrowserHoldsUpNeitherTheLogoutNorANewStreamNorTheShutdown() throws Exception {

    limitTheStreamsPerUserTo("1");
    for (final var end : Map.<String, Runnable>of(
        "LOGOUT", () -> logout(token("martin")),
        "TOO_MANY_STREAMS", this::openStreamUnchecked,
        "SHUTDOWN", streams::closeUpdateStreams).entrySet()) {
      controller.user = PETRA;
      final var petra = openStream();
      controller.user = MARTIN;
      final var stalled = openStream();
      final var readsAgain = stall(stalled);
      final var ping = Thread.ofPlatform().daemon().start(streams::cleanupUpdateEmitters);
      await().until(readsAgain::hasQueuedThreads);

      final var before = System.nanoTime();
      end.getValue().run();

      assertThat(Duration.ofNanos(System.nanoTime() - before)).as(end.getKey()).isLessThan(Duration.ofSeconds(4));
      assertThat(stalled.getContentAsString()).as(end.getKey()).doesNotContain("CLOSING");
      if (end.getKey().equals("SHUTDOWN")) {
        // told although the stalled browser was not, before the web server goes on
        assertThat(petra.getContentAsString()).contains("SHUTDOWN");
      }

      readsAgain.release(Integer.MAX_VALUE / 2);
      ping.join();
      assertThatItWasClosedBecauseOf(end.getKey(), stalled);
      streams.closeUpdateStreams();
    }

  }

  private void openStreamUnchecked() {

    try {
      openStream();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }

  }

  /** From now on every write to this browser waits until the permits are there. */
  private Semaphore stall(
      final MockHttpServletResponse browser) {

    final var permits = new Semaphore(0);
    stalledBrowsers.put(browser, permits);
    return permits;

  }

  /** Writes like a connection whose other end stopped reading. */
  private Filter connectionWhichCanStall() {

    return (
        request,
        response,
        chain) -> chain.doFilter(request, new HttpServletResponseWrapper((HttpServletResponse) response) {

          @Override
          public ServletOutputStream getOutputStream() throws IOException {

            final var connection = super.getOutputStream();
            return new DelegatingServletOutputStream(new FilterOutputStream(connection) {

              @Override
              public void write(
                  final byte[] bytes,
                  final int from,
                  final int length) throws IOException {
                waitWhileStalled();
                out.write(bytes, from, length);
              }

              @Override
              public void write(
                  final int oneByte) throws IOException {
                waitWhileStalled();
                out.write(oneByte);
              }

              private void waitWhileStalled() {
                final var permits = stalledBrowsers.get(getResponse());
                if (permits != null) {
                  permits.acquireUninterruptibly();
                }
              }

            });

          }

        });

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

    // the browser is told on a thread of its own
    await().untilAsserted(() -> assertThat(browser.getContentAsString()).contains("CLOSING").endsWith("\n\n"));
    final var events = browser.getContentAsString().strip().split("\n\n");
    assertThat(events[events.length - 1])
        .as("the last event of the stream")
        .contains("event:CLOSING\n")
        .containsPattern("\"reason\"\\s*:\\s*\""
            + reason
            + "\"");

  }

}
