package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The cockpit trusts every address with {@code trusted-proxies: .*}. Then a module gets the
 * {@code X-Forwarded-*} headers the gateway adds, and it also gets whatever the client sent. The
 * gateway appends its own value to the value of the client, in one header separated by a comma.
 * So a client which reaches the cockpit directly puts the prefix of another module in front of the
 * real one. That is why the wiki warns against {@code .*}.
 * <p>
 * The test needs a context of its own, because the gateway reads the key at startup. It closes that
 * context afterwards, so it does not keep running next to the shared one.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@TestPropertySource(properties = ForwardedHeadersTestBase.TRUSTED_PROXIES
    + "=.*")
@DirtiesContext
class AModuleGetsTheClientsForwardedHeadersWhenEveryProxyIsTrustedTest extends ForwardedHeadersTestBase {

  @Test
  void theModuleGetsItsPrefixOnce() {

    final var headers = forwardedHeadersTheModuleReceives();

    assertThat(headers.get("x-forwarded-prefix")).isEqualTo(List.of(prefixOfTheModule()));
    assertThat(headers).containsKeys("x-forwarded-for", "x-forwarded-host", "x-forwarded-port",
        "x-forwarded-proto");

  }

  @Test
  void thePrefixOfTheClientComesFirstAndTheRealOneIsAppended() {

    final var headers = forwardedHeadersTheModuleReceives(
        "X-Forwarded-Prefix", PREFIX_OF_ANOTHER_MODULE);

    assertThat(headers.get("x-forwarded-prefix")).isEqualTo(List.of(PREFIX_OF_ANOTHER_MODULE
        + ","
        + prefixOfTheModule()));

  }

  @Test
  void theHostAndTheAddressOfTheClientComeFirstAsWell() {

    final var headers = forwardedHeadersTheModuleReceives(
        "X-Forwarded-Host", "attacker.example.com",
        "X-Forwarded-For", "203.0.113.7");

    assertThat(headers.get("x-forwarded-host")).isEqualTo(List.of("attacker.example.com,localhost:"
        + port));
    assertThat(headers.get("x-forwarded-for")).isEqualTo(List.of("203.0.113.7,127.0.0.1"));

  }

}
