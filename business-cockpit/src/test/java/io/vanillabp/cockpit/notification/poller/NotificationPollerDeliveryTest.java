package io.vanillabp.cockpit.notification.poller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.convert.MongoConverter;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import io.vanillabp.cockpit.notification.NotificationDeliveryException;
import io.vanillabp.cockpit.notification.NotificationService;
import io.vanillabp.cockpit.notification.NotificationType;
import io.vanillabp.cockpit.notification.model.NotificationConfiguration;
import io.vanillabp.cockpit.notification.model.NotificationOutboxEntry;
import io.vanillabp.cockpit.notification.model.NotificationOutboxRepository;
import io.vanillabp.cockpit.support.security.usercontext.UserDetailsImpl;
import io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.tasklist.model.UserTaskRepository;
import io.vanillabp.cockpit.users.model.User;
import io.vanillabp.cockpit.workflowmodules.GroupHierarchyService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Delivery of a bulk is accounted for per recipient. A recipient who was already reached must not
 * get the notification again just because another recipient of the same bulk failed.
 */
@ExtendWith(SuppressOutputExtension.class)
class NotificationPollerDeliveryTest {

  private static final String EMAIL = "email";

  private NotificationPoller poller;
  private NotificationOutboxRepository outbox;
  private NotificationService service;
  private MongoTemplate mongoTemplate;

  /** The entries a claim hands out, in the order the poller claims them. */
  private final java.util.Deque<NotificationOutboxEntry> claimable = new java.util.ArrayDeque<>();

  @BeforeEach
  void setUp() {
    outbox = mock(NotificationOutboxRepository.class);
    service = mock(NotificationService.class);
    when(service.getType()).thenReturn(EMAIL);

    final var userTasks = mock(UserTaskRepository.class);
    final var task = new UserTask();
    task.setId("task-1");
    when(userTasks.findById(anyString())).thenReturn(java.util.Optional.of(task));
    when(outbox.saveAll(anyIterable()))
        .thenAnswer(invocation -> java.util.List
            .copyOf((java.util.Collection<NotificationOutboxEntry>) invocation.getArgument(0)));

    // the claim of an entry succeeds unless a test says that another node holds it
    mongoTemplate = mock(MongoTemplate.class);
    when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
        eq(NotificationOutboxEntry.class))).thenAnswer(invocation -> claimable.poll());

    // u1 and u2 are recipients who switched mails on. The poller checks that again before it
    // sends, so they have to be known to MongoDB and to the user directory
    final var directory = mock(UserDirectoryService.class);
    final var users = new ArrayList<Document>();
    for (final var userId : List.of("u1", "u2")) {
      users.add(new Document("_id", userId));
      when(directory.getUser(userId))
          .thenReturn(java.util.Optional.of(new UserDetailsImpl(userId, null, null, null, List.of())));
    }
    when(mongoTemplate.find(any(Query.class), eq(Document.class), eq(User.COLLECTION_NAME))).thenReturn(users);
    final var converter = mock(MongoConverter.class);
    when(mongoTemplate.getConverter()).thenReturn(converter);
    when(converter.read(eq(User.class), any(Document.class))).thenAnswer(invocation -> {
      final var user = new User();
      user.setId(invocation.<Document>getArgument(1).getString("_id"));
      user.setNotificationConfiguration(new NotificationConfiguration(Map.of(EMAIL, true), Map.of()));
      return user;
    });

    poller = new NotificationPoller(
        mongoTemplate, userTasks, outbox, List
            .of(service), directory, new GroupHierarchyService(), 120, Duration
                .ofHours(48), Duration.ofDays(90));
  }

  private NotificationOutboxEntry entry(
      final String recipient) {
    final var entry = new NotificationOutboxEntry();
    entry.setUserTaskId("task-1");
    entry.setNotificationType(NotificationType.CREATED);
    entry.setMedium(EMAIL);
    entry.setRecipientUserId(recipient);
    entry.setCreatedAt(OffsetDateTime.parse("2026-07-07T10:00:00Z"));
    return entry;
  }

  private void pending(
      final NotificationOutboxEntry... entries) {
    when(outbox.findBySentAtIsNullAndDroppedAtIsNullAndAttemptsLessThanOrderByCreatedAtAsc(120))
        .thenReturn(List.of(entries));
    claimable.addAll(List.of(entries));
  }

  /** All entries saved by the poller, keyed by recipient. */
  private Map<String, NotificationOutboxEntry> saved(
      final int expectedCalls) {
    final ArgumentCaptor<Iterable<NotificationOutboxEntry>> captor = ArgumentCaptor.forClass(Iterable.class);
    verify(outbox, org.mockito.Mockito.times(expectedCalls)).saveAll(captor.capture());
    final var result = new java.util.HashMap<String, NotificationOutboxEntry>();
    captor.getAllValues().forEach(entries -> entries.forEach(
        entry -> result.put(entry.getRecipientUserId(), entry)));
    return result;
  }

  @Test
  void oneFailedRecipient_leavesOnlyThatOnePending() {
    final var reached = entry("u1");
    final var failed = entry("u2");
    pending(reached, failed);
    doThrow(new NotificationDeliveryException(List.of("u2"), null))
        .when(service).sendNotification(any(), any());

    poller.drainOutbox(OffsetDateTime.parse("2026-07-07T10:01:00Z"));

    final var saved = saved(2);
    assertNotNull(saved.get("u1").getSentAt(), "the recipient reached is done");
    assertEquals(0, saved.get("u1").getAttempts());
    assertNull(saved.get("u2").getSentAt(), "the failed recipient stays pending");
    assertEquals(1, saved.get("u2").getAttempts());
  }

  @Test
  void aFailureWithoutRecipientInformation_keepsTheWholeBulkPending() {
    final var first = entry("u1");
    final var second = entry("u2");
    pending(first, second);
    doThrow(new IllegalStateException("smtp down"))
        .when(service).sendNotification(any(), any());

    poller.drainOutbox(OffsetDateTime.parse("2026-07-07T10:01:00Z"));

    final var saved = saved(1);
    assertNull(saved.get("u1").getSentAt());
    assertNull(saved.get("u2").getSentAt());
    assertEquals(1, saved.get("u1").getAttempts());
    assertEquals(1, saved.get("u2").getAttempts());
  }

  /**
   * Another node read the same entry and claimed it first. This node leaves it alone, so the
   * recipient gets one mail and not two.
   */
  @Test
  void anEntryAnotherNodeClaimed_isNotSent() {
    pending(entry("u1"));
    claimable.clear(); // the claim finds the entry taken

    poller.drainOutbox(OffsetDateTime.parse("2026-07-07T10:01:00Z"));

    verify(service, never()).sendNotification(any(), any());
    verify(outbox, never()).saveAll(anyIterable());
  }

  @Test
  void aSentEntry_givesItsClaimBack() {
    final var claimed = entry("u1");
    claimed.setClaimedBy("this node");
    claimed.setClaimedUntil(OffsetDateTime.parse("2026-07-07T10:11:00Z"));
    pending(claimed);

    poller.drainOutbox(OffsetDateTime.parse("2026-07-07T10:01:00Z"));

    final var saved = saved(1);
    assertNull(saved.get("u1").getClaimedBy());
    assertNull(saved.get("u1").getClaimedUntil());
  }

  @Test
  void successfulDelivery_marksEveryEntrySent() {
    pending(entry("u1"), entry("u2"));

    poller.drainOutbox(OffsetDateTime.parse("2026-07-07T10:01:00Z"));

    final var saved = saved(1);
    assertNotNull(saved.get("u1").getSentAt());
    assertNotNull(saved.get("u2").getSentAt());
    assertEquals(new ArrayList<>(List.of(0, 0)),
        new ArrayList<>(List.of(saved.get("u1").getAttempts(), saved.get("u2").getAttempts())));
  }

}
