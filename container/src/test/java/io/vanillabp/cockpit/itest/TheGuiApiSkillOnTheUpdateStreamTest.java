package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.jayway.jsonpath.JsonPath;

import io.vanillabp.cockpit.gui.api.v1.client.model.UserTaskIds;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the skill {@code business-cockpit-creator} promises about the update stream, in
 * {@code references/gui-api.md}, section "The update stream". Each test names the sentence it
 * checks. The stream is in the cockpit's own OpenAPI file, and the skill tells the user interface
 * to open it without the generated client, so these tests read it as a browser does.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TheGuiApiSkillOnTheUpdateStreamTest extends GuiApiSkillTestBase {

  private String moduleId;
  private String token;
  private String martin;

  @BeforeEach
  void registerModuleAndLogin() {
    moduleId = unique("skill-stream");
    token = unique("token");
    registerWorkflowModule(moduleId, "http://localhost:65000/module");
    martin = loginToGui(USER_MARTIN);
  }

  private String reportTaskFor(
      final String whoSeesIt) {
    return reportTask(moduleId, unique("case"), """
        "detailsFulltextSearch": "%s", %s
        """.formatted(token, whoSeesIt));
  }

  private Queue<String> openedStream(
      final String cookie) {

    final var lines = openEventStream(cookie);
    await().untilAsserted(() -> assertThat(eventsNamed("ping", lines)).isNotEmpty());
    return lines;

  }

  @Test
  void aPingComesAbout300MillisecondsAfterConnecting() {

    final var lines = openEventStream(martin);

    await()
        .atMost(Duration.ofSeconds(2))
        .pollInterval(Duration.ofMillis(50))
        .untilAsserted(() -> assertThat(eventsNamed("ping", lines)).isNotEmpty());

  }

  @Test
  void aNewStreamStartsWithAReloadForEveryKindWithAnEmptyIdAndWithoutAnInitiator() {

    final var lines = openedStream(martin);

    await().untilAsserted(() -> {
      assertThat(elementsOfType("RELOAD", "UserTask", lines)).isNotEmpty();
      assertThat(elementsOfType("RELOAD", "Workflow", lines)).isNotEmpty();
    });
    for (final var kind : List.of("UserTask", "Workflow")) {
      @SuppressWarnings("unchecked")
      final var event = (Map<String, Object>) elementsOfType("RELOAD", kind, lines).get(0).get("event");
      assertThat(event.get("id")).as(kind).isEqualTo("");
      assertThat(event).as(kind).doesNotContainKeys("initiator", "initiatorKind");
    }

  }

  @Test
  void anEventNamesTheKindTheIdTheTypeTheWorkflowModuleAndTheUserWhoMadeTheChange() {

    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    final var lines = openedStream(martin);

    tasklist(martin).claimTask(userTaskId, null);

    final var update = "@.event.id == '"
        + userTaskId
        + "' && @.event.type == 'UPDATE'";
    await().untilAsserted(() -> assertThat(elementsWhere(update, "UserTask", lines)).isNotEmpty());
    final var element = elementsWhere(update, "UserTask", lines).get(0);
    assertThat(element.get("workflowModuleId")).isEqualTo(moduleId);
    assertThat(element.get("event")).isEqualTo(Map.of(
        "id", userTaskId, "name", "UserTask", "type", "UPDATE", "initiatorKind", "USER", "initiator", USER_MARTIN));

  }

  @Test
  void aChangeReportedByTheWorkflowModuleIsMarkedSystemAndNamesNoInitiator() {

    final var lines = openedStream(martin);

    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");

    await().untilAsserted(() -> assertThat(elementsAbout(userTaskId, "UserTask", lines)).isNotEmpty());
    assertThat(elementsAbout(userTaskId, "UserTask", lines).get(0).get("event")).isEqualTo(Map.of(
        "id", userTaskId, "name", "UserTask", "type", "INSERT", "initiatorKind", "SYSTEM"));

  }

  @Test
  void markingAUserTaskAsReadOrUnreadAlsoByOpeningItIsNoChangeAndSendsNoEvent() {

    final var lines = openedStream(martin);
    final var userTaskId = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    await().untilAsserted(() -> assertThat(elementsAbout(userTaskId, "UserTask", lines)).hasSize(1));

    tasklist(martin).getUserTask(userTaskId, true);
    tasklist(martin).markTaskAsRead(userTaskId, true);
    tasklist(martin).markTasksAsRead(new UserTaskIds().userTaskIds(List.of(userTaskId)), null);
    final var marker = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    await().untilAsserted(() -> assertThat(elementsAbout(marker, "UserTask", lines)).isNotEmpty());

    assertThat(elementsAbout(userTaskId, "UserTask", lines)).hasSize(1);

  }

  @Test
  void aStreamSendsNothingItsUserMayNotKnow() {

    final var petra = loginToGui(USER_PETRA);
    final var lines = openedStream(petra);

    final var ofMartin = reportTaskFor("\"candidateUsers\": [ \"martin\" ]");
    tasklist(martin).claimTask(ofMartin, null);
    final var marker = reportTaskFor("\"candidateUsers\": [ \"petra\" ]");
    await().untilAsserted(() -> assertThat(elementsAbout(marker, "UserTask", lines)).isNotEmpty());

    assertThat(elementsAbout(ofMartin, "UserTask", lines)).isEmpty();

  }

  /** One event of the stream, its data put together from all its {@code data:} lines. */
  private record Event(String name, String data) {
  }

  /**
   * Splits the lines into events. An empty line ends an event, as the format of server-sent
   * events says. An event still being written is left out.
   */
  private static List<Event> events(
      final Queue<String> lines) {

    final var result = new ArrayList<Event>();
    final var fields = new LinkedHashMap<String, StringBuilder>();
    for (final var line : List.copyOf(lines)) {
      if (line.isEmpty()) {
        if (!fields.isEmpty()) {
          result.add(new Event(valueOf(fields, "event"), valueOf(fields, "data")));
        }
        fields.clear();
        continue;
      }
      final var colon = line.indexOf(':');
      fields.merge(line.substring(0, colon), new StringBuilder(line.substring(colon + 1)), (
          known,
          more) -> known.append('\n').append(more));
    }
    return result;

  }

  private static String valueOf(
      final Map<String, StringBuilder> fields,
      final String field) {

    final var value = fields.get(field);
    return value == null ? null : value.toString();

  }

  private static List<Event> eventsNamed(
      final String name,
      final Queue<String> lines) {
    return events(lines).stream().filter(event -> name.equals(event.name())).toList();
  }

  private static List<Map<String, Object>> elementsWhere(
      final String filter,
      final String name,
      final Queue<String> lines) {

    return eventsNamed(name, lines)
        .stream()
        .flatMap(event -> JsonPath.<List<Map<String, Object>>>read(event.data(), "$[?("
            + filter
            + ")]").stream())
        .toList();

  }

  private static List<Map<String, Object>> elementsAbout(
      final String id,
      final String name,
      final Queue<String> lines) {
    return elementsWhere("@.event.id == '"
        + id
        + "'", name, lines);
  }

  private static List<Map<String, Object>> elementsOfType(
      final String type,
      final String name,
      final Queue<String> lines) {
    return elementsWhere("@.event.type == '"
        + type
        + "'", name, lines);
  }

}
