package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The cockpit runs with {@code server.forward-headers-strategy: native}, which Spring Boot picks by
 * itself on Kubernetes, and the gateway trusts the address of the ingress. The test client plays the
 * ingress.
 * <p>
 * With {@code native}, Tomcat reads {@code X-Forwarded-For} first and makes the address in it the
 * address of the client. An ingress puts the address of the browser there. So the gateway no longer
 * sees the address of the ingress, and it treats the request like one of an untrusted client: it
 * drops the {@code X-Forwarded-Prefix} of the ingress, and the module gets only the prefix of the
 * cockpit. The host and the scheme the ingress reports still reach the module, because Tomcat has
 * already put them into the request. Without {@code native}, the module gets the prefix of the
 * ingress in front of its own.
 * <p>
 * The test needs a context of its own, because the gateway and Tomcat read their keys at startup.
 * It closes that context afterwards, so it does not keep running next to the shared one.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@TestPropertySource(properties = {
    "server.forward-headers-strategy=native", ForwardedHeadersTestBase.TRUSTED_PROXIES
        + "=127\\.0\\.0\\.1|0:0:0:0:0:0:0:1"
})
@DirtiesContext
class AnIngressLosesItsPrefixWithNativeForwardedHeadersTest extends ForwardedHeadersTestBase {

  /**
   * An ingress which does not name the browser keeps its address, so the gateway trusts it as
   * without {@code native}.
   */
  @Test
  void anIngressWhichNamesNoBrowserKeepsItsPrefix() {

    final var headers = forwardedHeadersTheModuleReceives(
        "X-Forwarded-Prefix", "/ingress-prefix");

    assertThat(headers.get("x-forwarded-prefix")).isEqualTo(List.of("/ingress-prefix,"
        + prefixOfTheModule()));

  }

  @Test
  void anIngressWhichNamesTheBrowserLosesItsPrefix() {

    final var headers = forwardedHeadersTheModuleReceives(
        "X-Forwarded-Prefix", "/ingress-prefix",
        "X-Forwarded-Host", "cockpit.example.com",
        "X-Forwarded-Proto", "https",
        "X-Forwarded-For", "203.0.113.7");

    assertThat(headers.get("x-forwarded-prefix")).isEqualTo(List.of(prefixOfTheModule()));
    assertThat(headers.get("x-forwarded-host")).isEqualTo(List.of("cockpit.example.com"));
    assertThat(headers.get("x-forwarded-proto")).isEqualTo(List.of("https"));
    assertThat(headers.get("x-forwarded-for")).isEqualTo(List.of("203.0.113.7"));

  }

}
