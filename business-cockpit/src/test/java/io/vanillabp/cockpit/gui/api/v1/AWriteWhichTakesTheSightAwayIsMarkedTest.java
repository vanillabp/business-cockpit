package io.vanillabp.cockpit.gui.api.v1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.awaitility.Awaitility;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.data.mapping.callback.EntityCallbacks;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.mongodb.MongoDBContainer;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.model.changestream.ChangeStreamDocument;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;

import io.vanillabp.cockpit.history.HistoryForTests;
import io.vanillabp.cockpit.mongo.changestreams.LostSight;
import io.vanillabp.cockpit.mongo.changestreams.LostSightCallbacks;
import io.vanillabp.cockpit.support.security.usercontext.UserContext;
import io.vanillabp.cockpit.tasklist.UserTaskService;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.tasklist.model.UserTaskEndReason;
import io.vanillabp.cockpit.tasklist.model.UserTaskRepository;
import io.vanillabp.cockpit.users.model.Group;
import io.vanillabp.cockpit.users.model.Person;
import io.vanillabp.cockpit.workflowlist.WorkflowVisibility;
import io.vanillabp.cockpit.workflowlist.WorkflowlistService;
import io.vanillabp.cockpit.workflowlist.model.Workflow;
import io.vanillabp.cockpit.workflowlist.model.WorkflowEndReason;
import io.vanillabp.cockpit.workflowlist.model.WorkflowRepository;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A write by which somebody loses the sight of a user task or a case carries a mark in its change
 * event, and no other write does. The writes are made by the real services on a real MongoDB, and
 * the change events are the ones MongoDB sends.
 *
 * <p>Azure Cosmos DB for MongoDB sends neither the operation nor what an update changed, but the
 * whole document as it is afterwards. So each write is looked at a second time in that form. There
 * a mark which stays in the document would look like a new one with every later change.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class AWriteWhichTakesTheSightAwayIsMarkedTest {

  private static final OffsetDateTime START = OffsetDateTime.parse("2026-11-16T08:00:00Z");

  private static final UserTaskVisibility EVERY_TASK = UserTaskVisibility.everyUserTask();

  private static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB).withReplicaSet();

  private static final List<String> commands = java.util.Collections.synchronizedList(new ArrayList<>());

  private static MongoClient mongoClient;

  private MongoTemplate mongoTemplate;

  private UserTaskService tasks;

  private WorkflowlistService cases;

  @BeforeAll
  static void startMongoDb() {

    MONGODB.start();
    mongoClient = MongoClients.create(MongoClientSettings
        .builder()
        .applyConnectionString(new ConnectionString(MONGODB.getConnectionString()))
        .addCommandListener(new CommandListener() {
          @Override
          public void commandStarted(
              final CommandStartedEvent event) {
            commands.add(event.getCommandName());
          }
        })
        .build());

  }

  @AfterAll
  static void stopMongoDb() {

    if (mongoClient != null) {
      mongoClient.close();
    }
    MONGODB.stop();

  }

  @BeforeEach
  void theServicesAsTheyAreWired() {

    wireTheServices(EntityCallbacks.create(new LostSightCallbacks()));

  }

  private void wireTheServices(
      final EntityCallbacks callbacks) {

    mongoTemplate = UpdateStreamFixtures.cockpitLikeTemplate(mongoClient);
    mongoTemplate.setEntityCallbacks(callbacks);
    final var repositories = new MongoRepositoryFactory(mongoTemplate);
    tasks = new UserTaskService();
    ReflectionTestUtils.setField(tasks, "history", HistoryForTests.of(mongoTemplate));
    ReflectionTestUtils.setField(tasks, "userTasks", repositories.getRepository(UserTaskRepository.class));
    ReflectionTestUtils.setField(tasks, "mongoTemplate", mongoTemplate);
    ReflectionTestUtils.setField(tasks, "currentUserContext", mock(UserContext.class));
    cases = new WorkflowlistService();
    ReflectionTestUtils.setField(cases, "history", HistoryForTests.of(mongoTemplate));
    ReflectionTestUtils.setField(cases, "workflowRepository", repositories.getRepository(WorkflowRepository.class));
    ReflectionTestUtils.setField(cases, "mongoTemplate", mongoTemplate);

  }

  @Test
  void creatingClaimingChangingAndEndingATaskTakesItFromNobody() {

    final var id = UUID.randomUUID().toString();
    assertThatNobodyLosesTheSightBy(() -> create(id, task -> task.setCandidateGroups(groups("sales"))), id);
    assertThatNobodyLosesTheSightBy(() -> tasks.claimTask(EVERY_TASK, id, person("martin")), id);
    assertThatNobodyLosesTheSightBy(() -> tasks.setNote(EVERY_TASK, "martin", id, "call back"), id);
    assertThatNobodyLosesTheSightBy(() -> tasks.setFollowUpDate(EVERY_TASK, id, START.plusDays(1)), id);
    assertThatNobodyLosesTheSightBy(() -> tasks.assignTask(EVERY_TASK, id, person("petra")), id);
    assertThatNobodyLosesTheSightBy(() -> tasks.reportChangedUserTask(
        id, START.plusHours(1), UserTask::new, task -> task.setTitle(Map.of("en", "Other"))), id);
    assertThatNobodyLosesTheSightBy(() -> tasks.reportEndedUserTask(
        id, START.plusHours(2), UserTaskEndReason.values()[0], null, task -> {
        }), id);

  }

  @Test
  void givingATaskBackTakesItFromItsAssignee() {

    final var one = create(task -> assignedTo(task, "martin").setCandidateGroups(groups("sales")));
    assertThatSomebodyLosesTheSightBy(() -> tasks.unclaimTask(EVERY_TASK, "martin", one, "martin"), one);

    final var another = create(task -> assignedTo(task, "martin").setCandidateGroups(groups("sales")));
    assertThatSomebodyLosesTheSightBy(
        () -> tasks.unclaimTask(EVERY_TASK, "martin", List.of(another), "martin"), another);

  }

  @Test
  void givingATaskBackTakesItFromNobodyWhoStillHasAReasonToSeeIt() {

    final var candidate = create(
        task -> assignedTo(task, "martin").setCandidateUsers(new ArrayList<>(List.of(person("martin")))));
    assertThatNobodyLosesTheSightBy(() -> tasks.unclaimTask(EVERY_TASK, "martin", candidate, "martin"), candidate);

    final var addressedToNobody = create(task -> assignedTo(task, "martin"));
    assertThatNobodyLosesTheSightBy(
        () -> tasks.unclaimTask(EVERY_TASK, "martin", addressedToNobody, "martin"), addressedToNobody);

  }

  @Test
  void claimingATaskWhichWasOpenToAllTakesItFromTheOthers() {

    final var one = create(task -> {
    });
    assertThatSomebodyLosesTheSightBy(() -> tasks.claimTask(EVERY_TASK, one, person("martin")), one);

    final var another = create(task -> {
    });
    assertThatSomebodyLosesTheSightBy(() -> tasks.claimTask(EVERY_TASK, List.of(another), person("martin")), another);

  }

  @Test
  void takingACandidateOffTakesTheTaskFromThem() {

    final Consumer<UserTask> offeredToTwo = task -> task.setCandidateUsers(
        new ArrayList<>(List.of(person("martin"), person("petra"))));
    final var one = create(offeredToTwo);
    assertThatSomebodyLosesTheSightBy(() -> tasks.unassignTask(EVERY_TASK, one, "petra"), one);

    final var another = create(offeredToTwo);
    assertThatSomebodyLosesTheSightBy(() -> tasks.unassignTask(EVERY_TASK, List.of(another), "petra"), another);

  }

  @Test
  void aReportWhichNoLongerAdmitsAUserTakesTheTaskFromThem() {

    final var id = create(task -> assignedTo(task, "martin").setAdmittedUsers(List.of(person("petra"))));

    assertThatSomebodyLosesTheSightBy(() -> tasks.reportChangedUserTask(
        id, START.plusHours(1), UserTask::new, task -> task.setAdmittedUsers(null)), id);

  }

  /** The late creation builds a new task and replaces the stored one, which was open to everybody. */
  @Test
  void aCreationAfterTheEndWhichNamesSomebodyTakesTheTaskFromTheOthers() {

    final var id = UUID.randomUUID().toString();
    tasks.reportEndedUserTask(id, START.plusHours(1), UserTaskEndReason.values()[0], null, task -> {
    });

    assertThatSomebodyLosesTheSightBy(() -> create(id, task -> assignedTo(task, "martin")), id);

    final var workflow = UUID.randomUUID().toString();
    cases.reportEndedWorkflow(workflow, START.plusHours(1), WorkflowEndReason.values()[0], null, ended -> {
    });
    assertThatSomebodyLosesTheSightBy(() -> createCase(workflow, groups("sales")), workflow, Workflow.COLLECTION_NAME);

  }

  /** The mark belongs to the write which took the sight away, and not to the ones after it. */
  @Test
  void aLaterHarmlessChangeCarriesNoMark() {

    final Consumer<UserTask> offeredToSales = task -> assignedTo(task, "martin").setCandidateGroups(groups("sales"));
    for (final var harmless : List.<Consumer<String>>of(
        id -> tasks.setNote(EVERY_TASK, "petra", id, "note"),
        id -> tasks.setNote(EVERY_TASK, "petra", List.of(id), "note"),
        id -> tasks.markAsRead(EVERY_TASK, id, "petra"),
        id -> tasks.markAsUnread(EVERY_TASK, List.of(id), "petra"),
        id -> tasks.claimTask(EVERY_TASK, id, person("petra")))) {
      // the mark of an update
      final var givenBack = create(offeredToSales);
      tasks.unclaimTask(EVERY_TASK, "martin", givenBack, "martin");
      assertThatNobodyLosesTheSightBy(() -> harmless.accept(givenBack), givenBack);
      // the mark of a save
      final var takenOff = create(task -> task.setCandidateUsers(
          new ArrayList<>(List.of(person("martin"), person("paul")))));
      tasks.unassignTask(EVERY_TASK, takenOff, "paul");
      assertThatNobodyLosesTheSightBy(() -> harmless.accept(takenOff), takenOff);
    }

    final var workflow = createCase(UUID.randomUUID().toString(), groups("sales"));
    reportCase(workflow, 1, groups("purchasing"));
    assertThatNobodyLosesTheSightBy(
        () -> cases.setNote(WorkflowVisibility.everyWorkflow(), "petra", workflow, "note"), workflow,
        Workflow.COLLECTION_NAME);

  }

  @Test
  void anEntityWhichIsSavedTwiceWithoutAReadInBetweenIsMarkedOnce() {

    final var id = create(task -> task.setCandidateUsers(
        new ArrayList<>(List.of(person("martin"), person("petra")))));
    final var task = mongoTemplate.findById(id, UserTask.class);
    task.removeCandidatePerson("petra");

    assertThatSomebodyLosesTheSightBy(() -> mongoTemplate.save(task), id);
    assertThatNobodyLosesTheSightBy(() -> mongoTemplate.save(task), id);

  }

  @Test
  void aCaseIsMarkedWhenItIsTakenAway() {

    final var id = UUID.randomUUID().toString();
    final var collection = Workflow.COLLECTION_NAME;
    assertThatNobodyLosesTheSightBy(() -> createCase(id, null), id, collection);
    // it was open to everybody
    assertThatSomebodyLosesTheSightBy(() -> reportCase(id, 1, groups("sales")), id, collection);
    assertThatNobodyLosesTheSightBy(() -> reportCase(id, 2, groups("sales", "purchasing")), id, collection);
    assertThatSomebodyLosesTheSightBy(() -> reportCase(id, 3, groups("purchasing")), id, collection);
    assertThatNobodyLosesTheSightBy(() -> reportCase(id, 4, null), id, collection);

    cases.reportChangedWorkflow(id, START.plusHours(5), Workflow::new, workflow -> workflow.setAccessibleToUsers(
        List.of(person("martin"), person("petra"))));
    assertThatSomebodyLosesTheSightBy(() -> cases.reportChangedWorkflow(
        id, START.plusHours(6), Workflow::new, workflow -> workflow.setAccessibleToUsers(List.of(person("petra")))),
        id, collection);
    assertThatNobodyLosesTheSightBy(() -> cases.reportEndedWorkflow(
        id, START.plusHours(7), WorkflowEndReason.values()[0], null, workflow -> {
        }), id, collection);

  }

  /** The commands which reach MongoDB are the same with the mark and without it. */
  @Test
  void theMarkCostsNeitherAReadNorAWrite() {

    final var withTheMark = commandsOfEveryKindOfChange();
    wireTheServices(EntityCallbacks.create());
    final var withoutTheMark = commandsOfEveryKindOfChange();

    assertThat(withTheMark)
        .isEqualTo(withoutTheMark)
        // a report reads the task once and writes it once, together with its entry in the history
        .startsWith(
            "find", "insert", "insert", "commitTransaction",
            "find", "update", "insert", "commitTransaction");

  }

  private List<String> commandsOfEveryKindOfChange() {

    final var one = UUID.randomUUID().toString();
    final var another = create(task -> assignedTo(task, "martin").setCandidateGroups(groups("sales")));
    commands.clear();
    create(one, task -> task.setCandidateUsers(new ArrayList<>(List.of(person("martin"), person("petra")))));
    tasks.reportChangedUserTask(one, START.plusHours(1), UserTask::new, task -> task.setTitle(Map.of("en", "x")));
    tasks.unassignTask(EVERY_TASK, List.of(one), "petra");
    tasks.unclaimTask(EVERY_TASK, "martin", another, "martin");
    final var workflow = createCase(UUID.randomUUID().toString(), groups("sales"));
    reportCase(workflow, 1, groups("purchasing"));
    return List.copyOf(commands);

  }

  private void assertThatSomebodyLosesTheSightBy(
      final Runnable write,
      final String id) {

    assertThatSomebodyLosesTheSightBy(write, id, UserTask.COLLECTION_NAME);

  }

  private void assertThatSomebodyLosesTheSightBy(
      final Runnable write,
      final String id,
      final String collection) {

    final var event = eventOf(write, collection);
    assertThat(LostSight.isMarkedIn(event)).as("the event %s", event).isTrue();
    assertThat(LostSight.isMarkedIn(asCosmosDbSendsIt(id, collection))).as("on Azure Cosmos DB").isTrue();

  }

  private void assertThatNobodyLosesTheSightBy(
      final Runnable write,
      final String id) {

    assertThatNobodyLosesTheSightBy(write, id, UserTask.COLLECTION_NAME);

  }

  private void assertThatNobodyLosesTheSightBy(
      final Runnable write,
      final String id,
      final String collection) {

    final var event = eventOf(write, collection);
    assertThat(LostSight.isMarkedIn(event)).as("the event %s", event).isFalse();
    assertThat(LostSight.isMarkedIn(asCosmosDbSendsIt(id, collection))).as("on Azure Cosmos DB").isFalse();

  }

  private ChangeStreamDocument<Document> eventOf(
      final Runnable write,
      final String collection) {

    if (!mongoTemplate.collectionExists(collection)) {
      mongoTemplate.createCollection(collection);
    }
    try (var events = mongoTemplate.getCollection(collection).watch().cursor()) {
      write.run();
      return Awaitility
          .await()
          .atMost(Duration.ofSeconds(30))
          .pollDelay(Duration.ZERO)
          .until(events::tryNext, java.util.Objects::nonNull);
    }

  }

  /** No operation and no description of an update, only the document as it is now. */
  private ChangeStreamDocument<Document> asCosmosDbSendsIt(
      final String id,
      final String collection) {

    final var document = mongoTemplate.findById(id, Document.class, collection);
    @SuppressWarnings("unchecked")
    final ChangeStreamDocument<Document> event = mock(ChangeStreamDocument.class);
    when(event.getFullDocument()).thenReturn(document);
    return event;

  }

  private String create(
      final Consumer<UserTask> whoSeesIt) {

    return create(UUID.randomUUID().toString(), whoSeesIt);

  }

  private String create(
      final String id,
      final Consumer<UserTask> whoSeesIt) {

    final var outcome = tasks.reportCreatedUserTask(id, START, () -> {
      final var task = new UserTask();
      task.setId(id);
      task.setCreatedAt(START);
      task.setWorkflowModuleId("module");
      whoSeesIt.accept(task);
      return task;
    });
    assertThat(outcome.isUpToDate()).isTrue();
    return id;

  }

  private String createCase(
      final String id,
      final List<Group> accessibleTo) {

    final var outcome = cases.reportCreatedWorkflow(id, START, () -> {
      final var workflow = new Workflow();
      workflow.setId(id);
      workflow.setCreatedAt(START);
      workflow.setAccessibleToGroups(accessibleTo);
      return workflow;
    });
    assertThat(outcome.isUpToDate()).isTrue();
    return id;

  }

  private void reportCase(
      final String id,
      final int hoursLater,
      final List<Group> accessibleTo) {

    assertThat(cases.reportChangedWorkflow(
        id, START.plusHours(hoursLater), Workflow::new, workflow -> workflow.setAccessibleToGroups(accessibleTo))
        .isUpToDate()).isTrue();

  }

  private static UserTask assignedTo(
      final UserTask task,
      final String userId) {

    task.setAssignee(person(userId));
    return task;

  }

  private static Person person(
      final String id) {

    final var person = new Person();
    person.setId(id);
    return person;

  }

  private static List<Group> groups(
      final String... ids) {

    return Stream.of(ids).map(id -> {
      final var group = new Group();
      group.setId(id);
      return group;
    }).toList();

  }

}
