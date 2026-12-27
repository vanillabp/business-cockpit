package io.vanillabp.cockpit.coverage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.SharedVersions;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The versions of the modules which both platforms use, against the BOMs of Spring Boot and
 * Quarkus. {@link SharedVersions} says what is compared and why.
 */
@ExtendWith(SuppressOutputExtension.class)
public class SharedVersionsTest {

  @Test
  @DisplayName("Each version which both platforms share is the older of the two they manage")
  public void eachSharedVersionIsTheOlderOneOfBothPlatforms() {

    SharedVersions
        .ofTheRepositoryUnderTest("parents/spring-boot/pom.xml", "parents/quarkus/pom.xml")
        .areTheOlderOnesOfBothPlatforms("parents/shared/pom.xml", "test-coverage-report/coverage-gate/pom.xml");

  }

}
