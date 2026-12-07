package io.vanillabp.cockpit.gui.api.v1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.data.domain.Page;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.convert.DefaultDbRefResolver;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.mongodb.MongoDBContainer;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import io.vanillabp.cockpit.exceptions.RestfulExceptionHandler;
import io.vanillabp.cockpit.mongo.converters.BigDecimalReadConverter;
import io.vanillabp.cockpit.mongo.converters.BigDecimalWriteConverter;
import io.vanillabp.cockpit.mongo.converters.OffsetDateTimeReadConverter;
import io.vanillabp.cockpit.mongo.converters.OffsetDateTimeWriteConverter;
import io.vanillabp.cockpit.support.security.usercontext.UserContext;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.tasklist.UserTaskService;
import io.vanillabp.cockpit.tasklist.UserTaskVisibility;
import io.vanillabp.cockpit.tasklist.api.v1.AbstractUserTaskListGuiApiController;
import io.vanillabp.cockpit.tasklist.api.v1.TasklistGuiApiMapperImpl;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.util.SearchQuery;
import io.vanillabp.cockpit.util.kwic.KwicResult;
import io.vanillabp.cockpit.util.kwic.KwicService;
import io.vanillabp.cockpit.workflowlist.WorkflowVisibility;
import io.vanillabp.cockpit.workflowlist.WorkflowlistService;
import io.vanillabp.cockpit.workflowlist.api.v1.AbstractWorkflowListGuiApiController;
import io.vanillabp.cockpit.workflowlist.api.v1.WorkflowListGuiApiMapperImpl;
import io.vanillabp.cockpit.workflowlist.model.Workflow;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Filters on different paths are joined with AND. Filters on the same path are joined with OR,
 * and so are filters without a path. This holds for the list, its update, its count and the
 * suggestions, for user tasks and for workflows alike.
 * <p>
 * A query of Spring Data refuses a second condition with the same key. When each filter was added
 * on its own, two filters on one path ended in that refusal, and the request was answered with
 * 500.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TwoFiltersOnOnePathTest {

  private static final OffsetDateTime CREATED_AT = OffsetDateTime.parse("2026-12-01T08:00:00Z");

  private static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB);

  private static MongoClient mongoClient;

  private static MongoTemplate mongoTemplate;

  private static UserTaskService userTaskService;

  private static WorkflowlistService workflowlistService;

  private static MockMvc client;

  static class UserTaskList extends AbstractUserTaskListGuiApiController {

    @Override
    protected UserTaskVisibility userTasksVisibleTo(
        final UserDetails currentUser) {
      return UserTaskVisibility.everyUserTask();
    }

  }

  static class WorkflowList extends AbstractWorkflowListGuiApiController {

    @Override
    protected WorkflowVisibility workflowsVisibleTo(
        final UserDetails currentUser) {
      return WorkflowVisibility.everyWorkflow();
    }

  }

  @BeforeAll
  static void startMongoDbWithTasksAndWorkflows() {

    MONGODB.start();
    mongoClient = MongoClients.create(MONGODB.getConnectionString());
    mongoTemplate = cockpitLikeTemplate();

    mongoTemplate.save(aTask("anna", "Anna", "Lisbon"));
    mongoTemplate.save(aTask("bert", "Bert", "Porto"));
    mongoTemplate.save(aTask("carl", "Carl", "Lisbon"));
    mongoTemplate.save(aWorkflow("anna", "Anna", "Lisbon"));
    mongoTemplate.save(aWorkflow("bert", "Bert", "Porto"));
    mongoTemplate.save(aWorkflow("carl", "Carl", "Lisbon"));

    final var environment = new MockEnvironment();
    final var kwicService = new KwicService(mongoTemplate);

    userTaskService = new UserTaskService();
    ReflectionTestUtils.setField(userTaskService, "mongoTemplate", mongoTemplate);
    ReflectionTestUtils.setField(userTaskService, "kwicService", kwicService);
    ReflectionTestUtils.setField(userTaskService, "environment", environment);
    ReflectionTestUtils.invokeMethod(userTaskService, "initializeTrackingOfIndexes");

    workflowlistService = new WorkflowlistService();
    ReflectionTestUtils.setField(workflowlistService, "mongoTemplate", mongoTemplate);
    ReflectionTestUtils.setField(workflowlistService, "kwicService", kwicService);
    ReflectionTestUtils.setField(workflowlistService, "environment", environment);
    ReflectionTestUtils.invokeMethod(workflowlistService, "initializeTrackingOfIndexes");

    client = MockMvcBuilders
        .standaloneSetup(userTaskList(), workflowList())
        .setControllerAdvice(new RestfulExceptionHandler())
        .build();

  }

  @AfterAll
  static void stopMongoDb() {

    if (mongoClient != null) {
      mongoClient.close();
    }
    MONGODB.stop();

  }

  /**
   * The controllers with the real services. Only the answer is not mapped, because the tests read
   * the rows from the services.
   */
  private static UserTaskList userTaskList() {

    final var userContext = mock(UserContext.class);
    when(userContext.getUserLoggedInDetails()).thenReturn(mock(UserDetails.class));
    final var mapper = spy(new TasklistGuiApiMapperImpl());
    doReturn(new UserTasks()).when(mapper).toApi(any(Page.class), any(OffsetDateTime.class), any());

    final var controller = new UserTaskList();
    ReflectionTestUtils.setField(controller, "userContext", userContext);
    ReflectionTestUtils.setField(controller, "userTaskService", userTaskService);
    ReflectionTestUtils.setField(controller, "updateStreams", mock(UpdateStreams.class));
    ReflectionTestUtils.setField(controller, "mapper", mapper);
    return controller;

  }

  private static WorkflowList workflowList() {

    final var userContext = mock(UserContext.class);
    when(userContext.getUserLoggedInDetails()).thenReturn(mock(UserDetails.class));
    final var mapper = spy(new WorkflowListGuiApiMapperImpl());
    doReturn(new Workflows()).when(mapper).toApi(any(Page.class), any(OffsetDateTime.class), any());

    final var controller = new WorkflowList();
    ReflectionTestUtils.setField(controller, "userContext", userContext);
    ReflectionTestUtils.setField(controller, "workflowlistService", workflowlistService);
    ReflectionTestUtils.setField(controller, "updateStreams", mock(UpdateStreams.class));
    ReflectionTestUtils.setField(controller, "mapper", mapper);
    return controller;

  }

  /** A template with the converters of {@code MongoDbConfiguration}, in a database of its own. */
  private static MongoTemplate cockpitLikeTemplate() {

    final var factory = new SimpleMongoClientDatabaseFactory(mongoClient, "cockpit-"
        + UUID.randomUUID());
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
    return new MongoTemplate(factory, converter);

  }

  /** An open task. Its business data hold the name and the city, and so does its full text. */
  private static UserTask aTask(
      final String id,
      final String name,
      final String city) {

    final var task = new UserTask();
    task.setId(id);
    task.setCreatedAt(CREATED_AT);
    task.setWorkflowModuleId("taxi-ride");
    task.setBpmnProcessId("ride");
    task.setTitle(Map.of("en", "Assign a driver"));
    task.setDetails(Map.of("name", name, "city", city));
    task.setDetailsFulltextSearch(name
        + " "
        + city);
    return task;

  }

  /** A workflow in progress, with the same business data as {@link #aTask}. */
  private static Workflow aWorkflow(
      final String id,
      final String name,
      final String city) {

    final var workflow = new Workflow();
    workflow.setId(id);
    workflow.setCreatedAt(CREATED_AT);
    workflow.setWorkflowModuleId("taxi-ride");
    workflow.setBpmnProcessId("ride");
    workflow.setTitle(Map.of("en", "Ride"));
    workflow.setDetails(Map.of("name", name, "city", city));
    workflow.setDetailsFulltextSearch(name
        + " "
        + city);
    return workflow;

  }

  private static int send(
      final String uri,
      final String body) throws Exception {

    return client
        .perform(post(uri)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andReturn()
        .getResponse()
        .getStatus();

  }

  /**
   * The browser knows every entry already, so the update reads nothing more than the ids of its
   * query.
   */
  private static final List<String> ALL_IDS = List.of("anna", "bert", "carl");

  private static final List<SearchQuery> TWO_FULL_TEXT_FILTERS = List.of(
      new SearchQuery(null, "Anna", false),
      new SearchQuery(null, "Bert", false));

  private static final List<SearchQuery> TWO_FILTERS_ON_ONE_PATH = List.of(
      new SearchQuery("details.name", "Anna", false),
      new SearchQuery("details.name", "Bert", false));

  private static final List<SearchQuery> FILTERS_ON_TWO_PATHS = List.of(
      new SearchQuery("details.name", "a", true),
      new SearchQuery("details.city", "Lisbon", false));

  private static final List<SearchQuery> TWO_PATHS_WITH_TWO_FILTERS_EACH = List.of(
      new SearchQuery("details.name", "Anna", false),
      new SearchQuery("details.city", "Porto", false),
      new SearchQuery("details.name", "Carl", false),
      new SearchQuery("details.city", "Lisbon", false));

  @Test
  void twoFullTextFiltersOnTheTaskListAnswer200() throws Exception {

    assertThat(send("/usertask", """
        { "pageSize": 10,
          "searchQueries": [ { "query": "Anna" }, { "query": "Bert" } ] }
        """)).isEqualTo(HttpStatus.OK.value());

  }

  @Test
  void twoFiltersOnOnePathOnTheWorkflowListAnswer200() throws Exception {

    assertThat(send("/workflow", """
        { "pageSize": 10,
          "searchQueries": [
            { "path": "details.name", "query": "Anna" },
            { "path": "details.name", "query": "Bert" } ] }
        """)).isEqualTo(HttpStatus.OK.value());

  }

  @Test
  void twoFiltersOnOnePathFindTheTasksWhichMatchOneOfThem() {

    for (final var filters : List.of(TWO_FULL_TEXT_FILTERS, TWO_FILTERS_ON_ONE_PATH)) {
      final var page = userTaskService.getUserTasks(
          UserTaskVisibility.everyUserTask(), 0, 10, null, null, filters, null, true,
          UserTaskService.RetrieveItemsMode.OpenTasksWithFollowUp);
      assertThat(page.getContent()).extracting(UserTask::getId).containsExactlyInAnyOrder("anna", "bert");
      assertThat(page.getTotalElements()).isEqualTo(2);
      assertThat(userTaskService.countUserTasks(UserTaskVisibility.everyUserTask(), null, null, filters,
          UserTaskService.RetrieveItemsMode.OpenTasksWithFollowUp)).isEqualTo(2);
      final var update = userTaskService.getUserTasksUpdated(UserTaskVisibility.everyUserTask(), 10, ALL_IDS,
          null, null, filters, null, true, UserTaskService.RetrieveItemsMode.OpenTasksWithFollowUp);
      assertThat(update.getContent()).extracting(UserTask::getId).containsExactlyInAnyOrder("anna", "bert");
      assertThat(update.getTotalElements()).isEqualTo(2);
    }

  }

  @Test
  void twoFiltersOnOnePathFindTheWorkflowsWhichMatchOneOfThem() {

    for (final var filters : List.of(TWO_FULL_TEXT_FILTERS, TWO_FILTERS_ON_ONE_PATH)) {
      final var page = workflowlistService.getWorkflows(
          0, 10, null, WorkflowVisibility.everyWorkflow(), null, null, filters, null, true,
          WorkflowlistService.RetrieveItemsMode.InProgress);
      assertThat(page.getContent()).extracting(Workflow::getId).containsExactlyInAnyOrder("anna", "bert");
      assertThat(page.getTotalElements()).isEqualTo(2);
      assertThat(workflowlistService.countWorkflows(null, WorkflowVisibility.everyWorkflow(), null, null, filters,
          WorkflowlistService.RetrieveItemsMode.InProgress)).isEqualTo(2);
      final var update = workflowlistService.getWorkflowsUpdated(WorkflowVisibility.everyWorkflow(), 10, ALL_IDS,
          OffsetDateTime.now(), null, null, filters, null, true, WorkflowlistService.RetrieveItemsMode.InProgress);
      assertThat(update.getContent()).extracting(Workflow::getId).containsExactlyInAnyOrder("anna", "bert");
      assertThat(update.getTotalElements()).isEqualTo(2);
    }

  }

  @Test
  void filtersOnTwoPathsFindTheEntriesWhichMatchBoth() {

    final var tasks = userTaskService.getUserTasks(
        UserTaskVisibility.everyUserTask(), 0, 10, null, null, FILTERS_ON_TWO_PATHS, null, true,
        UserTaskService.RetrieveItemsMode.OpenTasksWithFollowUp);
    assertThat(tasks.getContent()).extracting(UserTask::getId).containsExactlyInAnyOrder("anna", "carl");
    assertThat(tasks.getTotalElements()).isEqualTo(2);

    final var workflows = workflowlistService.getWorkflows(
        0, 10, null, WorkflowVisibility.everyWorkflow(), null, null, FILTERS_ON_TWO_PATHS, null, true,
        WorkflowlistService.RetrieveItemsMode.InProgress);
    assertThat(workflows.getContent()).extracting(Workflow::getId).containsExactlyInAnyOrder("anna", "carl");
    assertThat(workflows.getTotalElements()).isEqualTo(2);

  }

  /**
   * Anna lives in Lisbon and Carl too, so "Anna or Carl" and "Porto or Lisbon" leave both. Bert
   * lives in Porto, but his name is neither.
   */
  @Test
  void twoPathsWithTwoFiltersEachJoinTheGroupsWithAnd() {

    final var tasks = userTaskService.getUserTasks(
        UserTaskVisibility.everyUserTask(), 0, 10, null, null, TWO_PATHS_WITH_TWO_FILTERS_EACH, null, true,
        UserTaskService.RetrieveItemsMode.OpenTasksWithFollowUp);
    assertThat(tasks.getContent()).extracting(UserTask::getId).containsExactlyInAnyOrder("anna", "carl");
    assertThat(tasks.getTotalElements()).isEqualTo(2);

  }

  /**
   * The suggestions take the filters the same way as the list. Before, each filter was a stage of
   * its own, so two filters on one path had to match both and nothing was suggested.
   */
  @Test
  void theSuggestionsJoinTwoFiltersOnOnePathWithOr() {

    final var forTasks = userTaskService.kwic(
        UserTaskVisibility.everyUserTask(), null, null, TWO_FILTERS_ON_ONE_PATH, "detailsFulltextSearch", "Lis");
    assertThat(forTasks).containsExactly(new KwicResult("Lisbon", 1));

    final var forWorkflows = workflowlistService.kwic(
        OffsetDateTime.now(), WorkflowVisibility.everyWorkflow(), null, TWO_FULL_TEXT_FILTERS,
        "detailsFulltextSearch", "Lis");
    assertThat(forWorkflows).containsExactly(new KwicResult("Lisbon", 1));

  }

}
