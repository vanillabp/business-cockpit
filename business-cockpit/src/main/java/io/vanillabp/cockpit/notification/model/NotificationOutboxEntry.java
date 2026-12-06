package io.vanillabp.cockpit.notification.model;

import java.time.OffsetDateTime;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

import io.vanillabp.cockpit.notification.NotificationType;

/**
 * A pending or sent notification for exactly one recipient, one user task and one medium.
 * <p>
 * The outbox is what makes a delivery survive a crash and work in a cluster. Its entries outlive
 * a restart and are retried until they are sent. A unique index on
 * {@code (userTaskId, notificationType, recipientUserId, medium)} makes an insert idempotent, so
 * the scan may propose the same notification again without producing a second message.
 */
@Document(collection = NotificationOutboxEntry.COLLECTION_NAME)
public class NotificationOutboxEntry {

  /**
   * The MongoDB collection which holds the outbox.
   * <p>
   * Released database changesets read this value. Changing it changes what they do on a new
   * database, without a line of them changing, so it stays as it is. {@code NamesTheReleasedChangesetsReadTest}
   * fails when it changes.
   */
  public static final String COLLECTION_NAME = "notification_outbox";

  @Id
  private String id;

  @Version
  private Long version;

  private String userTaskId;

  private NotificationType notificationType;

  /** The medium type ({@code NotificationService#getType()}). */
  private String medium;

  private String recipientUserId;

  /** Whether the workflow module forced this notification (rendered as a hint). */
  private boolean forced;

  /**
   * How often the delivery of this entry's bulk has been attempted. Once it reaches the
   * configured maximum, the entry counts as stale and is no longer retried. Delivery starts
   * again once somebody resets the counter to 0 in MongoDB.
   */
  private int attempts;

  private OffsetDateTime createdAt;

  /** {@code null} while pending; set once the containing bulk was sent successfully. */
  private OffsetDateTime sentAt;

  /**
   * {@code null} unless the entry was dropped: right before sending, it no longer fitted the task
   * or the recipient, or the task was gone. A dropped entry is never sent and never retried. Its
   * {@code sentAt} stays {@code null}, so the collection does not claim a mail which never went
   * out. A document stored before this field existed has none, which reads as not dropped.
   */
  private OffsetDateTime droppedAt;

  /** Why the entry was dropped, in words for operations, or {@code null} if it was not dropped. */
  private String droppedBecause;

  /**
   * The cockpit instance which is sending this entry right now, or {@code null}. Two instances
   * may drain the outbox at the same time, and the claim keeps them from sending one entry twice.
   */
  private String claimedBy;

  /**
   * Until when the claim of {@link #claimedBy} holds. An instance which dies while it sends leaves
   * its claim behind, and after this time another instance may take the entry over.
   */
  private OffsetDateTime claimedUntil;

  /**
   * Creates an empty entry. The poller fills it, and Spring Data uses it to read an entry.
   */
  public NotificationOutboxEntry() {
  }

  /**
   * The MongoDB id of the entry.
   *
   * @return The id
   */
  public String getId() {
    return id;
  }

  /**
   * The MongoDB id of the entry.
   *
   * @param id The id
   */
  public void setId(
      String id) {
    this.id = id;
  }

  /**
   * The version Spring Data counts up on every save, so that two nodes cannot overwrite each other.
   *
   * @return The version
   */
  public Long getVersion() {
    return version;
  }

  /**
   * The version Spring Data counts up on every save, so that two nodes cannot overwrite each other.
   *
   * @param version The version
   */
  public void setVersion(
      Long version) {
    this.version = version;
  }

  /**
   * The user task the notification is about.
   *
   * @return The id of the user task
   */
  public String getUserTaskId() {
    return userTaskId;
  }

  /**
   * The user task the notification is about.
   *
   * @param userTaskId The id of the user task
   */
  public void setUserTaskId(
      String userTaskId) {
    this.userTaskId = userTaskId;
  }

  /**
   * The kind of change the notification is about.
   *
   * @return The kind of change
   */
  public NotificationType getNotificationType() {
    return notificationType;
  }

  /**
   * The kind of change the notification is about.
   *
   * @param notificationType The kind of change
   */
  public void setNotificationType(
      NotificationType notificationType) {
    this.notificationType = notificationType;
  }

  /**
   * The medium the notification is sent through, e.g. {@code "email"}.
   *
   * @return The medium type
   */
  public String getMedium() {
    return medium;
  }

  /**
   * The medium the notification is sent through, e.g. {@code "email"}.
   *
   * @param medium The medium type
   */
  public void setMedium(
      String medium) {
    this.medium = medium;
  }

  /**
   * The user who gets the notification.
   *
   * @return The id of the recipient
   */
  public String getRecipientUserId() {
    return recipientUserId;
  }

  /**
   * The user who gets the notification.
   *
   * @param recipientUserId The id of the recipient
   */
  public void setRecipientUserId(
      String recipientUserId) {
    this.recipientUserId = recipientUserId;
  }

  /**
   * Whether the workflow module forced this notification. The message then shows a hint.
   *
   * @return {@code true} if the notification was forced
   */
  public boolean isForced() {
    return forced;
  }

  /**
   * Whether the workflow module forced this notification. The message then shows a hint.
   *
   * @param forced {@code true} if the notification was forced
   */
  public void setForced(
      boolean forced) {
    this.forced = forced;
  }

  /**
   * How often the delivery of this entry's bulk has been attempted.
   *
   * @return The number of attempts
   */
  public int getAttempts() {
    return attempts;
  }

  /**
   * How often the delivery of this entry's bulk has been attempted.
   *
   * @param attempts The number of attempts
   */
  public void setAttempts(
      int attempts) {
    this.attempts = attempts;
  }

  /**
   * When the entry was written into the outbox.
   *
   * @return The time of creation
   */
  public OffsetDateTime getCreatedAt() {
    return createdAt;
  }

  /**
   * When the entry was written into the outbox.
   *
   * @param createdAt The time of creation
   */
  public void setCreatedAt(
      OffsetDateTime createdAt) {
    this.createdAt = createdAt;
  }

  /**
   * When the bulk of this entry was sent, or {@code null} while it is pending.
   *
   * @return The time of sending
   */
  public OffsetDateTime getSentAt() {
    return sentAt;
  }

  /**
   * When the bulk of this entry was sent, or {@code null} while it is pending.
   *
   * @param sentAt The time of sending
   */
  public void setSentAt(
      OffsetDateTime sentAt) {
    this.sentAt = sentAt;
  }

  /**
   * When the entry was dropped instead of sent.
   *
   * @return The time it was dropped, or {@code null} if it was not dropped
   */
  public OffsetDateTime getDroppedAt() {
    return droppedAt;
  }

  /**
   * When the entry was dropped instead of sent.
   *
   * @param droppedAt The time it was dropped
   */
  public void setDroppedAt(
      OffsetDateTime droppedAt) {
    this.droppedAt = droppedAt;
  }

  /**
   * Why the entry was dropped.
   *
   * @return Which check it failed, in words, or {@code null} if it was not dropped
   */
  public String getDroppedBecause() {
    return droppedBecause;
  }

  /**
   * Why the entry was dropped.
   *
   * @param droppedBecause Which check it failed, in words
   */
  public void setDroppedBecause(
      String droppedBecause) {
    this.droppedBecause = droppedBecause;
  }

  /**
   * The cockpit instance which is sending this entry right now.
   *
   * @return The id of the instance, or {@code null} if nobody is sending it
   */
  public String getClaimedBy() {
    return claimedBy;
  }

  /**
   * The cockpit instance which is sending this entry right now.
   *
   * @param claimedBy The id of the instance, or {@code null} if nobody is sending it
   */
  public void setClaimedBy(
      String claimedBy) {
    this.claimedBy = claimedBy;
  }

  /**
   * Until when the claim of the instance which is sending this entry holds.
   *
   * @return The end of the claim, or {@code null} if nobody is sending it
   */
  public OffsetDateTime getClaimedUntil() {
    return claimedUntil;
  }

  /**
   * Until when the claim of the instance which is sending this entry holds.
   *
   * @param claimedUntil The end of the claim, or {@code null} if nobody is sending it
   */
  public void setClaimedUntil(
      OffsetDateTime claimedUntil) {
    this.claimedUntil = claimedUntil;
  }

}
