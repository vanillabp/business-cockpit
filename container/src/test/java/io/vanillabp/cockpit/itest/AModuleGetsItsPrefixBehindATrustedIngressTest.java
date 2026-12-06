package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The cockpit trusts only the address of its ingress, and here the test client plays the ingress.
 * A request of the ingress is treated like any request under {@code .*}: its {@code X-Forwarded-*}
 * headers are kept, and the gateway appends its own values. So the ingress has to overwrite these
 * headers with what it saw itself, and must not pass on what a browser sent.
 * <p>
 * The test needs a context of its own, because the gateway reads the key at startup. It closes that
 * context afterwards, so it does not keep running next to the shared one.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@TestPropertySource(properties = ForwardedHeadersTestBase.TRUSTED_PROXIES
    + "=127\\.0\\.0\\.1|0:0:0:0:0:0:0:1")
@DirtiesContext
class AModuleGetsItsPrefixBehindATrustedIngressTest extends ForwardedHeadersTestBase {

  @Test
  void theModuleGetsItsPrefixOnce() {

    assertThat(forwardedHeadersTheModuleReceives().get("x-forwarded-prefix"))
        .isEqualTo(List.of(prefixOfTheModule()));

  }

  @Test
  void theHeadersOfTheIngressComeFirstAndTheValuesOfTheCockpitAreAppended() {

    final var headers = forwardedHeadersTheModuleReceives(
        "X-Forwarded-Prefix", "/ingress-prefix",
        "X-Forwarded-Proto", "https");

    assertThat(headers.get("x-forwarded-prefix")).isEqualTo(List.of("/ingress-prefix,"
        + prefixOfTheModule()));
    assertThat(headers.get("x-forwarded-proto")).isEqualTo(List.of("https,http"));

  }

  /**
   * The gateway keeps only those addresses of {@code X-Forwarded-For} which the pattern trusts. The
   * address of the browser, which the ingress reports, is not one of them, so the module does not
   * learn it from this header.
   */
  @Test
  void anAddressTheIngressReportsIsDroppedUnlessItIsTrusted() {

    final var headers = forwardedHeadersTheModuleReceives(
        "X-Forwarded-For", "203.0.113.7");

    assertThat(headers.get("x-forwarded-for")).isEqualTo(List.of("127.0.0.1"));

  }

}
