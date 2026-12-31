package io.vanillabp.cockpit.support.rest.httpservice;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import io.vanillabp.cockpit.support.rest.httpservice.inventory.model.Reservation;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import mockwebserver3.MockWebServer;

/**
 * A body may hold personal data. So only the key {@code log} brings bodies into the log, and a
 * warning at the start names the group. DEBUG for everything of VanillaBP does not.
 */
@ExtendWith(SuppressOutputExtension.class)
public class BodiesAreLoggedOnPurposeOnlyTest {

  /** The probe shows that DEBUG was on, so an empty log would not pass for a silent client. */
  private static final String PROBE = "DEBUG is on for VanillaBP";

  private final MockWebServer server = new MockWebServer();

  private final Logger vanillaBp = (Logger) LoggerFactory.getLogger("io.vanillabp");

  @AfterEach
  void stop() {
    vanillaBp.setLevel(null);
    server.close();
  }

  private void reserveAnItem(
      final String... keys) {

    server.enqueue(Stubs.json(201, """
        {"id": "the-body-of-the-answer", "quantity": 3}"""));
    try (var context = new SpringApplicationBuilder(TestApplication.class, LoggingTest.Clients.class)
        .web(WebApplicationType.NONE)
        .run(Starts.asArguments(keys))) {
      // the start sets the levels of its configuration, so DEBUG comes after it
      vanillaBp.setLevel(Level.DEBUG);
      vanillaBp.debug(PROBE);
      context.getBean(LoggingTest.Inventory.class).reserveItem("1", new Reservation().quantity(3));
    }

  }

  @Test
  public void debug_for_everything_of_vanillabp_logs_no_body(
      final CapturedOutput output) {

    reserveAnItem("spring.http.serviceclient.inventory.base-url="
        + Stubs.apiUrl(server));

    assertThat(output.getAllOfThisTest())
        .contains(PROBE)
        .doesNotContain("the-body-of-the-answer")
        .doesNotContain("whole body");

  }

  @Test
  public void the_start_warns_about_a_group_which_logs_bodies(
      final CapturedOutput output) {

    reserveAnItem(
        "spring.http.serviceclient.inventory.base-url="
            + Stubs.apiUrl(server),
        "spring.http.serviceclient.inventory.log=true");

    assertThat(output.getAllOfThisTest()).contains("the-body-of-the-answer");
    assertThat(output.getAllOfThisTest().lines())
        .anySatisfy(line -> assertThat(line)
            .contains("WARN")
            .contains("The HTTP service group 'inventory' writes each request")
            .contains("'spring.http.serviceclient.inventory.log' is true"));

  }

}
