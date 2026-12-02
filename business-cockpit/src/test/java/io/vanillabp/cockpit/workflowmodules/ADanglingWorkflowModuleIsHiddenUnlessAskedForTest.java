package io.vanillabp.cockpit.workflowmodules;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.mongodb.MongoDBContainer;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import io.vanillabp.cockpit.workflowmodules.model.WorkflowModule;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A workflow module which names no group is dangling. Every view hides it, unless the view asks
 * for it with {@code includeDanglingWorkflowModules}. Both the list and the request for a single
 * module are checked, because the two must agree.
 * <p>
 * The documents are written straight into MongoDB, so a module can be stored in each way a dangling
 * module may look: without the field, with an empty list and with {@code null}.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class ADanglingWorkflowModuleIsHiddenUnlessAskedForTest {

  private static final String GROUP = "LOAN_OFFICERS";

  private static final String WITH_GROUP = "with-group";

  private static final String WITH_OTHER_GROUP = "with-other-group";

  private static final String WITHOUT_FIELD = "without-field";

  private static final String WITH_EMPTY_LIST = "with-empty-list";

  private static final String WITH_NULL = "with-null";

  private static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB);

  private static MongoClient mongoClient;

  private WorkflowModuleService service;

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
  void storeTheModules() {

    final var template = new MongoTemplate(new SimpleMongoClientDatabaseFactory(mongoClient, "cockpit-"
        + UUID.randomUUID()));
    final var modules = template.getCollection(WorkflowModule.COLLECTION_NAME);
    modules.insertOne(new Document("_id", WITH_GROUP).append("accessibleToGroups", List.of(GROUP)));
    modules.insertOne(new Document("_id", WITH_OTHER_GROUP).append("accessibleToGroups", List.of("CLERKS")));
    modules.insertOne(new Document("_id", WITHOUT_FIELD));
    modules.insertOne(new Document("_id", WITH_EMPTY_LIST).append("accessibleToGroups", List.of()));
    modules.insertOne(new Document("_id", WITH_NULL).append("accessibleToGroups", null));

    service = new WorkflowModuleService();
    ReflectionTestUtils.setField(service, "mongoTemplate", template);

  }

  private List<String> listedFor(
      final WorkflowModuleVisibility visibility) {

    return service
        .getWorkflowModules(visibility)
        .stream()
        .map(WorkflowModule::getId)
        .toList();

  }

  private List<String> foundByIdFor(
      final WorkflowModuleVisibility visibility) {

    return List
        .of(WITH_GROUP, WITH_OTHER_GROUP, WITHOUT_FIELD, WITH_EMPTY_LIST, WITH_NULL)
        .stream()
        .filter(id -> service.getWorkflowModule(visibility, id) != null)
        .toList();

  }

  @Test
  void theGroupsOfAUserLeaveTheDanglingModulesOut() {

    final var visibility = new WorkflowModuleVisibility(List.of(GROUP));

    assertThat(listedFor(visibility)).containsExactly(WITH_GROUP);
    assertThat(foundByIdFor(visibility)).containsExactly(WITH_GROUP);

  }

  @Test
  void nullForIncludingTheDanglingModulesCountsAsFalse() {

    final var visibility = new WorkflowModuleVisibility(List.of(GROUP), null);

    assertThat(listedFor(visibility)).containsExactly(WITH_GROUP);
    assertThat(foundByIdFor(visibility)).containsExactly(WITH_GROUP);

  }

  @Test
  void falseForIncludingTheDanglingModulesLeavesThemOut() {

    final var visibility = new WorkflowModuleVisibility(List.of(GROUP), Boolean.FALSE);

    assertThat(listedFor(visibility)).containsExactly(WITH_GROUP);
    assertThat(foundByIdFor(visibility)).containsExactly(WITH_GROUP);

  }

  @Test
  void aViewWhichAsksForTheDanglingModulesGetsThemNextToTheModulesOfTheGroups() {

    final var visibility = new WorkflowModuleVisibility(List.of(GROUP), Boolean.TRUE);

    assertThat(listedFor(visibility)).containsExactlyInAnyOrder(WITH_GROUP, WITHOUT_FIELD, WITH_EMPTY_LIST, WITH_NULL);
    assertThat(foundByIdFor(visibility)).containsExactlyInAnyOrder(WITH_GROUP, WITHOUT_FIELD, WITH_EMPTY_LIST,
        WITH_NULL);

  }

  @Test
  void withoutGroupsEveryModuleWhichNamesGroupsIsLetThroughButNoDanglingOne() {

    final var visibility = new WorkflowModuleVisibility(null);

    assertThat(listedFor(visibility)).containsExactlyInAnyOrder(WITH_GROUP, WITH_OTHER_GROUP);
    assertThat(foundByIdFor(visibility)).containsExactlyInAnyOrder(WITH_GROUP, WITH_OTHER_GROUP);

  }

  @Test
  void everyWorkflowModuleLetsTheDanglingModulesThroughAsWell() {

    final var visibility = WorkflowModuleVisibility.everyWorkflowModule();

    assertThat(listedFor(visibility)).containsExactlyInAnyOrder(WITH_GROUP, WITH_OTHER_GROUP, WITHOUT_FIELD,
        WITH_EMPTY_LIST, WITH_NULL);
    assertThat(foundByIdFor(visibility)).containsExactlyInAnyOrder(WITH_GROUP, WITH_OTHER_GROUP, WITHOUT_FIELD,
        WITH_EMPTY_LIST, WITH_NULL);

  }

  @Test
  void aModuleWhichDoesNotExistIsNotFoundEvenWhenEveryModuleIsLetThrough() {

    assertThat(service.getWorkflowModule(WorkflowModuleVisibility.everyWorkflowModule(), "unknown")).isNull();

  }

}
