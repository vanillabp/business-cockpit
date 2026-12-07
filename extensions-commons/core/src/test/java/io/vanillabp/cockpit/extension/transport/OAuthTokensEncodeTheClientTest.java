package io.vanillabp.cockpit.extension.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.sun.net.httpserver.HttpServer;

import io.vanillabp.cockpit.extension.config.RestTransportConfiguration;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * RFC 6749, section 2.3.1: the client id and the client secret are form encoded before they are
 * joined into the basic header. A secret with a ':' or a '%' would otherwise reach the
 * authorization server as another secret, and every token request would be refused. Asserted
 * against an authorization server of the test's own.
 */
@ExtendWith(SuppressOutputExtension.class)
class OAuthTokensEncodeTheClientTest {

  private static final String CLIENT_ID = "workflow module";

  private static final String CLIENT_SECRET = "s3:cr%et&more";

  private HttpServer authorizationServer;

  private String authorizationReceived;

  private String bodyReceived;

  @BeforeEach
  void startTheAuthorizationServer() throws IOException {

    authorizationServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    authorizationServer.createContext("/token", exchange -> {
      authorizationReceived = exchange.getRequestHeaders().getFirst("Authorization");
      bodyReceived = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      final var answer = "{\"access_token\":\"the-token\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, answer.length);
      exchange.getResponseBody().write(answer);
      exchange.close();
    });
    authorizationServer.start();

  }

  @AfterEach
  void stopTheAuthorizationServer() {

    authorizationServer.stop(0);

  }

  private OAuthTokens tokens(
      final boolean clientInAuthorizationHeader) {

    final var oauth = new RestTransportConfiguration.OAuth(
        "http://localhost:"
            + authorizationServer.getAddress().getPort()
            + "/token", CLIENT_ID, CLIENT_SECRET, clientInAuthorizationHeader, Duration
                .ofSeconds(5), Duration.ofSeconds(5), null, true, null, null);
    return new OAuthTokens(new RestTransportConfiguration(
        "http://localhost:1", null, null, null, null, null, true, null, null, oauth));

  }

  @Test
  void theBasicHeaderJoinsTheFormEncodedIdAndSecret() {

    assertEquals("Bearer the-token", tokens(true).authorization());

    assertEquals("Basic ", authorizationReceived.substring(0, "Basic ".length()));
    final var joined = new String(
        Base64.getDecoder().decode(authorizationReceived.substring("Basic ".length())), StandardCharsets.UTF_8);
    assertEquals("workflow+module:s3%3Acr%25et%26more", joined);
    assertEquals("grant_type=client_credentials", bodyReceived);

  }

  @Test
  void theFormCarriesTheEncodedIdAndSecretWithoutABasicHeader() {

    assertEquals("Bearer the-token", tokens(false).authorization());

    assertNull(authorizationReceived);
    assertEquals("grant_type=client_credentials&client_id=workflow+module&client_secret=s3%3Acr%25et%26more",
        bodyReceived);

  }

}
