package io.vanillabp.cockpit.coverage;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import io.vanillabp.integration.test.utils.CoverageGate;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Checks that each version pinned for the modules of both platforms is the older of the two
 * versions which the Spring Boot BOM and the Quarkus BOM manage.
 * <p>
 * A module which runs on both platforms inherits neither BOM. So its versions are written out
 * in {@code parents/shared/pom.xml}, and the coverage gate, which belongs to neither platform,
 * writes out its JUnit. Such a version has to be the older one. The code of the shared modules
 * then uses only API which both platforms have, and an application of either platform gets
 * the version of its own BOM, which is the same or newer. Renovate does not raise these
 * versions, because it would raise them past the older BOM. So nothing but this test notices
 * when one of the BOMs moves.
 * <p>
 * The test does not read the BOMs itself. The two platform parents write their effective POM
 * into their {@code target} directory while they are built, and that file holds every version
 * the parent manages, with all imports resolved by Maven. A library which only one of the two
 * manages is compared with that one. A library which neither manages has no business in these
 * files: no BOM can tell its version, so it belongs to the root POM.
 */
@ExtendWith(SuppressOutputExtension.class)
public class SharedVersionsTest {

  private static final Path ROOT = CoverageGate.repositoryRoot("coverage.repository.root");

  /** The POMs which pin versions for code of both platforms, relative to the repository. */
  private static final List<String> POMS_WITH_SHARED_PINS = List
      .of("parents/shared/pom.xml", "test-coverage-report/coverage-gate/pom.xml");

  private static final String SPRING_BOOT = "parents/spring-boot";

  private static final String QUARKUS = "parents/quarkus";

  private static final Pattern PROPERTY = Pattern.compile("\\$\\{([^}]+)}");

  @Test
  @DisplayName("each pin of the modules of both platforms is the older version of the two BOMs")
  public void eachSharedPinIsTheOlderVersionOfTheTwoBoms() throws Exception {

    final var springBoot = managedVersionsOf(SPRING_BOOT);
    final var quarkus = managedVersionsOf(QUARKUS);

    final var findings = new ArrayList<String>();
    var pinsChecked = 0;
    for (final var pom : POMS_WITH_SHARED_PINS) {
      for (final var pin : pinsOf(ROOT.resolve(pom)).entrySet()) {
        ++pinsChecked;
        final var library = pin.getKey();
        final var pinned = pin.getValue();
        final var ofSpringBoot = springBoot.get(library);
        final var ofQuarkus = quarkus.get(library);
        final String expected;
        if ((ofSpringBoot == null) && (ofQuarkus == null)) {
          findings
              .add("  %s in %s: neither platform manages it. Its version belongs to the root POM."
                  .formatted(library, pom));
          continue;
        } else if (ofSpringBoot == null) {
          expected = ofQuarkus;
        } else if (ofQuarkus == null) {
          expected = ofSpringBoot;
        } else {
          expected = compareVersions(ofSpringBoot, ofQuarkus) <= 0 ? ofSpringBoot : ofQuarkus;
        }
        if (!expected.equals(pinned)) {
          findings
              .add("  %s in %s is %s, but it has to be %s (Spring Boot manages %s, Quarkus %s)"
                  .formatted(library, pom, pinned, expected, ofSpringBoot, ofQuarkus));
        }
      }
    }

    assertTrue(pinsChecked > 0, "No pin was found in "
        + POMS_WITH_SHARED_PINS);
    if (!findings.isEmpty()) {
      fail(("A version which both platforms share is not the older one of the two BOMs:\n"
          + "%s\n"
          + "Set it to the older of the two versions, the way the comment in parents/shared/pom.xml"
          + " says. A newer one would give the shared code API which the other platform does not"
          + " have.")
          .formatted(String.join("\n", findings)));
    }

  }

  /**
   * The versions which a platform parent manages, from the effective POM it writes while it is
   * built.
   */
  private static Map<String, String> managedVersionsOf(
      final String parent) throws Exception {

    final var effectivePom = ROOT.resolve(parent).resolve("target/effective-pom.xml");
    if (!Files.isRegularFile(effectivePom)) {
      fail(("%s is missing. The module %s writes it in the phase 'validate'. Build that module"
          + " in the same run, for example with '-am'.").formatted(effectivePom, parent));
    }
    final var versions = new HashMap<String, String>();
    for (final var dependency : managedDependenciesOf(projectOf(effectivePom))) {
      versions.put(coordinateOf(dependency), textOf(dependency, "version"));
    }
    return versions;

  }

  /**
   * The versions which a POM pins itself, imports left out, with the properties of the same POM
   * filled in.
   */
  private static Map<String, String> pinsOf(
      final Path pom) throws Exception {

    final var project = projectOf(pom);
    final var properties = new HashMap<String, String>();
    final var propertiesElement = childOf(project, "properties");
    if (propertiesElement != null) {
      for (final var property : childrenOf(propertiesElement)) {
        properties.put(property.getTagName(), property.getTextContent().trim());
      }
    }
    final var pins = new LinkedHashMap<String, String>();
    for (final var dependency : managedDependenciesOf(project)) {
      if ("import".equals(textOf(dependency, "scope"))) {
        continue;
      }
      pins.put(coordinateOf(dependency), withProperties(textOf(dependency, "version"), properties));
    }
    return pins;

  }

  private static String withProperties(
      final String value,
      final Map<String, String> properties) {

    final Matcher matcher = PROPERTY.matcher(value);
    final var result = new StringBuilder();
    while (matcher.find()) {
      final var name = matcher.group(1);
      if (!properties.containsKey(name)) {
        fail("The property '%s' is not defined in the POM which uses it".formatted(name));
      }
      matcher.appendReplacement(result, Matcher.quoteReplacement(properties.get(name)));
    }
    matcher.appendTail(result);
    return result.toString();

  }

  /**
   * Compares two versions part by part, numbers as numbers. Enough for the plain release
   * versions the BOMs name, such as {@code 2.0.18} against {@code 2.0.20}.
   */
  static int compareVersions(
      final String first,
      final String second) {

    final var partsOfFirst = first.split("[.-]");
    final var partsOfSecond = second.split("[.-]");
    for (var i = 0; i < Math.max(partsOfFirst.length, partsOfSecond.length); ++i) {
      final var a = i < partsOfFirst.length ? partsOfFirst[i] : "0";
      final var b = i < partsOfSecond.length ? partsOfSecond[i] : "0";
      final int result;
      if (a.matches("\\d+") && b.matches("\\d+")) {
        result = Long.compare(Long.parseLong(a), Long.parseLong(b));
      } else {
        result = a.compareTo(b);
      }
      if (result != 0) {
        return result;
      }
    }
    return 0;

  }

  private static Element projectOf(
      final Path pom) throws Exception {

    final var factory = DocumentBuilderFactory.newInstance();
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    final var root = factory.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
    // help:effective-pom writes <projects> around the project when it describes several
    if ("projects".equals(root.getTagName())) {
      return childOf(root, "project");
    }
    return root;

  }

  private static List<Element> managedDependenciesOf(
      final Element project) {

    final var dependencyManagement = childOf(project, "dependencyManagement");
    if (dependencyManagement == null) {
      return List.of();
    }
    final var dependencies = childOf(dependencyManagement, "dependencies");
    if (dependencies == null) {
      return List.of();
    }
    return childrenOf(dependencies);

  }

  private static String coordinateOf(
      final Element dependency) {

    return textOf(dependency, "groupId")
        + ":"
        + textOf(dependency, "artifactId");

  }

  private static String textOf(
      final Element element,
      final String child) {

    final var found = childOf(element, child);
    return found == null ? "" : found.getTextContent().trim();

  }

  private static Element childOf(
      final Element element,
      final String name) {

    for (final var child : childrenOf(element)) {
      if (name.equals(child.getTagName())) {
        return child;
      }
    }
    return null;

  }

  private static List<Element> childrenOf(
      final Element element) {

    final var children = new ArrayList<Element>();
    for (var node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
      if (node.getNodeType() == Node.ELEMENT_NODE) {
        children.add((Element) node);
      }
    }
    return children;

  }

}
