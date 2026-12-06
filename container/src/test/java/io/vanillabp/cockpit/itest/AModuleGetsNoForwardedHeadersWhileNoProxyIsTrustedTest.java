package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The cockpit sets no trusted proxies. Then the gateway removes every {@code X-Forwarded-*} header,
 * the ones a client sent and the ones it would add itself. A module behind {@code /wm/<id>/} gets
 * none, so it cannot learn its prefix from a header. This test runs in the context all other
 * tests share, because that context sets no trusted proxies either.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class AModuleGetsNoForwardedHeadersWhileNoProxyIsTrustedTest extends ForwardedHeadersTestBase {

  @Test
  void aRequestOfTheBrowserReachesTheModuleWithoutForwardedHeaders() {

    assertThat(forwardedHeadersTheModuleReceives()).isEmpty();

  }

  @Test
  void forwardedHeadersOfTheClientAreRemoved() {

    assertThat(forwardedHeadersTheModuleReceives(
        "X-Forwarded-Prefix", PREFIX_OF_ANOTHER_MODULE,
        "X-Forwarded-Host", "attacker.example.com",
        "X-Forwarded-Proto", "https")).isEmpty();

  }

}
