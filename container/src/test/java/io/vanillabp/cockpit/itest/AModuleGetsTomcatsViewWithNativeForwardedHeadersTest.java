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
 * itself on Kubernetes. Then Tomcat reads {@code X-Forwarded-For}, {@code X-Forwarded-Proto},
 * {@code X-Forwarded-Host} and {@code X-Forwarded-Port} before the gateway sees the request, and
 * changes the address of the client, the scheme, the host and the port of the request to what these
 * headers say. Tomcat does this for every client from an address it trusts. By default that is the
 * loopback address and the private networks, so every pod of a Kubernetes cluster.
 * <p>
 * The gateway trusts only the address of the ingress here, and the test client reaches the cockpit
 * directly from another address. Without {@code native}, the gateway replaces every header of such a
 * client with its own values. With {@code native}, the gateway still drops the headers of the client,
 * but it builds its own values from the request Tomcat has changed. So the host, the scheme and the
 * address a client claims reach the module after all. Only the prefix stays safe, because Tomcat
 * does not read {@code X-Forwarded-Prefix}.
 * <p>
 * The test needs a context of its own, because the gateway and Tomcat read their keys at startup.
 * It closes that context afterwards, so it does not keep running next to the shared one.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@TestPropertySource(properties = {
    "server.forward-headers-strategy=native", ForwardedHeadersTestBase.TRUSTED_PROXIES
        + "=10\\.0\\.0\\.1"
})
@DirtiesContext
class AModuleGetsTomcatsViewWithNativeForwardedHeadersTest extends ForwardedHeadersTestBase {

  @Test
  void thePrefixOfTheClientIsStillReplaced() {

    final var headers = forwardedHeadersTheModuleReceives(
        "X-Forwarded-Prefix", PREFIX_OF_ANOTHER_MODULE);

    assertThat(headers.get("x-forwarded-prefix")).isEqualTo(List.of(prefixOfTheModule()));

  }

  @Test
  void theHostTheSchemeAndTheAddressOfTheClientReachTheModule() {

    final var headers = forwardedHeadersTheModuleReceives(
        "X-Forwarded-Host", "attacker.example.com",
        "X-Forwarded-Proto", "https",
        "X-Forwarded-For", "203.0.113.7");

    assertThat(headers.get("x-forwarded-host")).isEqualTo(List.of("attacker.example.com"));
    assertThat(headers.get("x-forwarded-proto")).isEqualTo(List.of("https"));
    assertThat(headers.get("x-forwarded-port")).isEqualTo(List.of("443"));
    assertThat(headers.get("x-forwarded-for")).isEqualTo(List.of("203.0.113.7"));
    assertThat(headers.get("x-forwarded-prefix")).isEqualTo(List.of(prefixOfTheModule()));

  }

}
