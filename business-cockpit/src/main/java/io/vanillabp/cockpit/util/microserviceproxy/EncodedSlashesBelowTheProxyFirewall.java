package io.vanillabp.cockpit.util.microserviceproxy;

import java.util.Locale;

import org.springframework.security.web.firewall.FirewalledRequest;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.StrictHttpFirewall;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Spring Security's firewall, which lets an encoded slash ({@code %2F}) in below
 * {@link MicroserviceProxyRegistry#WORKFLOW_MODULES_PATH_PREFIX} only. A workflow module may have a
 * path like {@code /loan-request/{requestId}}, and a business id may hold a slash. The browser
 * sends such an id as {@code %2F}, and the module needs it as one segment of the path.
 * <p>
 * Everywhere else the firewall refuses an encoded slash, as Spring Security does by default. Below
 * the proxy it refuses one as well where the path, with every {@code %2F} read as a slash, has a
 * segment {@code .} or {@code ..}. Such a path would climb out of the path of the module on a
 * server which decodes the slash. Every other rule of {@link StrictHttpFirewall} stays as it is,
 * for example an encoded dot, an encoded percent sign or a semicolon are refused everywhere.
 */
public class EncodedSlashesBelowTheProxyFirewall implements HttpFirewall {

  private static final String ENCODED_SLASH = "%2f";

  private final StrictHttpFirewall everywhereElse = new StrictHttpFirewall();

  private final StrictHttpFirewall belowTheProxy = new StrictHttpFirewall();

  /**
   * Creates the firewall with Spring Security's defaults, and an encoded slash allowed below the
   * proxy.
   */
  public EncodedSlashesBelowTheProxyFirewall() {

    belowTheProxy.setAllowUrlEncodedSlash(true);

  }

  @Override
  public FirewalledRequest getFirewalledRequest(
      final HttpServletRequest request) throws RequestRejectedException {

    if (mayHoldAnEncodedSlash(request)) {
      return belowTheProxy.getFirewalledRequest(request);
    }
    return everywhereElse.getFirewalledRequest(request);

  }

  @Override
  public HttpServletResponse getFirewalledResponse(
      final HttpServletResponse response) {

    return everywhereElse.getFirewalledResponse(response);

  }

  private static boolean mayHoldAnEncodedSlash(
      final HttpServletRequest request) {

    final var requestUri = request.getRequestURI();
    final var contextPath = request.getContextPath();
    if ((requestUri == null) || (contextPath == null) || !requestUri.startsWith(contextPath)) {
      return false;
    }
    final var encodedPath = requestUri.substring(contextPath.length());
    if (!encodedPath.startsWith(MicroserviceProxyRegistry.WORKFLOW_MODULES_PATH_PREFIX)) {
      return false;
    }
    final var withSlashesDecoded = encodedPath.toLowerCase(Locale.ROOT).replace(ENCODED_SLASH, "/");
    for (final var segment : withSlashesDecoded.split("/", -1)) {
      if (segment.equals(".") || segment.equals("..")) {
        return false;
      }
    }
    return true;

  }

}
