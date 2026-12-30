package io.vanillabp.cockpit.gui.api.v1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Semaphore;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.vanillabp.cockpit.config.properties.ApplicationProperties;
import io.vanillabp.cockpit.gui.api.v1.UpdateStreamFixtures.Person;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A browser which reads nothing any more keeps a write open until the web server gives up. The other
 * browsers still get their updates and pings, and the stalled one collects no events without a limit.
 *
 * <p>The ticks run on a thread of their own, because the scheduler of the cockpit runs each of them
 * on one thread as well. The stalled stream is opened first, so it is the first one written to.
 */
@ExtendWith(SuppressOutputExtension.class)
class AStalledBrowserHoldsUpNobodyElseTest {

  private static final Person MARTIN = Person.of("martin", "accounting");

  @RestController
  static class ControllerLikeTheGuiApi {

    private final UpdateStreams streams;

    ControllerLikeTheGuiApi(
        final UpdateStreams streams) {

      this.streams = streams;

    }

    @GetMapping("/gui/api/v1/updates")
    public SseEmitter updates() {

      return streams.subscribe(MARTIN, Optional.empty());

    }

  }

  private final ConnectionsWhichCanStall connections = new ConnectionsWhichCanStall();

  private UpdateStreams streams;

  private MockMvc cockpit;

  private MockHttpServletResponse stalled;

  private MockHttpServletResponse healthy;

  private Semaphore readsAgain;

  @BeforeEach
  void twoBrowsersOfWhichTheFirstIsStalled() throws Exception {

    final var properties = new ApplicationProperties();
    // every tick delivers, so the test needs no clock
    properties.getGuiSse().setUpdateInterval(Duration.ofMillis(-1));
    properties.getGuiSse().setMaxItemsPerUpdate(100);
    streams = new UpdateStreams(properties, mock(TaskScheduler.class), List.of());
    cockpit = MockMvcBuilders
        .standaloneSetup(new ControllerLikeTheGuiApi(streams))
        .setMessageConverters(new JacksonJsonHttpMessageConverter())
        .addFilters(connections)
        .build();
    stalled = openStream();
    healthy = openStream();
    readsAgain = connections.stall(stalled);

  }

  @AfterEach
  void theStalledBrowserReadsAgain() {

    readsAgain.release(Integer.MAX_VALUE / 2);
    streams.closeUpdateStreams();

  }

  @Test
  void theOthersGetTheirUpdates() {

    change("first");
    tick(streams::deliverMatchedChanges);
    await().until(readsAgain::hasQueuedThreads);

    await().untilAsserted(() -> assertThat(healthy.getContentAsString()).contains("first"));

    change("second");
    tick(streams::deliverMatchedChanges);
    await().untilAsserted(() -> assertThat(healthy.getContentAsString()).contains("second"));

  }

  @Test
  void theOthersGetTheirPings() {

    tick(streams::cleanupUpdateEmitters);
    await().until(readsAgain::hasQueuedThreads);

    await().untilAsserted(() -> assertThat(healthy.getContentAsString()).contains("event:ping"));

  }

  /** One write per stream at most, or each tick would leave one more thread behind. */
  @Test
  void theStalledStreamGetsItsEventsInOrderOnceItsBrowserReadsAgain() throws Exception {

    change("first");
    tick(streams::deliverMatchedChanges);
    await().until(readsAgain::hasQueuedThreads);
    for (final var id : List.of("second", "third")) {
      change(id);
      tick(streams::deliverMatchedChanges);
      tick(streams::cleanupUpdateEmitters);
      await().untilAsserted(() -> assertThat(healthy.getContentAsString()).contains(id));
    }
    assertThat(readsAgain.getQueueLength()).isEqualTo(1);

    readsAgain.release(Integer.MAX_VALUE / 2);

    await().untilAsserted(() -> {
      tick(streams::deliverMatchedChanges);
      assertThat(stalled.getContentAsString()).containsSubsequence("first", "second", "third");
    });
    assertThat(streams.openStreams()).hasSize(2);

  }

  @Test
  void aStreamWhichFallsBehindTooFarEndsAndTheOthersStay(
      final CapturedOutput output) throws Exception {

    change("first");
    tick(streams::deliverMatchedChanges);
    await().until(readsAgain::hasQueuedThreads);

    for (var number = 1; number <= UpdateEmitter.MOST_EVENTS_WAITING_BEHIND_A_WRITE; ++number) {
      change("change-"
          + number
          + ".");
    }
    tick(streams::deliverMatchedChanges);
    assertThat(streams.openStreams()).as("at the limit both are open").hasSize(2);

    change("one-too-many");
    tick(streams::deliverMatchedChanges);

    assertThat(streams.openStreams())
        .as("the healthy stream has many events waiting as well, but its browser takes them")
        .hasSize(1);
    await().untilAsserted(() -> {
      tick(streams::deliverMatchedChanges);
      assertThat(healthy.getContentAsString()).contains("one-too-many");
    });
    assertThat(output.getAllOfThisTest())
        .containsOnlyOnce("events behind, because its browser does not read them");

    readsAgain.release(Integer.MAX_VALUE / 2);

    await().untilAsserted(() -> assertThat(stalled.getContentAsString()).contains("first"));
    assertThat(stalled.getContentAsString()).doesNotContain("change-1.");

  }

  /** What the cockpit does with a change which concerns everybody, up to the delivery. */
  private void change(
      final String id) {

    streams.collectChange(new GuiEvent("UserTask", id, Map.of("id", id)));
    streams.filterCollectedChanges();

  }

  /** One run of a job of the scheduler. It has to end, whatever a browser does. */
  private static void tick(
      final Runnable job) {

    final var thread = Thread.ofPlatform().daemon().start(job);
    await().until(() -> !thread.isAlive());

  }

  private MockHttpServletResponse openStream() throws Exception {

    return cockpit.perform(get("/gui/api/v1/updates")).andReturn().getResponse();

  }

}
