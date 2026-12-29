package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpStatus;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Registering a workflow module creates a gateway route forwarding {@code /wm/{moduleId}/**} to
 * the module's own HTTP server. The test runs such a server itself and checks both directions of
 * the proxying, the rewritten request which reaches the module and the module's response which
 * reaches the caller. The route needs the login of the cockpit, so every request carries the
 * cookie of a login. A request without it does not reach the module.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class ProxyGatewayTest extends ItestBase {

  private record RecordedRequest(String method, String path, String query, String testHeader, String body,
                                 String upgrade, String encodedPath, String encodedQuery) {
  }

  private static final String MANIFEST = "{ \"name\": \"a manifest worth compressing\" }";

  private static HttpServer moduleStub;
  private static final AtomicReference<RecordedRequest> lastRequest = new AtomicReference<>();

  @BeforeAll
  static void startModuleStub() throws IOException {

    moduleStub = HttpServer.create(new InetSocketAddress(0), 0);
    moduleStub.createContext("/", exchange -> {
      lastRequest.set(new RecordedRequest(
          exchange.getRequestMethod(), exchange.getRequestURI().getPath(), exchange.getRequestURI().getQuery(), exchange
              .getRequestHeaders().getFirst(
                  "X-Test-Header"), new String(exchange.getRequestBody()
                      .readAllBytes(), StandardCharsets.UTF_8), exchange.getRequestHeaders()
                          .getFirst("Upgrade"), exchange
                              .getRequestURI().getRawPath(), exchange.getRequestURI().getRawQuery()));
      if (exchange.getRequestURI().getPath().endsWith("/manifest.json")) {
        answerCompressed(exchange);
        return;
      }
      if (exchange.getRequestURI().getPath().startsWith("/framed")) {
        exchange.getResponseHeaders().add("X-Frame-Options", "SAMEORIGIN");
        exchange.getResponseHeaders().add("Cache-Control", "max-age=60");
        exchange.getResponseHeaders().add("X-XSS-Protection", "1; mode=block");
      }
      final var body = "{ \"answer\": \"from module\" }".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.getResponseHeaders().add("X-Module-Header", "module-value");
      exchange.sendResponseHeaders(200, body.length);
      try (var out = exchange.getResponseBody()) {
        out.write(body);
      }
    });
    moduleStub.start();

  }

  /** Answers like a web server which compresses what it serves, if the client accepts gzip. */
  private static void answerCompressed(
      final HttpExchange exchange) throws IOException {

    final var acceptsGzip = String.valueOf(exchange.getRequestHeaders().getFirst("Accept-Encoding")).contains("gzip");
    final var plain = MANIFEST.getBytes(StandardCharsets.UTF_8);
    final byte[] body;
    if (acceptsGzip) {
      final var compressed = new ByteArrayOutputStream();
      try (var gzip = new GZIPOutputStream(compressed)) {
        gzip.write(plain);
      }
      body = compressed.toByteArray();
      exchange.getResponseHeaders().add("Content-Encoding", "gzip");
    } else {
      body = plain;
    }
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, body.length);
    try (var out = exchange.getResponseBody()) {
      out.write(body);
    }

  }

  @AfterAll
  static void stopModuleStub() {
    moduleStub.stop(0);
  }

  private String moduleUri() {
    return "http://localhost:"
        + moduleStub.getAddress().getPort();
  }

  private String cookie;

  @BeforeEach
  void logIn() {

    cookie = loginToGui(USER_MARTIN);

  }

  @Test
  void requestsAreForwardedToTheModuleAndResponsesPassedBack() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri());

    // route registration is announced by an application event, so it becomes
    // effective shortly after the registration call returns
    await().untilAsserted(() -> {
      final var response = send(HttpRequest
          .newBuilder(URI.create(url("/wm/"
              + moduleId
              + "/some/path?q=1")))
          .header("Cookie", cookie)
          .header("X-Test-Header", "test-value")
          .GET()
          .build());
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).contains("from module");
      assertThat(response.headers().firstValue("X-Module-Header")).hasValue("module-value");
    });

    final var recorded = lastRequest.get();
    assertThat(recorded.method()).isEqualTo("GET");
    assertThat(recorded.path()).isEqualTo("/some/path");
    assertThat(recorded.query()).isEqualTo("q=1");
    assertThat(recorded.testHeader()).isEqualTo("test-value");

  }

  /**
   * A module may show a page of its own in a frame, a viewer for PDF files for example. It says with
   * {@code X-Frame-Options} that the cockpit may do that, and the security chain must not take it
   * back.
   */
  @Test
  void aModuleSaysItselfWhetherItsPageMayBeFramed() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri());

    await().untilAsserted(() -> {
      final var framed = answerOf(moduleId, "/framed/viewer.html");
      assertThat(framed.statusCode()).isEqualTo(200);
      assertThat(framed.headers().allValues("X-Frame-Options")).containsExactly("SAMEORIGIN");
      assertThat(framed.headers().allValues("Cache-Control")).containsExactly("max-age=60");
      assertThat(framed.headers().allValues("X-XSS-Protection")).containsExactly("1; mode=block");
    });

  }

  /** A module which says nothing gets the answer of the chain, and by default nobody frames it. */
  @Test
  void aPageOfAModuleWhichSaysNothingIsNotFramed() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri());

    await().untilAsserted(() -> {
      final var silent = answerOf(moduleId, "/page.html");
      assertThat(silent.statusCode()).isEqualTo(200);
      assertThat(silent.headers().allValues("X-Frame-Options")).containsExactly("DENY");
    });

  }

  private HttpResponse<String> answerOf(
      final String moduleId,
      final String path) {

    return send(HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + path)))
        .header("Cookie", cookie)
        .GET()
        .build());

  }

  @Test
  void moduleUriPathIsPrependedWhenForwarding() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri()
        + "/base");

    await().untilAsserted(() -> {
      final var response = send(HttpRequest
          .newBuilder(URI.create(url("/wm/"
              + moduleId
              + "/sub/resource")))
          .header("Cookie", cookie)
          .GET()
          .build());
      assertThat(response.statusCode()).isEqualTo(200);
    });

    assertThat(lastRequest.get().path()).isEqualTo("/base/sub/resource");

  }

  /**
   * A business id may hold a slash, and a module may map it as one segment of its path, like
   * {@code /loan-request/{requestId}}. The browser sends the slash as {@code %2F}, and the module
   * has to get it that way.
   */
  @Test
  void anEncodedSlashInASegmentReachesTheModuleEncoded() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri());

    await().untilAsserted(() -> assertThat(send(HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + "/api/loan-request/this%2Fis%2Fa%2Fslashed%2Furl")))
        .header("Cookie", cookie)
        .GET()
        .build()).statusCode()).isEqualTo(200));

    assertThat(lastRequest.get().encodedPath()).isEqualTo("/api/loan-request/this%2Fis%2Fa%2Fslashed%2Furl");

  }

  @Test
  void anEncodedSlashReachesTheModuleBelowThePathOfItsUri() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri()
        + "/base");

    await().untilAsserted(() -> assertThat(send(HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + "/api/loan-request/a%2Fb")))
        .header("Cookie", cookie)
        .GET()
        .build()).statusCode()).isEqualTo(200));

    assertThat(lastRequest.get().encodedPath()).isEqualTo("/base/api/loan-request/a%2Fb");

  }

  /**
   * The path keeps every other escape as it came. The query reaches the module with the same
   * values, although the gateway writes it anew: a space may come as {@code %20} instead of
   * {@code +}.
   */
  @Test
  void otherEscapesAndTheQueryReachTheModuleUnchanged() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri());

    await().untilAsserted(() -> assertThat(send(HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + "/files/a%20b%2Bc%C3%A4%3Fd?q=a%20b&r=%26%3D%2F%2B&r=second")))
        .header("Cookie", cookie)
        .GET()
        .build()).statusCode()).isEqualTo(200));

    final var recorded = lastRequest.get();
    assertThat(recorded.encodedPath()).isEqualTo("/files/a%20b%2Bc%C3%A4%3Fd");
    assertThat(recorded.query()).isEqualTo("q=a b&r=&=/+&r=second");

  }

  /**
   * An encoded slash with a dot segment around it would climb out of the path of the module on a
   * server which decodes the slash. The firewall refuses it, and the module never sees it.
   */
  @Test
  void anEncodedSlashNextToADotSegmentDoesNotReachTheModule() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri()
        + "/base");
    await().untilAsserted(() -> assertThat(send(HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + "/api/ping")))
        .header("Cookie", cookie)
        .GET()
        .build()).statusCode()).isEqualTo(200));
    lastRequest.set(null);

    final var response = send(HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + "/api/a%2F..%2F..%2Fsecret")))
        .header("Cookie", cookie)
        .GET()
        .build());

    assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST.value());
    assertThat(lastRequest.get()).isNull();

  }

  /**
   * Outside the proxy an encoded slash is refused, as Spring Security does by default. The GUI API
   * takes no business id in its path.
   */
  @Test
  void anEncodedSlashOutsideTheProxyIsRefused() {

    final var response = send(HttpRequest
        .newBuilder(URI.create(url("/gui/api/v1/app/info%2Fother")))
        .header("Cookie", cookie)
        .GET()
        .build());

    assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST.value());

  }

  @Test
  void requestBodiesReachTheModule() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri());

    await().untilAsserted(() -> {
      final var response = send(HttpRequest
          .newBuilder(URI.create(url("/wm/"
              + moduleId
              + "/api/action")))
          .header("Cookie", cookie)
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString("{ \"command\": \"go\" }"))
          .build());
      assertThat(response.statusCode()).isEqualTo(200);
    });

    final var recorded = lastRequest.get();
    assertThat(recorded.method()).isEqualTo("POST");
    assertThat(recorded.path()).isEqualTo("/api/action");
    assertThat(recorded.body()).isEqualTo("{ \"command\": \"go\" }");

  }

  /**
   * A module which compresses its answer hands the browser the compressed bytes and says so in
   * {@code Content-Encoding}. The proxy passes both on as they are. A proxy which unpacked the
   * body but kept the header, or dropped the header, would break the cache of the browser and
   * send more bytes than the module did.
   */
  @Test
  void aCompressedAnswerOfTheModuleReachesTheBrowserAsItIs() throws Exception {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri());
    final var request = HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + "/manifest.json")))
        .header("Cookie", cookie)
        .header("Accept-Encoding", "gzip")
        .GET()
        .build();

    await().untilAsserted(() -> assertThat(send(request).statusCode()).isEqualTo(200));
    final var response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());

    assertThat(response.headers().firstValue("Content-Encoding")).hasValue("gzip");
    try (var unpacked = new GZIPInputStream(new ByteArrayInputStream(response.body()))) {
      assertThat(new String(unpacked.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(MANIFEST);
    }

  }

  /**
   * The proxy speaks HTTP/1.1 with the module. It asks for no upgrade to HTTP/2 over a plain
   * connection ({@code Upgrade: h2c}), which some development servers, Vite among them, do not
   * answer the way the client expects.
   */
  @Test
  void theProxyAsksTheModuleForNoUpgrade() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri());

    await().untilAsserted(() -> assertThat(send(HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + moduleId
            + "/plain")))
        .header("Cookie", cookie)
        .GET()
        .build()).statusCode()).isEqualTo(200));

    assertThat(lastRequest.get().path()).isEqualTo("/plain");
    assertThat(lastRequest.get().upgrade()).isNull();

  }

  /**
   * The cockpit lets nobody through to a workflow module who is not logged in, although the module
   * checks the login itself. The request gets 401 and never reaches the module.
   */
  @Test
  void aRequestWithoutALoginDoesNotReachTheModule() {

    final var moduleId = unique("proxied-module");
    registerWorkflowModule(moduleId, moduleUri());
    final var path = "/wm/"
        + moduleId
        + "/remoteEntry.js";
    // the route is in place once a request with a login gets through
    await().untilAsserted(() -> assertThat(send(HttpRequest
        .newBuilder(URI.create(url(path)))
        .header("Cookie", cookie)
        .GET()
        .build()).statusCode()).isEqualTo(200));
    lastRequest.set(null);

    final var response = send(HttpRequest
        .newBuilder(URI.create(url(path)))
        .GET()
        .build());

    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(lastRequest.get()).isNull();

  }

  /**
   * An unregistered module id falls through to the single-page application instead of the
   * gateway. The assertion is on the stub and not on the status code, which keeps the test
   * independent of whether the bundle of that application was part of the build.
   */
  @Test
  void unknownModuleRouteIsNotForwarded() {

    lastRequest.set(null);
    send(HttpRequest
        .newBuilder(URI.create(url("/wm/"
            + unique("never-registered")
            + "/anything")))
        .header("Cookie", cookie)
        .GET()
        .build());
    assertThat(lastRequest.get()).isNull();

  }

}
