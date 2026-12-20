package io.vanillabp.cockpit.itest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import io.vanillabp.cockpit.gui.api.v1.client.model.UserTasksRequest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the skill {@code business-cockpit-creator} promises about {@code additionalProperties} of
 * {@code GET /app/info}, in {@code references/gui-api.md}, section "The endpoints": the backend
 * fills the map from {@code business-cockpit.additional-properties}, a string stays a string, and
 * a list becomes an object with the keys {@code 0}, {@code 1} and so on. And what it promises in
 * section "Sorting": a replacement for the dot in a key of the business data may appear in a path
 * below {@code details.}.
 * <p>
 * The test needs a context of its own, because the cockpit reads the keys at startup. It closes
 * that context afterwards, so it does not keep running next to the shared one.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@TestPropertySource(properties = {
    "business-cockpit.additional-properties.languages=en,de", "business-cockpit.additional-properties.as-a-list[0]=en", "business-cockpit.additional-properties.as-a-list[1]=de", "business-cockpit.mongodb.map-key-dot-replacement=#"
})
@DirtiesContext
class TheGuiApiSkillOnWhatTheInstallationSaysTest extends GuiApiSkillTestBase {

  @Test
  void appInfoReturnsAdditionalPropertiesWithAStringAsItIsAndAListAsAnObjectWithTheKeys0And1() {

    final var answer = send(HttpRequest
        .newBuilder(URI.create(url(ALL_TASKS
            + "/app/info")))
        .GET()
        .build());

    assertThat(answer.statusCode()).isEqualTo(HttpStatus.OK.value());
    final var additionalProperties = json(answer).read("$.additionalProperties", Map.class);
    assertThat(additionalProperties.get("languages")).isEqualTo("en,de");
    assertThat(additionalProperties.get("as-a-list")).isEqualTo(Map.of("0", "en", "1", "de"));

  }

  @Test
  void aReplacementForTheDotWhichIsConfiguredMayAppearBelowDetails() {

    final var answer = tasklist(loginToGui(USER_MARTIN))
        .getUserTasks(new UserTasksRequest().pageSize(1).sort("details.order#id"), null);

    assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.OK);

  }

}
