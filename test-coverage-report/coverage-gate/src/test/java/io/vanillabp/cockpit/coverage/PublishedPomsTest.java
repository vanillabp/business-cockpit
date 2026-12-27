package io.vanillabp.cockpit.coverage;

import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.CoverageGate;
import io.vanillabp.integration.test.utils.PublishedPom;
import io.vanillabp.integration.test.utils.PublishedPoms;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Checks that a tool which only compiles our source stays off the classpath of the applications
 * which use our artifacts.
 * <p>
 * Lombok and the annotation processors of Quarkus and Spring Boot are used while javac runs.
 * Once the class file exists, they have nothing left to do. An application asked for the
 * cockpit, not for them. Every jar it did not ask for is one more thing to ship and to answer a
 * CVE report about. The scope for such a tool is {@code provided}: it puts the jar on our own
 * compile path and hands it to nobody.
 * <p>
 * The check itself is in {@link PublishedPoms} in the module 'test-utils' of the platform. Every
 * VanillaBP repository can make this mistake, and they all make it in the same way. So the rule
 * lives in one place and each repository calls it. A copy per repository drifts, and the check
 * is only worth something if it still runs in two years. This test is the caller. It names the
 * file this repository publishes and the tools of this build.
 * <p>
 * This repository publishes the POMs which the flatten plugin writes, so the check reads those.
 * They are what an application resolves: every version is written out, and a scope which only a
 * dependencyManagement names is already copied into the declaration. The flatten plugin writes
 * them in the phase 'process-resources' of each module, and this module is the last one of the
 * reactor, so they are there when the test runs. The test lives in the module which already
 * gates this repository as a whole, because it asks about the repository and not about one
 * module.
 * <p>
 * A second check reads how the build is put together. Each module gets the BOM of its own
 * platform through its parents, and no module gets both. Where a module gets both, the first
 * import wins for every library the two have in common, and the module builds with versions the
 * other platform chose. This check reads the source POMs, because the parents and the imports
 * are written there. See decision 140 in the repository's DECISIONS.md.
 * <p>
 * A third check is about the addresses in the POM of this module. Maven appends the name of
 * each module to the url and the scm addresses it inherits, and such an address opens nothing.
 * This module inherits them through two parents, like the published modules. So if the root POM
 * stops switching the appending off, this module shows it too. The BOM does not inherit the root
 * POM and writes its addresses out itself.
 */
@ExtendWith(SuppressOutputExtension.class)
public class PublishedPomsTest {

  /** The one address every artifact of this repository names, whichever module it is. */
  private static final String REPOSITORY = "https://github.com/vanillabp/business-cockpit";

  /**
   * The tools of this build, each as {@code groupId:artifactId}. When this repository starts to
   * use a new tool, add it here, because nothing else knows that it is a tool.
   */
  private static final Set<String> TOOLS_OF_THIS_BUILD = Set
      .of(
          "org.projectlombok:lombok",
          "io.quarkus:quarkus-extension-processor",
          "org.mapstruct:mapstruct-processor");

  @Test
  @DisplayName("no POM of this repository hands an application a tool of the build")
  public void noPomHandsAnApplicationAToolOfTheBuild() {

    PublishedPoms
        .ofTheRepositoryUnderTest(PublishedPoms.THE_FLATTENED_POM)
        .handAnApplicationNoToolOfTheBuild(TOOLS_OF_THIS_BUILD);

  }

  @Test
  @DisplayName("no module of this repository gets the BOMs of both platforms")
  public void noModuleGetsTheBomsOfBothPlatforms() {

    PublishedPoms
        .ofTheRepositoryUnderTest(PublishedPoms.THE_SOURCE_POM)
        .onlyOnePlatformBomPerModule();

  }

  @Test
  @DisplayName("the published POM of this module names an address which opens")
  public void thePublishedPomNamesAnAddressWhichOpens() {

    PublishedPom
        .ofTheModuleUnderTest()
        .pointsAt(REPOSITORY);

  }

  /**
   * The BOM has the release parent as its parent, because an application would get everything it
   * inherits. So it writes its address itself, and it is published as it is written.
   */
  @Test
  @DisplayName("the published BOM names an address which opens")
  public void thePublishedBomNamesAnAddressWhichOpens() {

    PublishedPom
        .ofTheSourcePomAt(CoverageGate
            .repositoryRoot("coverage.repository.root")
            .resolve("bom"))
        .pointsAt(REPOSITORY);

  }

}
