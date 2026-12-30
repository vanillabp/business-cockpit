package io.vanillabp.cockpit.history;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.convert.DefaultDbRefResolver;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.mongodb.MongoDBContainer;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import io.vanillabp.cockpit.config.CockpitMongoTemplate;
import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.history.model.changesets.V000001;
import io.vanillabp.cockpit.mongo.converters.BigDecimalReadConverter;
import io.vanillabp.cockpit.mongo.converters.BigDecimalWriteConverter;
import io.vanillabp.cockpit.mongo.converters.OffsetDateTimeReadConverter;
import io.vanillabp.cockpit.mongo.converters.OffsetDateTimeWriteConverter;
import io.vanillabp.cockpit.mongo.updateinfo.UpdateInformationEventListener;
import io.vanillabp.cockpit.support.security.usercontext.UserContext;
import io.vanillabp.cockpit.tasklist.UserTaskService;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.tasklist.model.UserTaskRepository;
import io.vanillabp.cockpit.users.model.Group;
import io.vanillabp.cockpit.users.model.Person;
import io.vanillabp.cockpit.workflowlist.WorkflowVisibility;
import io.vanillabp.cockpit.workflowlist.WorkflowlistService;
import io.vanillabp.cockpit.workflowlist.model.Workflow;
import io.vanillabp.cockpit.workflowlist.model.WorkflowRepository;
import io.vanillabp.integration.test.utils.ContainerImages;

/**
 * The real services on a real MongoDB with a replica set, wired the way the cockpit wires them. The
 * collection of the history comes from its changeset. Each test has a database of its own.
 */
abstract class HistoryTestBase {

  static final OffsetDateTime STARTED_AT = OffsetDateTime.parse("2026-12-01T08:00:00Z");

  static final String MODULE = "taxi-ride";

  static final String CASE = "ride-1";

  static final String MARTIN = "martin";

  static final String PETRA = "petra";

  static final UserTaskVisibility EVERY_TASK = UserTaskVisibility.everyUserTask();

  static final WorkflowVisibility EVERY_CASE = WorkflowVisibility.everyWorkflow();

  static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB).withReplicaSet();

  static MongoClient mongoClient;

  MongoTemplate mongoTemplate;

  UserContext userContext;

  HistoryService history;

  UserTaskService tasks;

  WorkflowlistService cases;

  @BeforeAll
  static void startMongoDb() {

    MONGODB.start();
    mongoClient = MongoClients.create(MONGODB.getConnectionString());

  }

  @AfterAll
  static void stopMongoDb() {

    if (mongoClient != null) {
      mongoClient.close();
    }
    MONGODB.stop();

  }

  @BeforeEach
  void theCockpitOnADatabaseOfItsOwn() {

    mongoTemplate = templateOf("cockpit-"
        + UUID.randomUUID());
    new V000001().createHistoryCollection(mongoTemplate);
    userContext = mock(UserContext.class);
    when(userContext.getUserLoggedIn()).thenReturn(MARTIN);
    final var updateInformation = new UpdateInformationEventListener();
    ReflectionTestUtils.setField(updateInformation, "currentUser", userContext);
    final var callbacks = new StaticApplicationContext();
    callbacks.getBeanFactory().registerSingleton("updateInformation", updateInformation);
    callbacks.refresh();
    mongoTemplate.setApplicationContext(callbacks);
    wireWith(HistoryForTests.of(mongoTemplate));

  }

  void wireWith(
      final HistoryService historyOfTheCockpit) {

    history = historyOfTheCockpit;
    final var repositories = new MongoRepositoryFactory(mongoTemplate);
    tasks = new UserTaskService();
    ReflectionTestUtils.setField(tasks, "history", history);
    ReflectionTestUtils.setField(tasks, "userTasks", repositories.getRepository(UserTaskRepository.class));
    ReflectionTestUtils.setField(tasks, "mongoTemplate", mongoTemplate);
    ReflectionTestUtils.setField(tasks, "currentUserContext", userContext);
    cases = new WorkflowlistService();
    ReflectionTestUtils.setField(cases, "history", history);
    ReflectionTestUtils.setField(cases, "workflowRepository", repositories.getRepository(WorkflowRepository.class));
    ReflectionTestUtils.setField(cases, "mongoTemplate", mongoTemplate);

  }

  private static MongoTemplate templateOf(
      final String database) {

    final var factory = new SimpleMongoClientDatabaseFactory(mongoClient, database);
    final var conversions = new MongoCustomConversions(List.of(
        new OffsetDateTimeReadConverter(),
        new OffsetDateTimeWriteConverter(),
        new BigDecimalReadConverter(),
        new BigDecimalWriteConverter()));
    final var mappingContext = new MongoMappingContext();
    mappingContext.setSimpleTypeHolder(conversions.getSimpleTypeHolder());
    mappingContext.afterPropertiesSet();
    final var converter = new MappingMongoConverter(new DefaultDbRefResolver(factory), mappingContext);
    converter.setCustomConversions(conversions);
    converter.afterPropertiesSet();
    return new CockpitMongoTemplate(factory, converter);

  }

  /** A task as an earlier version of the cockpit left it: stored, and without a history. */
  UserTask aTaskWithoutAHistory(
      final String id) {

    final var task = new UserTask();
    task.setId(id);
    task.setWorkflowModuleId(MODULE);
    task.setWorkflowId(CASE);
    task.setBpmnProcessId("ride");
    task.setTitle(Map.of("en", "Assign a driver"));
    task.setCreatedAt(STARTED_AT);
    task.setLatestEventAt(STARTED_AT);
    task.setCandidateGroups(List.of(group("dispatchers")));
    return mongoTemplate.save(task);

  }

  /** A case as an earlier version of the cockpit left it: stored, and without a history. */
  Workflow aCaseWithoutAHistory(
      final String id) {

    final var workflow = new Workflow();
    workflow.setId(id);
    workflow.setWorkflowModuleId(MODULE);
    workflow.setBpmnProcessId("ride");
    workflow.setTitle(Map.of("en", "A ride"));
    workflow.setCreatedAt(STARTED_AT);
    workflow.setLatestEventAt(STARTED_AT);
    return mongoTemplate.save(workflow);

  }

  /** The history of a task or a case, in the order it was written. */
  List<HistoryEntry> historyOf(
      final String entity,
      final String entityId) {

    return mongoTemplate.find(
        new Query(Criteria.where("entity").is(entity).and("entityId").is(entityId))
            .with(Sort.by("recordedAt", "_id")),
        HistoryEntry.class);

  }

  long numberOfEntries() {

    return mongoTemplate.count(new Query(), HistoryEntry.class);

  }

  /** From now on MongoDB refuses every entry, so the write of an entry fails. */
  void noEntryCanBeWritten() {

    mongoTemplate.getDb().runCommand(new Document("collMod", HistoryEntry.COLLECTION_NAME)
        .append("validator", new Document("neverThere", new Document("$exists", true))));

  }

  static Person person(
      final String id) {

    final var person = new Person();
    person.setId(id);
    return person;

  }

  static Group group(
      final String id) {

    final var group = new Group();
    group.setId(id);
    return group;

  }

}
