package io.vanillabp.cockpit.notification.poller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.convert.DefaultDbRefResolver;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.testcontainers.mongodb.MongoDBContainer;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import io.vanillabp.cockpit.config.MongoDbConfiguration;
import io.vanillabp.cockpit.notification.NotificationService;
import io.vanillabp.cockpit.notification.NotificationType;
import io.vanillabp.cockpit.notification.model.NotificationConfiguration;
import io.vanillabp.cockpit.notification.model.NotificationOutboxEntry;
import io.vanillabp.cockpit.notification.model.NotificationOutboxRepository;
import io.vanillabp.cockpit.support.security.usercontext.UserDetailsImpl;
import io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.tasklist.model.UserTaskEndReason;
import io.vanillabp.cockpit.tasklist.model.UserTaskRepository;
import io.vanillabp.cockpit.users.model.Group;
import io.vanillabp.cockpit.users.model.Person;
import io.vanillabp.cockpit.users.model.User;
import io.vanillabp.cockpit.workflowmodules.GroupHierarchyService;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.cockpit.usertask.NotificationDelivery;

/**
 * A notification waits in the outbox until the next cycle sends it. In between the task can
 * change, and so can the recipient. Right before it sends, the poller checks each waiting
 * notification against the task and the recipient as they are now. One which no longer fits is
 * dropped: it is not sent, and it is marked as sent, so it is not retried either.
 * <p>
 * Each test puts a notification into the outbox the way the planning does, changes the task or the
 * recipient, and then lets the poller send. It runs against a real MongoDB, because the poller asks
 * MongoDB for the recipients and the task.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class AQueuedNotificationIsCheckedAgainBeforeItIsSentTest {

  private static final String EMAIL = "email";

  private static final String ALICE = "alice";

  private static final String ACCOUNTING = "accounting";

  private static final MongoDBContainer MONGODB = new MongoDBContainer(ContainerImages.MONGODB);

  private static MongoClient mongoClient;

  private MongoTemplate mongoTemplate;

  private NotificationOutboxRepository outbox;

  private NotificationPoller poller;

  /** The users the user directory knows. A test removes a user to make them leave. */
  private final Set<String> knownToTheDirectory = new java.util.HashSet<>();

  /** Who got a mail, one list of recipients per call of the medium. */
  private final List<Collection<String>> mailed = new ArrayList<>();

  private OffsetDateTime now;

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
  void aliceSwitchedMailsOnAndIsInAccounting() {

    final var factory = new SimpleMongoClientDatabaseFactory(mongoClient, "cockpit-"
        + UUID.randomUUID());
    final var conversions = new MongoDbConfiguration().customConversions();
    final var mappingContext = new MongoMappingContext();
    mappingContext.setSimpleTypeHolder(conversions.getSimpleTypeHolder());
    mappingContext.afterPropertiesSet();
    final var converter = new MappingMongoConverter(new DefaultDbRefResolver(factory), mappingContext);
    converter.setCustomConversions(conversions);
    converter.afterPropertiesSet();
    mongoTemplate = new MongoTemplate(factory, converter);

    final var repositories = new MongoRepositoryFactory(mongoTemplate);
    outbox = repositories.getRepository(NotificationOutboxRepository.class);
    now = OffsetDateTime.now().truncatedTo(ChronoUnit.MILLIS);

    switchMails(true);
    knownToTheDirectory.add(ALICE);
    final var directory = mock(UserDirectoryService.class);
    when(directory.getUser(any())).thenAnswer(invocation -> {
      final String userId = invocation.getArgument(0);
      return knownToTheDirectory.contains(userId)
          ? Optional.of(new UserDetailsImpl(userId, null, null, null, List.of(ACCOUNTING)))
          : Optional.empty();
    });

    final var email = mock(NotificationService.class);
    when(email.getType()).thenReturn(EMAIL);
    doAnswer(invocation -> mailed.add(List.copyOf(invocation.<Collection<String>>getArgument(0))))
        .when(email)
        .sendNotification(anyList(), any());

    poller = new NotificationPoller(
        mongoTemplate, repositories
            .getRepository(UserTaskRepository.class), outbox, List
                .of(email), directory, new GroupHierarchyService(), 3, Duration.ofHours(48), Duration.ofDays(90));

  }

  private void switchMails(
      final boolean on) {

    final var user = Optional.ofNullable(mongoTemplate.findById(ALICE, User.class)).orElseGet(User::new);
    user.setId(ALICE);
    user.setLastLoggedIn(OffsetDateTime.now().minusDays(1));
    user.setNotificationConfiguration(new NotificationConfiguration(Map.of(EMAIL, on), Map.of()));
    mongoTemplate.save(user);

  }

  /** A task for the group of Alice, which she sees in her task list. */
  private UserTask taskForAccounting() {

    final var task = new UserTask();
    task.setId("task-1");
    task.setWorkflowModuleId("module");
    task.setBpmnProcessId("process");
    task.setCreatedAt(now.minusMinutes(2));
    task.setReportedAt(now.minusMinutes(2));
    task.setUpdatedAt(now.minusMinutes(2));
    task.setCandidateGroups(List.of(group(ACCOUNTING)));
    return task;

  }

  private void queued(
      final NotificationType notificationType) {

    final var entry = new NotificationOutboxEntry();
    entry.setUserTaskId("task-1");
    entry.setNotificationType(notificationType);
    entry.setMedium(EMAIL);
    entry.setRecipientUserId(ALICE);
    entry.setCreatedAt(now.minusMinutes(1));
    outbox.insert(entry);

  }

  private void assertDropped() {

    assertThat(mailed).isEmpty();
    assertThat(outbox.findAll())
        .as("a dropped notification is marked as sent, so it is not retried")
        .allSatisfy(entry -> assertThat(entry.getSentAt()).isNotNull());

  }

  @Test
  void aNotificationWhichStillFitsIsSent() {

    mongoTemplate.save(taskForAccounting());
    queued(NotificationType.CREATED);

    poller.drainOutbox(now);

    assertThat(mailed).containsExactly(List.of(ALICE));

  }

  @Test
  void aTaskTheRecipientNoLongerSeesIsNotMailed() {

    final var task = taskForAccounting();
    queued(NotificationType.CREATED);
    task.setCandidateGroups(List.of(group("sales")));
    mongoTemplate.save(task);

    poller.drainOutbox(now);

    assertDropped();

  }

  @Test
  void aRecipientWhoLeftIsNotMailed() {

    mongoTemplate.save(taskForAccounting());
    queued(NotificationType.CREATED);
    knownToTheDirectory.remove(ALICE);

    poller.drainOutbox(now);

    assertDropped();

  }

  @Test
  void aRecipientWhoSwitchedTheMediumOffIsNotMailed() {

    mongoTemplate.save(taskForAccounting());
    queued(NotificationType.CREATED);
    switchMails(false);

    poller.drainOutbox(now);

    assertDropped();

  }

  @Test
  void aTaskWhichNowSuppressesNotificationsIsNotMailed() {

    final var task = taskForAccounting();
    task.setNotificationDelivery(NotificationDelivery.SUPPRESS);
    mongoTemplate.save(task);
    queued(NotificationType.CREATED);

    poller.drainOutbox(now);

    assertDropped();

  }

  @Test
  void aNewTaskWhichEndedInTheMeantimeIsNotMailed() {

    final var task = taskForAccounting();
    task.setEndedAt(now.minusSeconds(10));
    task.setEndReason(UserTaskEndReason.CANCELLED);
    mongoTemplate.save(task);
    queued(NotificationType.CREATED);

    poller.drainOutbox(now);

    assertDropped();

  }

  @Test
  void aCandidateWhoIsNoLongerOneIsNotMailed() {

    final var task = taskForAccounting();
    task.setCandidateGroups(null);
    task.setCandidateUsers(List.of(person("bob")));
    mongoTemplate.save(task);
    queued(NotificationType.CANDIDATE_USER);

    poller.drainOutbox(now);

    assertDropped();

  }

  @Test
  void aCandidateWhoIsStillOneIsMailed() {

    final var task = taskForAccounting();
    task.setCandidateUsers(List.of(person(ALICE)));
    mongoTemplate.save(task);
    queued(NotificationType.CANDIDATE_USER);

    poller.drainOutbox(now);

    assertThat(mailed).containsExactly(List.of(ALICE));

  }

  private static Group group(
      final String id) {

    final var group = new Group();
    group.setId(id);
    return group;

  }

  private static Person person(
      final String id) {

    final var person = new Person();
    person.setId(id);
    return person;

  }

}
