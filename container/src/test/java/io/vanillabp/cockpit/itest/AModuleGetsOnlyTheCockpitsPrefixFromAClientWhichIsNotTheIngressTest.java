package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The cockpit trusts only the address of its ingress, and here the test client reaches the cockpit
 * directly, from another address. The gateway removes the {@code X-Forwarded-*} headers of such a
 * client and then adds its own. So the module still gets its prefix exactly once, and whatever the
 * client tried to slip in is gone.
 * <p>
 * The test needs a context of its own, because the gateway reads the key at startup. It closes that
 * context afterwards, so it does not keep running next to the shared one.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@TestPropertySource(properties = ForwardedHeadersTestBase.TRUSTED_PROXIES
    + "=10\\.0\\.0\\.1")
@DirtiesContext
class AModuleGetsOnlyTheCockpitsPrefixFromAClientWhichIsNotTheIngressTest extends ForwardedHeadersTestBase {

  @Test
  void theModuleGetsItsPrefixOnce() {

    assertThat(forwardedHeadersTheModuleReceives().get("x-forwarded-prefix"))
        .isEqualTo(List.of(prefixOfTheModule()));

  }

  @Test
  void theForwardedHeadersOfTheClientAreReplaced() {

    final var headers = forwardedHeadersTheModuleReceives(
        "X-Forwarded-Prefix", PREFIX_OF_ANOTHER_MODULE,
        "X-Forwarded-Host", "attacker.example.com",
        "X-Forwarded-Proto", "https");

    assertThat(headers.get("x-forwarded-prefix")).isEqualTo(List.of(prefixOfTheModule()));
    assertThat(headers.get("x-forwarded-host")).isEqualTo(List.of("localhost:"
        + port));
    assertThat(headers.get("x-forwarded-proto")).isEqualTo(List.of("http"));

  }

}
