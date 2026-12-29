package io.vanillabp.cockpit.config.web;

import java.io.IOException;

import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/**
 * A workflow module says itself, with the header {@code X-Frame-Options}, whether one of its pages may
 * be shown in a frame. A form with a viewer for PDF files needs that, for example.
 * <p>
 * Spring Security sets this header after the module has answered, and it replaces a value which is
 * already there. It does so for this header only, every other one of its writers leaves the value of the
 * module alone. So without this filter {@code SAMEORIGIN} of a module became {@code DENY}, and the frame
 * stayed empty. Where the module says nothing, the value of the security chain counts, as before.
 * <p>
 * It is a servlet filter and not part of a security chain, because the application writes the
 * chains, and this holds whatever chain it writes.
 */
@Configuration
public class AModuleDecidesAboutItsFrames {

  /**
   * The header by which a page says who may show it in a frame.
   */
  public static final String FRAME_OPTIONS = "X-Frame-Options";

  /**
   * The paths which are answered by the workflow modules.
   */
  public static final String MODULE_PATHS = "/wm/*";

  /**
   * Creates the configuration. Spring creates it because of {@code @Configuration}.
   */
  public AModuleDecidesAboutItsFrames() {
  }

  /**
   * Registers the filter for the paths of the workflow modules.
   *
   * @return The registration
   */
  @Bean
  public FilterRegistrationBean<KeepsTheFrameOptions> aModuleDecidesAboutItsFramesFilter() {

    final var registration = new FilterRegistrationBean<>(new KeepsTheFrameOptions());
    registration.addUrlPatterns(MODULE_PATHS);
    // around the security chain, so whatever the chain sets passes here
    registration.setOrder(SecurityFilterProperties.DEFAULT_FILTER_ORDER - 1);
    return registration;

  }

  /**
   * Hands on a response in which the first value of the header stays. The proxy writes the headers of
   * the module first.
   */
  public static class KeepsTheFrameOptions extends OncePerRequestFilter {

    /**
     * Creates the filter.
     */
    public KeepsTheFrameOptions() {
    }

    @Override
    protected void doFilterInternal(
        final HttpServletRequest request,
        final HttpServletResponse response,
        final FilterChain filterChain) throws ServletException, IOException {

      filterChain.doFilter(request, new HttpServletResponseWrapper(response) {

        @Override
        public void setHeader(
            final String name,
            final String value) {

          if (FRAME_OPTIONS.equalsIgnoreCase(name) && containsHeader(name)) {
            return;
          }
          super.setHeader(name, value);

        }

      });

    }

  }

}
