package io.vanillabp.cockpit.config;

import org.apache.tomcat.util.buf.EncodedSolidusHandling;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.tomcat.TomcatConnectorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.web.firewall.HttpFirewall;

import com.phactum.mongodb.changesets.ChangesetApplier;

import io.vanillabp.cockpit.util.microserviceproxy.EncodedSlashesBelowTheProxyFirewall;
import io.vanillabp.cockpit.util.microserviceproxy.MicroserviceProxyRegistry;

/**
 * Sets up the registry which forwards requests to the user interfaces of the workflow modules.
 */
@Configuration
public class MicroserviceProxyConfiguration {

  /**
   * Creates the configuration. Spring creates it because of {@code @Configuration}.
   */
  public MicroserviceProxyConfiguration() {
  }

  /**
   * The registry of the routes to the workflow modules.
   *
   * @param changesetsHaveBeenApplied not read. The registry is filled from MongoDB while it is
   *      built, so the changesets which create the collection it reads must have run first.
   *      Asking for the bean which runs them makes this order visible at compile time. It has to
   *      be {@link ChangesetApplier}, not the auto-configuration which declares it. A
   *      configuration class exists before its own beans do. Asking for it would compile and
   *      start, but guarantee nothing.
   * @return The registry of the routes
   */
  @Bean
  public MicroserviceProxyRegistry microserviceProxyRegistry(
      final ChangesetApplier changesetsHaveBeenApplied) {

    return new MicroserviceProxyRegistry();

  }

  /**
   * Spring Security's firewall, which lets an encoded slash in below the proxy only, so a business
   * id with a slash reaches the workflow module as one segment of the path. An application which
   * has a firewall of its own keeps it, and then decides itself about an encoded slash.
   *
   * @return The firewall
   */
  @Bean
  @ConditionalOnMissingBean(HttpFirewall.class)
  public HttpFirewall encodedSlashesBelowTheProxyFirewall() {

    return new EncodedSlashesBelowTheProxyFirewall();

  }

  /**
   * Tomcat refuses an encoded slash in a path with 400 by default, before Spring Security or the
   * proxy see the request. With {@code decode}, Tomcat lets it in. The path the proxy forwards
   * is the one the browser sent, still encoded, and Spring Security's firewall decides where an
   * encoded slash is allowed, see {@link EncodedSlashesBelowTheProxyFirewall}.
   */
  @Configuration
  @ConditionalOnClass(name = "org.apache.catalina.startup.Tomcat")
  public static class EncodedSlashesInTomcat {

    /**
     * Creates the configuration. Spring creates it because of {@code @Configuration}.
     */
    public EncodedSlashesInTomcat() {
    }

    /**
     * Lets an encoded slash in a path reach the application.
     *
     * @return The customizer of Tomcat's connector
     */
    @Bean
    public TomcatConnectorCustomizer encodedSlashesReachTheApplication() {

      return connector -> connector.setEncodedSolidusHandling(EncodedSolidusHandling.DECODE.getValue());

    }

  }

}
