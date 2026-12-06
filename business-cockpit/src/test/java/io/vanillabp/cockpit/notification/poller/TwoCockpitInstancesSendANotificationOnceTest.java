package io.vanillabp.cockpit.notification.poller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.convert.DefaultDbRefResolver;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.testcontainers.mongodb.MongoDBContainer;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import io.vanillabp.cockpit.mongo.converters.BigDecimalReadConverter;
import io.vanillabp.cockpit.mongo.converters.BigDecimalWriteConverter;
import io.vanillabp.cockpit.mongo.converters.OffsetDateTimeReadConverter;
import io.vanillabp.cockpit.mongo.converters.OffsetDateTimeWriteConverter;
import io.vanillabp.cockpit.notification.NotificationService;
import io.vanillabp.cockpit.notification.NotificationType;
import io.vanillabp.cockpit.notification.RecipientConfiguration;
import io.vanillabp.cockpit.notification.model.NotificationConfiguration;
import io.vanillabp.cockpit.notification.model.NotificationOutboxEntry;
import io.vanillabp.cockpit.notification.model.NotificationOutboxRepository;
import io.vanillabp.cockpit.support.security.usercontext.UserDetailsImpl;
import io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.tasklist.model.UserTaskRepository;
import io.vanillabp.cockpit.users.model.User;
import io.vanillabp.cockpit.workflowmodules.GroupHierarchyService;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Two cockpit instances run against the same database. The first one gives its lease back before
 * it sends, so the second one may start its cycle while the first one is still sending to a slow
 * mail server. Both read the same open entries of the outbox. Each entry is still sent once,
 * because an instance claims an entry before it sends it.
 * <p>
 * The test runs against a real MongoDB, because the claim depends on MongoDB changing one
 * document for one caller only.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class TwoCockpitInstancesSendANotificationOnceTest {

  private static final String EMAIL = "email";

  private static final List<String> TASKS = List.of("task-1", "task-2", "task-3");

  private static final List<String> RECIPIENTS = List.of("alice", "bea");

  private static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB);

  private static MongoClient mongoClient;

  private MongoTemplate mongoTemplate;

  private NotificationOutboxRepository outbox;

  private UserTaskRepository userTasks;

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

  /** A template with the converters of the cockpit, in a database of its own. */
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

  /** Three tasks, each with an open notification for two users, planned in an earlier cycle. */
  @BeforeEach
  void openNotificationsInTheOutbox() {

    mongoTemplate = cockpitLikeTemplate();
    final var repositories = new MongoRepositoryFactory(mongoTemplate);
    outbox = repositories.getRepository(NotificationOutboxRepository.class);
    userTasks = repositories.getRepository(UserTaskRepository.class);
    final var earlier = OffsetDateTime.now().minusHours(1).truncatedTo(ChronoUnit.MILLIS);

    // the poller checks each notification again before it sends it, so the recipients have to
    // be users who switched mails on
    for (final var recipient : RECIPIENTS) {
      final var user = new User();
      user.setId(recipient);
      user.setLastLoggedIn(OffsetDateTime.now().minusDays(1));
      user.setNotificationConfiguration(new NotificationConfiguration(Map.of(EMAIL, true), Map.of()));
      mongoTemplate.save(user);
    }

    for (final var taskId : TASKS) {
      final var task = new UserTask();
      task.setId(taskId);
      task.setWorkflowModuleId("module");
      task.setBpmnProcessId("process");
      task.setCreatedAt(earlier);
      task.setReportedAt(earlier);
      task.setUpdatedAt(earlier);
      mongoTemplate.save(task);
      for (final var recipient : RECIPIENTS) {
        final var entry = new NotificationOutboxEntry();
        entry.setUserTaskId(taskId);
        entry.setNotificationType(NotificationType.CREATED);
        entry.setMedium(EMAIL);
        entry.setRecipientUserId(recipient);
        entry.setCreatedAt(earlier);
        outbox.insert(entry);
      }
    }

  }

  @Test
  void eachMailIsSentOnce() throws Exception {

    final var medium = new SlowMedium();
    final var first = poller(medium);
    final var second = poller(medium);

    final var firstCycle = CompletableFuture.runAsync(first::runCycle);
    assertThat(medium.firstSendStarted.await(30, TimeUnit.SECONDS))
        .as("the first instance started to send")
        .isTrue();
    // the first instance gave its lease back and is still sending
    second.runCycle();
    firstCycle.get(30, TimeUnit.SECONDS);

    final var expected = TASKS
        .stream()
        .flatMap(task -> RECIPIENTS.stream().map(recipient -> task
            + " to "
            + recipient))
        .toList();
    assertThat(medium.sent).containsExactlyInAnyOrderElementsOf(expected);
    assertThat(outbox.findAll())
        .allSatisfy(entry -> {
          assertThat(entry.getSentAt()).isNotNull();
          assertThat(entry.getClaimedBy()).isNull();
        });

  }

  private NotificationPoller poller(
      final NotificationService medium) {

    final var directory = mock(UserDirectoryService.class);
    when(directory.getUser(any()))
        .thenAnswer(invocation -> Optional
            .of(new UserDetailsImpl(invocation.getArgument(0), null, null, null, List.of())));
    return new NotificationPoller(
        mongoTemplate, userTasks, outbox, List.of(medium), directory, new GroupHierarchyService(), 3, Duration
            .ofHours(48), Duration.ofDays(90));

  }

  /**
   * A medium which takes a while for each bulk, like a slow mail server. It writes down every
   * mail it sends.
   */
  private static final class SlowMedium implements NotificationService {

    final List<String> sent = Collections.synchronizedList(new java.util.ArrayList<>());

    final CountDownLatch firstSendStarted = new CountDownLatch(1);

    @Override
    public String getType() {
      return EMAIL;
    }

    @Override
    public Map<String, String> getName() {
      return Map.of("en", "Email");
    }

    @Override
    public List<RecipientConfiguration> getRecipientConfiguration(
        final String userId) {
      return List.of();
    }

    @Override
    public void saveRecipientConfiguration(
        final String userId,
        final Map<String, String> configurationValues) {
      // nothing to store
    }

    @Override
    public void sendNotification(
        final List<String> userIds,
        final UserTask userTask) {
      firstSendStarted.countDown();
      try {
        Thread.sleep(500);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      userIds.forEach(userId -> sent.add(userTask.getId()
          + " to "
          + userId));
    }

  }

}
