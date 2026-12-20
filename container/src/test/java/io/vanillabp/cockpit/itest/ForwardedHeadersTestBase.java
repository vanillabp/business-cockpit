package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

import com.sun.net.httpserver.HttpServer;

/**
 * Sends a request through the proxy under {@code /wm/<id>/} and records the forwarded headers which
 * reach the workflow module. The subclasses differ in the value of
 * {@code spring.cloud.gateway.server.webmvc.trusted-proxies}, which the gateway reads at startup,
 * and in whether {@code server.forward-headers-strategy} is {@code native}, as Spring Boot sets it
 * on Kubernetes. Each of them pins down what a module receives with those values, so that an
 * upgrade of the gateway or of Tomcat cannot change it without a red test.
 * <p>
 * Every test client connects from the loopback address. A subclass which wants the client to be
 * the ingress trusts that address, and a subclass which wants the client to reach the cockpit
 * directly trusts some other address.
 */
abstract class ForwardedHeadersTestBase extends ItestBase {

  /** The key the servlet gateway reads the trusted addresses from. */
  protected static final String TRUSTED_PROXIES = "spring.cloud.gateway.server.webmvc.trusted-proxies";

  /** A prefix of another module which a client sends to look like that module's caller. */
  protected static final String PREFIX_OF_ANOTHER_MODULE = "/wm/another-module";

  private static HttpServer moduleStub;

  /** The headers of the last request which reached the module, by their name in lower case. */
  private static final AtomicReference<Map<String, List<String>>> headersOfLastRequest = new AtomicReference<>();

  @BeforeAll
  static void startModuleStub() throws IOException {

    moduleStub = HttpServer.create(new InetSocketAddress(0), 0);
    moduleStub.createContext("/", exchange -> {
      final var forwarded = new TreeMap<String, List<String>>();
      exchange.getRequestHeaders().forEach((
          name,
          values) -> {
        final var lowerCaseName = name.toLowerCase(Locale.ROOT);
        if (lowerCaseName.startsWith("x-forwarded-") || lowerCaseName.equals("forwarded")) {
          forwarded.put(lowerCaseName, List.copyOf(values));
        }
      });
      headersOfLastRequest.set(forwarded);
      final var body = "{}".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, body.length);
      try (var out = exchange.getResponseBody()) {
        out.write(body);
      }
    });
    moduleStub.start();

  }

  @AfterAll
  static void stopModuleStub() {

    moduleStub.stop(0);

  }

  protected String moduleId;

  private String cookie;

  @BeforeEach
  void registerAModuleAndLogIn() {

    cookie = loginToGui(USER_MARTIN);
    moduleId = unique("forwarded-headers");
    registerWorkflowModule(moduleId, "http://localhost:"
        + moduleStub.getAddress().getPort());

  }

  /**
   * Sends a request through the proxy to the module and returns the forwarded headers the module
   * got.
   *
   * @param headersOfTheClient pairs of header name and value which the client sends itself
   * @return the forwarded headers by their name in lower case
   */
  protected Map<String, List<String>> forwardedHeadersTheModuleReceives(
      final String... headersOfTheClient) {

    final var request = HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + "/some/page")))
        .header("Cookie", cookie)
        .GET();
    for (int i = 0; i < headersOfTheClient.length; i += 2) {
      request.header(headersOfTheClient[i], headersOfTheClient[i + 1]);
    }
    headersOfLastRequest.set(null);
    // the route of a module is in place shortly after the registration call returns
    await().untilAsserted(() -> assertThat(send(request.build()).statusCode()).isEqualTo(200));
    return headersOfLastRequest.get();

  }

  /** The prefix the cockpit itself puts in front of every path of the module. */
  protected String prefixOfTheModule() {

    return "/wm/"
        + moduleId;

  }

}
