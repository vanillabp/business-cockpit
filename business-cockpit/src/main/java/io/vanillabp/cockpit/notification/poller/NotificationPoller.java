package io.vanillabp.cockpit.notification.poller;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;

import io.vanillabp.cockpit.notification.CaseProcess;
import io.vanillabp.cockpit.notification.NotificationDeliveryException;
import io.vanillabp.cockpit.notification.NotificationService;
import io.vanillabp.cockpit.notification.model.NotificationConfiguration;
import io.vanillabp.cockpit.notification.model.NotificationOutboxEntry;
import io.vanillabp.cockpit.notification.model.NotificationOutboxRepository;
import io.vanillabp.cockpit.notification.model.NotificationPollState;
import io.vanillabp.cockpit.support.security.usercontext.UserDetails;
import io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.tasklist.model.UserTaskRepository;
import io.vanillabp.cockpit.users.model.User;
import io.vanillabp.cockpit.workflowmodules.GroupHierarchyService;

/**
 * Works out once per interval which notifications are due, and sends them.
 * <p>
 * A lease in MongoDB ({@link NotificationPollState}) makes the planning of a cycle run on one node
 * of the cluster only. The stored cursor lets the scan survive a restart. The lease is given back
 * before the sending starts, so another node may drain the outbox at the same time. Each node
 * therefore claims an entry before it sends it, and only one node gets the claim. A stored
 * {@link NotificationOutboxEntry}, with its unique index, makes the enqueue idempotent and has the
 * delivery retried until it is sent. That happens per recipient, as long as the medium says which
 * recipients it failed to reach ({@link NotificationDeliveryException}). Right before a bulk is
 * sent, each of its entries is checked again against the task and the recipient as they are then.
 * An entry which no longer fits is dropped: it keeps {@code sentAt} empty and records when and why
 * in {@code droppedAt} and {@code droppedBecause}. The poller is registered
 * only where at least one {@link NotificationService} bean exists, so an installation which does
 * not notify anybody behaves exactly as it did.
 */
public class NotificationPoller {

  private static final Logger logger = LoggerFactory.getLogger(NotificationPoller.class);

  private static final Duration LEASE_TTL = Duration.ofMinutes(5);

  /**
   * How long a node may take to send one bulk before another node may send its entries again. A
   * node which dies while it sends keeps its entries for this long. The time has to be far longer
   * than a slow mail server takes for a bulk, because a claim which runs out before the bulk is
   * sent lets a second node send it again.
   */
  private static final Duration CLAIM_TTL = Duration.ofMinutes(10);

  /** Why the entries of a task which no longer exists are dropped. */
  static final String TASK_IS_GONE = "the task no longer exists";

  /** The field of the user document the planning reads. */
  private static final String NOTIFICATION_CONFIGURATION = "notificationConfiguration";

  /** The field of the user document which says when the user last used the cockpit. */
  private static final String LAST_LOGGED_IN = "lastLoggedIn";

  private final MongoTemplate mongoTemplate;
  private final UserTaskRepository userTaskRepository;
  private final NotificationOutboxRepository outboxRepository;
  private final List<NotificationService> notificationServices;
  private final UserDirectoryService userDirectory;
  private final GroupHierarchyService groupHierarchy;
  private final int maxDeliveryAttempts;
  private final Duration cleanupSentOlderThan;
  private final Duration recipientsActiveWithin;
  private final NotificationScanner scanner = new NotificationScanner();

  private final String nodeId = UUID.randomUUID().toString();

  /**
   * Creates the poller. {@link NotificationPollerConfiguration} calls it.
   *
   * @param mongoTemplate        the template the poller takes its lease and cursor with, and
   *                             reads the users with
   * @param userTaskRepository   the user tasks, to find the ones which changed
   * @param outboxRepository     the outbox the notifications wait in until they are sent
   * @param notificationServices every medium the cockpit offers; none means the poller stays idle
   * @param userDirectory        the user directory. Only a user it knows is notified, and it
   *                             gives the authorities of a user
   * @param groupHierarchy       completes the authorities of a user with the groups they stand
   *                             for, the same way it does for a request of the browser
   * @param maxDeliveryAttempts  how often the delivery of one bulk is attempted
   * @param cleanupSentOlderThan how old a sent outbox entry has to be before it is deleted
   * @param recipientsActiveWithin only a user who used the cockpit within this time is notified
   */
  public NotificationPoller(
      final MongoTemplate mongoTemplate,
      final UserTaskRepository userTaskRepository,
      final NotificationOutboxRepository outboxRepository,
      final List<NotificationService> notificationServices,
      final UserDirectoryService userDirectory,
      final GroupHierarchyService groupHierarchy,
      final int maxDeliveryAttempts,
      final Duration cleanupSentOlderThan,
      final Duration recipientsActiveWithin) {

    this.mongoTemplate = mongoTemplate;
    this.userTaskRepository = userTaskRepository;
    this.outboxRepository = outboxRepository;
    this.notificationServices = notificationServices;
    this.userDirectory = userDirectory;
    this.groupHierarchy = groupHierarchy;
    this.maxDeliveryAttempts = maxDeliveryAttempts;
    this.cleanupSentOlderThan = cleanupSentOlderThan;
    this.recipientsActiveWithin = recipientsActiveWithin;

  }

  /**
   * Runs one cycle once a minute, or as often as configured: it scans the changed user tasks
   * and sends what waits in the outbox. It does nothing while no medium exists. A failed cycle
   * is logged, and the next one tries again.
   */
  @Scheduled(
      fixedRateString = "${business-cockpit.notification.interval:PT1M}",
      initialDelayString = "${business-cockpit.notification.interval:PT1M}")
  public void poll() {

    if (notificationServices.isEmpty()) {
      return; // nothing is configured to notify with, so there is nothing to scan for
    }

    try {
      runCycle();
    } catch (Exception e) {
      logger.warn("Notification poll cycle failed", e);
    }

  }

  /**
   * Cleans up once an hour, or as often as configured. It deletes the outbox entries which were
   * sent and are older than the configured retention. The delete is idempotent, so no lease is
   * needed. Several nodes running it simply remove the same rows, which are gone already.
   */
  @Scheduled(
      fixedRateString = "${business-cockpit.notification.cleanup-interval:PT1H}",
      initialDelayString = "${business-cockpit.notification.cleanup-interval:PT1H}")
  public void cleanupOutbox() {

    if (notificationServices.isEmpty()) {
      return;
    }

    try {
      runCleanup();
    } catch (Exception e) {
      logger.warn("Notification outbox cleanup failed", e);
    }

  }

  void runCleanup() {

    final var threshold = OffsetDateTime.now().minus(cleanupSentOlderThan);
    // sentAt is set on successful delivery and droppedAt when an entry was dropped. A date
    // comparison never matches a pending entry, where both are missing, so this removes exactly
    // the entries which are done and older than the retention threshold
    final var query = Query.query(new Criteria().orOperator(
        Criteria.where("sentAt").lt(threshold),
        Criteria.where("droppedAt").lt(threshold)));
    final var deleted = mongoTemplate.remove(query, NotificationOutboxEntry.class);
    if (deleted.getDeletedCount() > 0) {
      logger.info("Cleaned up {} sent or dropped notification outbox entries older than {}",
          deleted.getDeletedCount(), cleanupSentOlderThan);
    }

  }

  void runCycle() {

    final var now = OffsetDateTime.now();

    ensureStateExists(now);
    final var state = acquireLease(now);
    if (state == null) {
      return; // lease held by another node
    }

    try {
      final var cursor = state.getCursor();
      if (cursor != null) {
        enqueueNotifications(cursor, now);
      }
      advanceCursorAndRelease(now);
    } catch (Exception e) {
      logger.warn("Notification poll cycle aborted", e);
      releaseLease(now);
    }
    // what an earlier cycle planned is sent even when planning this cycle failed
    drainOutbox(now);

  }

  private void enqueueNotifications(
      final OffsetDateTime cursor,
      final OffsetDateTime now) {

    final var changed = mongoTemplate
        .find(Query.query(new Criteria().andOperator(
            Criteria.where("updatedAt").gt(cursor),
            Criteria.where("updatedAt").lte(now))), UserTask.class);
    if (changed.isEmpty()) {
      return;
    }

    final var directory = buildDirectory(now);
    // a setting is chosen by the process of the case, which for a task of a called process
    // is not the process of the task. One query reads the cases of the whole cycle
    final var caseProcesses = CaseProcess.of(mongoTemplate, changed);
    for (final var task : changed) {
      for (final var planned : scanner.scan(task, caseProcesses.apply(task), cursor, directory)) {
        insertOutbox(planned, now);
      }
    }

  }

  private RecipientDirectory buildDirectory(
      final OffsetDateTime now) {

    final var usersById = recipients(now);
    final var mediaTypes = notificationServices.stream()
        .map(NotificationService::getType)
        .toList();

    return new RecipientDirectory() {
      @Override
      public Collection<String> mediaTypes() {
        return mediaTypes;
      }

      @Override
      public boolean isRecipient(
          String userId) {
        return usersById.containsKey(userId);
      }

      @Override
      public Collection<String> recipientIds() {
        return usersById.keySet();
      }

      @Override
      public List<String> authoritiesOf(
          String userId) {
        // the user directory caches the authorities, because they are resolved on
        // every request of a browser. So a lookup per user is cheap and no cache of our
        // own is needed. The group hierarchy completes them, as it does for the request
        // of a browser. Otherwise a user who sees a task through a group they stand for
        // would see it in the list and get no notification about it
        return userDirectory
            .getUser(userId)
            .map(UserDetails::getAuthorities)
            .map(groupHierarchy::resolveGroups)
            .<List<String>>map(ArrayList::new)
            .orElse(null);
      }

      @Override
      public NotificationConfiguration configOf(
          String userId) {
        final var user = usersById.get(userId);
        return user == null ? null : user.getNotificationConfiguration();
      }
    };

  }

  /**
   * The users who may get a notification in this cycle. A user qualifies who used the cockpit
   * within {@link #recipientsActiveWithin} and whom the user directory still knows. A user who left
   * may still have a document, and a document of a user is never deleted. So the document alone
   * says nothing about whether the user may still read about the tasks.
   * <p>
   * MongoDB is asked for the recently active users only, and for the one field the planning needs,
   * the notification configuration. Each document is turned into a {@link User} on its own, so one
   * which Spring Data cannot read leaves out that one user and not the notifications of all others.
   */
  private Map<String, User> recipients(
      final OffsetDateTime now) {

    final var query = Query.query(Criteria.where(LAST_LOGGED_IN).gte(now.minus(recipientsActiveWithin)));
    query.fields().include(NOTIFICATION_CONFIGURATION);
    final var usersById = new HashMap<String, User>();
    for (final var document : mongoTemplate.find(query, Document.class, User.COLLECTION_NAME)) {
      final var userId = String.valueOf(document.get("_id"));
      if (userDirectory.getUser(userId).isEmpty()) {
        logger.debug("The user directory does not know user '{}', so this user gets no notifications", userId);
        continue;
      }
      try {
        usersById.put(userId, mongoTemplate.getConverter().read(User.class, document));
      } catch (RuntimeException e) {
        logger.warn("The document of user '{}' cannot be read, so this user gets no notifications: {}",
            userId, e.getMessage());
      }
    }
    return usersById;

  }

  private void insertOutbox(
      final PlannedNotification planned,
      final OffsetDateTime now) {

    final var entry = new NotificationOutboxEntry();
    entry.setUserTaskId(planned.userTaskId());
    entry.setNotificationType(planned.notificationType());
    entry.setMedium(planned.medium());
    entry.setRecipientUserId(planned.recipientUserId());
    entry.setForced(planned.forced());
    entry.setCreatedAt(now);

    // the unique index makes this idempotent: a duplicate simply means the notification was
    // already planned in an earlier (overlapping) scan
    try {
      outboxRepository.insert(entry);
    } catch (org.springframework.dao.DuplicateKeyException e) {
      // already planned in an earlier (overlapping) scan
    }

  }

  /** Package-private for testability, like {@link #runCycle()} and {@link #runCleanup()}. */
  void drainOutbox(
      final OffsetDateTime now) {

    final var pending = outboxRepository
        .findBySentAtIsNullAndDroppedAtIsNullAndAttemptsLessThanOrderByCreatedAtAsc(maxDeliveryAttempts);
    if (pending.isEmpty()) {
      return;
    }

    final var serviceByType = notificationServices.stream()
        .collect(Collectors.toMap(NotificationService::getType, s -> s, (
            a,
            b) -> a));

    final Map<BulkKey, List<NotificationOutboxEntry>> bulks = pending.stream()
        .collect(Collectors.groupingBy(e -> new BulkKey(
            e.getMedium(), e.getUserTaskId(), e.getNotificationType(), e.isForced())));

    // the recipients as they are now, and not as they were when the notifications were planned
    final RecipientDirectory directory;
    try {
      directory = buildDirectory(now);
    } catch (RuntimeException e) {
      // without the recipients nothing can be checked. The entries wait as they are, and no
      // attempt is counted, because no delivery was tried
      logger.warn("Sending no notifications in this cycle: the recipients cannot be read", e);
      return;
    }
    for (final var bulk : bulks.entrySet()) {
      sendBulk(bulk.getKey(), bulk.getValue(), serviceByType, directory, now);
    }

  }

  private void sendBulk(
      final BulkKey key,
      final List<NotificationOutboxEntry> pending,
      final Map<String, NotificationService> serviceByType,
      final RecipientDirectory directory,
      final OffsetDateTime now) {

    final var claimed = claim(pending, OffsetDateTime.now());
    if (claimed.isEmpty()) {
      return; // another node sends them
    }

    final var service = serviceByType.get(key.medium());
    if (service == null) {
      recordFailure(claimed, key, "no NotificationService for medium '"
          + key.medium()
          + "'", null);
      return;
    }

    final var task = userTaskRepository.findById(key.userTaskId()).orElse(null);
    if (task == null) {
      // the task is gone, so these entries are dropped and not retried forever
      claimed.forEach(entry -> drop(entry, TASK_IS_GONE, now));
      outboxRepository.saveAll(claimed);
      return;
    }

    // a notification waits in the outbox for a while, and the task or the recipient may have
    // changed since it was planned. One which no longer fits is dropped like the ones of a task
    // which is gone: it is neither sent nor retried, and the entry says when and why
    final var caseProcess = CaseProcess.of(mongoTemplate, List.of(task)).apply(task);
    final var entries = new ArrayList<NotificationOutboxEntry>();
    final var dropped = new ArrayList<NotificationOutboxEntry>();
    for (final var entry : claimed) {
      final var reason = scanner.whyNoLongerDue(
          task, caseProcess, key.notificationType(), key.medium(), entry.getRecipientUserId(), directory);
      if (reason.isPresent()) {
        logger.debug("Dropping notification {} for '{}': {}", key, entry.getRecipientUserId(), reason.get());
        drop(entry, reason.get(), now);
        dropped.add(entry);
      } else {
        entries.add(entry);
      }
    }
    if (!dropped.isEmpty()) {
      outboxRepository.saveAll(dropped);
    }
    if (entries.isEmpty()) {
      return;
    }

    task.setNotificationType(key.notificationType());
    task.setForced(key.forced());
    final var recipientIds = entries.stream()
        .map(NotificationOutboxEntry::getRecipientUserId)
        .distinct()
        .toList();

    try {
      service.sendNotification(recipientIds, task);
      markSent(entries, now);
    } catch (NotificationDeliveryException e) {
      // the medium told us which recipients it could not reach: keep exactly those pending,
      // so the ones already reached are not notified again on the next attempt
      final var failed = e.getFailedRecipientUserIds();
      if (failed.isEmpty()) {
        recordFailure(entries, key, "delivery failed", e);
        return;
      }
      final var stillPending = entries.stream()
          .filter(entry -> failed.contains(entry.getRecipientUserId()))
          .toList();
      final var delivered = entries.stream()
          .filter(entry -> !failed.contains(entry.getRecipientUserId()))
          .toList();
      if (!delivered.isEmpty()) {
        markSent(delivered, now);
      }
      recordFailure(stillPending, key, "delivery failed for "
          + failed, e);
    } catch (Exception e) {
      // no per-recipient information: the whole bulk stays pending
      recordFailure(entries, key, "delivery failed", e);
    }

  }

  /**
   * Claims the entries of one bulk for this node. Another node may have read the same entries
   * and be about to send them. Only one of the two gets the claim of an entry, so each entry is
   * sent once. The claim is taken right before the bulk is sent, so it has to last for one bulk
   * only and not for the whole drain.
   *
   * @return the entries this node may send, as they are stored now
   */
  private List<NotificationOutboxEntry> claim(
      final List<NotificationOutboxEntry> entries,
      final OffsetDateTime now) {

    final var claimed = new ArrayList<NotificationOutboxEntry>();
    for (final var entry : entries) {
      final var query = Query.query(new Criteria().andOperator(
          Criteria.where("_id").is(entry.getId()),
          Criteria.where("sentAt").is(null),
          Criteria.where("droppedAt").is(null),
          new Criteria().orOperator(
              Criteria.where("claimedUntil").is(null),
              Criteria.where("claimedUntil").lt(now))));
      final var update = new Update()
          .set("claimedBy", nodeId)
          .set("claimedUntil", now.plus(CLAIM_TTL));
      final var stored = mongoTemplate.findAndModify(
          query, update, FindAndModifyOptions.options().returnNew(true), NotificationOutboxEntry.class);
      if (stored != null) {
        claimed.add(stored);
      }
    }
    return claimed;

  }

  private void recordFailure(
      final List<NotificationOutboxEntry> entries,
      final BulkKey key,
      final String reason,
      final Exception cause) {

    if (entries.isEmpty()) {
      return;
    }

    // count this delivery attempt for the entries which stay pending. Once attempts reaches
    // the maximum, an entry becomes stale and no later scan reads it, until somebody resets
    // its counter in MongoDB. The claim is given back, so the next cycle of any node tries again
    entries.forEach(e -> {
      e.setAttempts(e.getAttempts() + 1);
      giveBackTheClaim(e);
    });
    final var attemptNo = entries.stream()
        .mapToInt(NotificationOutboxEntry::getAttempts)
        .max()
        .orElse(1);

    // persist the incremented attempt counter; these entries stay pending and are retried next
    // cycle (at-least-once per recipient) until they either succeed or turn stale
    outboxRepository.saveAll(entries);

    if (attemptNo >= maxDeliveryAttempts) {
      logger.error("Notification bulk {} is now stale after {} attempt(s) ({}); it will not be "
          + "retried until its 'attempts' counter is reset in MongoDB", key, attemptNo, reason, cause);
    } else if (attemptNo >= 3) {
      // from the third attempt on, escalate WARN to ERROR
      logger.error("Could not send notification bulk {} (attempt {}: {})", key, attemptNo, reason, cause);
    } else {
      logger.warn("Could not send notification bulk {} (attempt {}: {})", key, attemptNo, reason, cause);
    }

  }

  private void markSent(
      final List<NotificationOutboxEntry> entries,
      final OffsetDateTime now) {

    entries.forEach(e -> {
      e.setSentAt(now);
      giveBackTheClaim(e);
    });
    outboxRepository.saveAll(entries);

  }

  private static void drop(
      final NotificationOutboxEntry entry,
      final String reason,
      final OffsetDateTime now) {

    entry.setDroppedAt(now);
    entry.setDroppedBecause(reason);
    giveBackTheClaim(entry);

  }

  private static void giveBackTheClaim(
      final NotificationOutboxEntry entry) {

    entry.setClaimedBy(null);
    entry.setClaimedUntil(null);

  }

  private void ensureStateExists(
      final OffsetDateTime now) {

    final var exists = mongoTemplate
        .exists(Query.query(Criteria.where("_id").is(NotificationPollState.SINGLETON_ID)),
            NotificationPollState.class);
    if (exists) {
      return;
    }

    final var initial = new NotificationPollState();
    initial.setId(NotificationPollState.SINGLETON_ID);
    // no cursor yet: the first cycle sets it to "now" and skips any backlog
    try {
      mongoTemplate.insert(initial);
    } catch (Exception e) {
      // another node created it in the meantime
    }

  }

  private NotificationPollState acquireLease(
      final OffsetDateTime now) {

    final var query = Query.query(new Criteria().andOperator(
        Criteria.where("_id").is(NotificationPollState.SINGLETON_ID),
        new Criteria().orOperator(
            Criteria.where("lockedUntil").is(null),
            Criteria.where("lockedUntil").lt(now))));
    final var update = new Update()
        .set("lockedUntil", now.plus(LEASE_TTL))
        .set("owner", nodeId);
    return mongoTemplate
        .findAndModify(query, update,
            FindAndModifyOptions.options().returnNew(true), NotificationPollState.class);

  }

  private void advanceCursorAndRelease(
      final OffsetDateTime now) {

    mongoTemplate
        .updateFirst(
            Query.query(Criteria.where("_id").is(NotificationPollState.SINGLETON_ID)),
            new Update().set("cursor", now).set("lockedUntil", now),
            NotificationPollState.class);

  }

  private void releaseLease(
      final OffsetDateTime now) {

    try {
      mongoTemplate
          .updateFirst(
              Query.query(Criteria.where("_id").is(NotificationPollState.SINGLETON_ID)),
              new Update().set("lockedUntil", now),
              NotificationPollState.class);
    } catch (Exception e) {
      logger.debug("Could not release the notification poll lease", e);
    }

  }

  private record BulkKey(
                         String medium,
                         String userTaskId,
                         io.vanillabp.cockpit.notification.NotificationType notificationType,
                         boolean forced) {
    // grouping key for one sendNotification bulk
  }

}
