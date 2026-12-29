package io.vanillabp.cockpit.gui.api.v1;

import java.util.Objects;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.web.authentication.logout.LogoutHandler;

import io.vanillabp.cockpit.support.security.jwt.JwtSecurityContextRepository;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.support.security.usercontext.UserDetailsProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Ends the update streams of a person who logs out. Without it a stream goes on until its token
 * expires, and an open tab still learns that tasks of this person change.
 *
 * <p>The library brings no security chain, so the application adds this bean to the logout of its
 * own chain: {@code logout(logout -> logout.addLogoutHandler(closeUpdateStreamsAtLogout))}.
 *
 * <p>It ends the streams of every browser the person is logged in with, as far as they are open at
 * the instance which answers the logout. A browser whose login still stands connects again.
 */
public class CloseUpdateStreamsAtLogout implements LogoutHandler {

  private static final Logger logger = LoggerFactory.getLogger(CloseUpdateStreamsAtLogout.class);

  private final UpdateStreams updateStreams;

  private final JwtSecurityContextRepository loginCookie;

  private final UserDetailsProvider userDetailsProvider;

  /**
   * Creates the handler. Spring creates it as a bean.
   *
   * @param updateStreams The open streams
   * @param loginCookie Reads the login from the cookie of the request
   * @param userDetailsProvider Says who is logged in, the same way the streams know it
   */
  public CloseUpdateStreamsAtLogout(
      final UpdateStreams updateStreams,
      final JwtSecurityContextRepository loginCookie,
      final UserDetailsProvider userDetailsProvider) {

    this.updateStreams = updateStreams;
    this.loginCookie = loginCookie;
    this.userDetailsProvider = userDetailsProvider;

  }

  /**
   * Ends the streams. The logout goes on whatever happens here: a login which cannot be read, or a
   * user directory which fails, must not keep anybody logged in.
   *
   * @param authentication The login, or {@code null}. In a chain of the cockpit it is {@code null},
   *        because Spring Security answers the logout before the login cookie is read. So the
   *        cookie is read here
   */
  @Override
  public void logout(
      final HttpServletRequest request,
      final HttpServletResponse response,
      final Authentication authentication) {

    try {
      Stream
          .of(authentication, loginCookie.loadDeferredContext(request).get().getAuthentication())
          .filter(Objects::nonNull)
          .map(userDetailsProvider::getUserDetails)
          .filter(Objects::nonNull)
          .map(UserDetails::getId)
          .distinct()
          .forEach(updateStreams::closeStreamsOf);
    } catch (JwtException e) {
      // the streams of an expired login have ended with it
      logger.debug("A logout without a valid login closes no update stream", e);
    } catch (RuntimeException e) {
      logger.warn("Could not close the update streams at a logout. They end when their login expires.", e);
    }

  }

}
