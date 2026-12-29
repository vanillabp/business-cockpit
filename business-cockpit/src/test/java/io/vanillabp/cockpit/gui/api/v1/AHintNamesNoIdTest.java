package io.vanillabp.cockpit.gui.api.v1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.scheduling.TaskScheduler;

import io.vanillabp.cockpit.config.properties.ApplicationProperties;
import io.vanillabp.cockpit.gui.api.v1.UpdateStreamFixtures.Person;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility.TaskFacts;
import io.vanillabp.cockpit.tasklist.api.UserTaskListView;
import io.vanillabp.cockpit.tasklist.api.UserTaskStreamAudience;
import io.vanillabp.cockpit.users.model.Group;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Who gets the hint that somebody lost the sight of an entity, and what it says. And what a stream
 * knows of the lists when it opens, before any of them has answered.
 */
@ExtendWith(SuppressOutputExtension.class)
class AHintNamesNoIdTest {

  private static final Person MARTIN = Person.of("martin", "accounting");

  private static final Person PETRA = Person.of("petra", "sales");

  private static final String TASK = "a-task-of-sales";

  private UpdateStreamAudience audience;

  private UpdateStreams streams;

  @BeforeEach
  void theTaskIsVisibleToSalesOnly() {

    audience = mock(UpdateStreamAudience.class);
    when(audience.kindOfEntity()).thenReturn("UserTask");
    when(audience.viewsOf(any())).thenReturn(List.of());
    when(audience.reloadEvent()).thenReturn(new GuiEvent("UserTask", null, new UserTaskEvent()));
    when(audience.whatEachStreamMaySee(any(), any())).thenAnswer(question -> {
      final java.util.Collection<UpdateEmitter> all = question.getArgument(0);
      return new UpdateStreamAudience.WhatTheStreamsMaySee(all
          .stream()
          .filter(stream -> stream.belongsTo("petra"))
          .collect(java.util.stream.Collectors.toMap(stream -> stream, stream -> Set.of(TASK))), Map.of(), Map.of());
    });
    streams = aCockpitWithTheKey(1);

  }

  private UpdateStreams aCockpitWithTheKey(
      final int firstByte) {

    final var key = new byte[32];
    key[0] = (byte) firstByte;
    final var properties = new ApplicationProperties();
    properties.getJwt().setHmacSHA256Base64(Base64.getEncoder().encodeToString(key));
    properties.getGuiSse().setUpdateInterval(java.time.Duration.ofMillis(-1));
    return new UpdateStreams(properties, mock(TaskScheduler.class), List.of(audience));

  }

  @Test
  void onlyAStreamWhosePersonMayNotSeeTheEntityGetsAHint() {

    final var martin = opened(MARTIN);
    final var petra = opened(PETRA);

    changed(true);

    assertThat(martin.consumeEvents()).singleElement().satisfies(event -> {
      assertThat(event.getKindOfEntity()).isEqualTo("NoLongerVisible");
      assertThat(event.getWorkflowModuleId()).isNull();
      final var hint = (NoLongerVisibleEvent) event.getEvent();
      assertThat(hint.getName()).isEqualTo("UserTask");
      assertThat(hint.getRowHash()).isEqualTo(streams.rowHashOf("UserTask", MARTIN, TASK)).doesNotContain(TASK);
    });
    assertThat(petra.consumeEvents()).extracting(GuiEvent::getKindOfEntity).containsExactly("UserTask");

  }

  /** This instance answered the list itself, so the stream knows the row and names it. */
  @Test
  void aBrowserWhichIsKnownToShowTheRowGetsTheEventAndNoHint() {

    final var martin = opened(MARTIN);
    streams.listAnswered("UserTask", MARTIN, "view", List.of(TASK));

    changed(true);

    assertThat(martin.consumeEvents()).extracting(GuiEvent::getKindOfEntity).containsExactly("UserTask");

  }

  @Test
  void aChangeByWhichNobodyLosesTheSightSendsNoHint() {

    final var martin = opened(MARTIN);

    changed(false);

    assertThat(martin.consumeEvents()).isEmpty();

  }

  @Test
  void theHashIsTheSameAtEveryInstanceAndDiffersByUserKindAndKey() {

    final var ofMartin = streams.rowHashOf("UserTask", MARTIN, TASK);

    assertThat(aCockpitWithTheKey(1).rowHashOf("UserTask", MARTIN, TASK)).isEqualTo(ofMartin);
    assertThat(List.of(
        streams.rowHashOf("UserTask", PETRA, TASK),
        streams.rowHashOf("Workflow", MARTIN, TASK),
        streams.rowHashOf("UserTask", MARTIN, "another"),
        aCockpitWithTheKey(2).rowHashOf("UserTask", MARTIN, TASK))).doesNotContain(ofMartin);

  }

  /**
   * One list reads something from the request, and the request which opens a stream does not have
   * it. The stream opens all the same, with the views of the other lists.
   */
  @Test
  void aListWhichNeedsItsOwnRequestIsLeftOutWithOneWarning(
      final CapturedOutput output) {

    final var lists = new StaticListableBeanFactory();
    lists.addBean("wide", (UserTaskListView) user -> UserTaskVisibility.everyUserTask());
    lists.addBean("needsItsRequest", new ListWhichReadsItsRequest());
    lists.addBean("saysNothing", (UserTaskListView) user -> null);
    final var ofTheCockpit = new UserTaskStreamAudience(
        mock(MongoTemplate.class), lists.getBeanProvider(UserTaskListView.class));

    for (var tab = 0; tab < 2; ++tab) {
      assertThat(ofTheCockpit.viewsOf(MARTIN)).containsExactly(
          UserTaskVisibility.everythingTheUserMayWorkOn(MARTIN), UserTaskVisibility.everyUserTask());
    }

    assertThat(output.getAllOfThisTest().lines().filter(line -> line.contains(" WARN ")))
        .singleElement()
        .asString()
        .contains(ListWhichReadsItsRequest.class.getName())
        .contains("could not say what it may show");

  }

  private static class ListWhichReadsItsRequest implements UserTaskListView {

    @Override
    public UserTaskVisibility viewOf(
        final UserDetails user) {
      throw new IllegalArgumentException("the parameter 'team' is missing");
    }

  }

  /** Nobody knows here which groups a user is in, so an exclusion counts where a group could see it. */
  @Test
  void excludingAUserIsALossWhereTheyCouldHaveSeenTheTask() {

    final var sales = new Group();
    sales.setId("sales");
    final var martin = new io.vanillabp.cockpit.users.model.Person();
    martin.setId("martin");
    final var petra = new io.vanillabp.cockpit.users.model.Person();
    petra.setId("petra");

    final var ofSales = facts(null, List.of(sales), null, null);
    assertThat(ofSales.somebodyLosesSightBy(facts(null, List.of(sales), List.of(martin), null))).isTrue();
    assertThat(ofSales.somebodyLosesSightBy(facts(null, List.of(sales), List.of(martin), List.of(martin))))
        .as("an admitted user sees the task although it excludes them")
        .isFalse();
    final var ofPetra = facts(petra, null, null, null);
    assertThat(ofPetra.somebodyLosesSightBy(facts(petra, null, List.of(martin), null)))
        .as("martin could not see the task before")
        .isFalse();
    assertThat(ofPetra.somebodyLosesSightBy(facts(petra, null, List.of(petra), null))).isTrue();

  }

  private static TaskFacts facts(
      final io.vanillabp.cockpit.users.model.Person assignee,
      final List<Group> groups,
      final List<io.vanillabp.cockpit.users.model.Person> excluded,
      final List<io.vanillabp.cockpit.users.model.Person> admitted) {

    return new TaskFacts(TASK, assignee, null, groups, excluded, admitted, false, "module", null);

  }

  private UpdateEmitter opened(
      final Person person) {

    final var stream = UpdateStreamFixtures.streamOf(streams, streams.subscribe(person, Optional.empty()));
    streams.filterCollectedChanges();
    stream.consumeEvents();
    return stream;

  }

  private void changed(
      final boolean somebodyLosesTheSight) {

    final var event = new GuiEvent("UserTask", TASK, new UserTaskEvent().name("UserTask").id(TASK));
    when(audience.namingItsInitiator(any(), any())).thenAnswer(question -> question.getArgument(0));
    streams.collectChange(somebodyLosesTheSight ? event.withSomebodyLosingSight() : event);
    streams.filterCollectedChanges();

  }

}
