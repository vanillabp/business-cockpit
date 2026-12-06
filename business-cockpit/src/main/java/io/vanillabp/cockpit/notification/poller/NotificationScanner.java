package io.vanillabp.cockpit.notification.poller;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import io.vanillabp.cockpit.notification.CaseProcess;
import io.vanillabp.cockpit.notification.NotificationConfigurationResolver;
import io.vanillabp.cockpit.notification.NotificationType;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.tasklist.model.UserTaskEndReason;
import io.vanillabp.cockpit.users.model.Person;
import io.vanillabp.spi.cockpit.usertask.NotificationDelivery;

/**
 * Turns a changed user task into the notifications to send. It reads and changes nothing.
 * <p>
 * Given one changed user task and a {@link RecipientDirectory}, it decides the type of the
 * notification and the recipients per medium. Where two reasons overlap, it reads them like this.
 * A personal candidate gets a CANDIDATE_USER notification and no CREATED one. Other users who can
 * merely see a newly created task get CREATED, and so does the assignee of a task which was
 * reported as taken over already. A task which names people as candidates says who is meant to
 * work on it. Then only these people hear about it, and the members of its candidate groups only
 * see it in their task list. The order FORCE, then SUPPRESS, then what the user configured holds
 * per recipient and medium. FORCE overrides the user's settings, not the choice of recipients. The
 * class has no side effects on purpose, so it can be unit-tested on its own.
 * <p>
 * Nobody gets CREATED, CANDIDATE_USER or COMPLETED for a change they caused themselves, whichever
 * way they see the task. CANCELED is caused by the process.
 * Whether a user caused the change is read from {@link UserTask#getInitiator()}. That is the only
 * field which says who triggered the last change. The workflow application reports it
 * per event, because it alone knows the acting user, and the cockpit sets it on its own actions.
 * {@code updatedBy} must not be used for this. It is audit information, and
 * {@code UpdateInformationEventListener} overwrites it on every save with the security context of
 * the writing request.
 */
public class NotificationScanner {

  /** Why a waiting notification is dropped: the user directory or the activity rules out the user. */
  public static final String NO_LONGER_A_RECIPIENT = "the user is no longer a recipient: unknown to the user directory or not active recently";

  /** Why a waiting notification is dropped: the task or the setting of the user rules out the medium. */
  public static final String MEDIUM_NO_LONGER_ALLOWED = "the task or the setting of the user no longer allows this medium";

  /** Why a waiting notification about a new task or a candidate is dropped. */
  public static final String TASK_HAS_ENDED = "the task has ended";

  /** Why a waiting notification about a new task is dropped. */
  public static final String NO_LONGER_SEES_THE_TASK = "the user no longer sees the task";

  /** Why a waiting notification about a candidate is dropped. */
  public static final String NO_LONGER_A_CANDIDATE = "the user is no longer a candidate of the task";

  /** Why a waiting notification about the end of a task is dropped. */
  public static final String NO_LONGER_THE_ASSIGNEE = "the user is no longer the assignee of the task";

  /**
   * Creates a scanner. It keeps no state, so the poller uses one for all cycles.
   */
  public NotificationScanner() {
  }

  /**
   * Finds the notifications one changed user task asks for.
   *
   * @param task   a user task changed since the cursor
   * @param caseProcess the process of the case the task belongs to, which picks the user's
   *               setting. For a task of a called process it is not the process of the task
   * @param cursor the previous scan timestamp (to tell a newly created task from an updated one)
   * @param dir    the recipient directory for this cycle
   * @return the notifications to enqueue (idempotency is handled downstream by the outbox)
   */
  public List<PlannedNotification> scan(
      final UserTask task,
      final CaseProcess caseProcess,
      final OffsetDateTime cursor,
      final RecipientDirectory dir) {

    final var planned = new ArrayList<PlannedNotification>();

    if (task.getEndedAt() != null) {
      // deliberately no CREATED for a task reported and ended within the same cycle: there is
      // nothing left to work on, so only the end of the task is worth a notification
      planEndOfTask(task, caseProcess, dir, planned);
      return planned;
    }

    planCandidateUsers(task, caseProcess, cursor, dir, planned);
    // 'reportedAt' and not 'createdAt'. The cursor moves with the cockpit's clock, while
    // 'createdAt' is the timestamp of the reporting workflow system. Comparing the two drops
    // the notification of a task whose event arrived late, or was stamped by a clock which
    // runs behind
    if (task.getReportedAt() != null && task.getReportedAt().isAfter(cursor)) {
      planCreated(task, caseProcess, dir, planned);
    }
    return planned;

  }

  private void planEndOfTask(
      final UserTask task,
      final CaseProcess caseProcess,
      final RecipientDirectory dir,
      final List<PlannedNotification> planned) {

    final var assignee = assigneeId(task);
    if (assignee == null || !dir.isRecipient(assignee)) {
      return;
    }
    if (task.getEndReason() == UserTaskEndReason.COMPLETED) {
      // notify only where somebody else completed it
      if (!Objects.equals(assignee, task.getInitiator())) {
        planForRecipient(task, caseProcess, assignee, NotificationType.COMPLETED, dir, planned);
      }
    } else if (task.getEndReason() == UserTaskEndReason.CANCELLED) {
      // the process cancelled it
      planForRecipient(task, caseProcess, assignee, NotificationType.CANCELED, dir, planned);
    }

  }

  private void planCandidateUsers(
      final UserTask task,
      final CaseProcess caseProcess,
      final OffsetDateTime cursor,
      final RecipientDirectory dir,
      final List<PlannedNotification> planned) {

    final var excluded = excludedCandidateUserIds(task);
    for (final var candidate : candidateUserIds(task)) {
      if (excluded.contains(candidate)) {
        continue; // excluded candidates do not see the task in their task list
      }
      // a candidate is notified when they become one, and not on every later change of
      // the task. A timestamp nobody knows counts as known before, so a task changed long
      // after the candidate was notified does not produce a second message
      final var candidateSince = task.getCandidateSince(candidate);
      if (candidateSince == null || !candidateSince.isAfter(cursor)) {
        continue;
      }
      // leave out the user who caused the change
      if (dir.isRecipient(candidate) && !Objects.equals(candidate, task.getInitiator())) {
        planForRecipient(task, caseProcess, candidate, NotificationType.CANDIDATE_USER, dir, planned);
      }
    }

  }

  private void planCreated(
      final UserTask task,
      final CaseProcess caseProcess,
      final RecipientDirectory dir,
      final List<PlannedNotification> planned) {

    final var personalCandidates = candidateUserIds(task);
    for (final var userId : dir.recipientIds()) {
      if (personalCandidates.contains(userId)) {
        continue; // already handled as CANDIDATE_USER
      }
      if (Objects.equals(userId, task.getInitiator())) {
        continue; // nobody is told about a task they caused, however they see it
      }
      if (isToldAboutTheNewTask(task, userId, dir)) {
        planForRecipient(task, caseProcess, userId, NotificationType.CREATED, dir, planned);
      }
    }

  }

  /**
   * Whether a user hears about a new task: as its assignee, or because they see it and the task
   * names no people of its own. Excluded candidates never hear about it.
   */
  private static boolean isToldAboutTheNewTask(
      final UserTask task,
      final String userId,
      final RecipientDirectory dir) {

    final var excluded = excludedCandidateUserIds(task);
    if (excluded.contains(userId)) {
      return false; // excluded candidates do not see the task in their task list
    }
    // when the workflow module already knows who is to do the work, it names these people. The
    // rest of the candidate groups still see the task in their task list, but a mail to each of
    // them would only be noise
    final var namesItsPeople = candidateUserIds(task)
        .stream()
        .anyMatch(candidate -> !excluded.contains(candidate));
    // the assignee of a task reported as taken over sees it whatever authorities the user
    // directory reports for them, because only some directories report a personal
    // 'USER_<id>' authority
    final var isAssignee = Objects.equals(userId, assigneeId(task));
    final var seesItWithoutBeingNamed = !namesItsPeople && isVisibleTo(task, task.getTargetGroups(),
        dir.authoritiesOf(userId));
    return isAssignee || seesItWithoutBeingNamed;

  }

  /**
   * Tells why a notification which waits in the outbox no longer fits the task as it is now. The
   * poller asks this right before it sends. Between planning and sending the task may have changed,
   * and so may the user: the recipient may have left, lost the right to see the task, or switched
   * the medium off. A notification which no longer fits is dropped.
   * <p>
   * The rules are the ones of the planning, applied to the task of now. What the planning reads
   * from the moment of the change is not checked again: whether the change was new since the last
   * scan, and who caused it.
   *
   * @param task             the user task as it is stored now
   * @param caseProcess      the process of the case the task belongs to
   * @param notificationType the kind of the notification which waits
   * @param medium           the medium it waits for
   * @param recipientUserId  the user it waits for
   * @param dir              the recipient directory as it is now
   * @return the check the notification fails, in words for operations, or nothing if it is still to
   *         be sent
   */
  public Optional<String> whyNoLongerDue(
      final UserTask task,
      final CaseProcess caseProcess,
      final NotificationType notificationType,
      final String medium,
      final String recipientUserId,
      final RecipientDirectory dir) {

    if (!dir.isRecipient(recipientUserId)) {
      return Optional.of(NO_LONGER_A_RECIPIENT);
    }
    if (!wantsToBeToldBy(task, caseProcess, recipientUserId, medium, dir)) {
      return Optional.of(MEDIUM_NO_LONGER_ALLOWED);
    }
    final var stillOpen = task.getEndedAt() == null;
    return switch (notificationType) {
      case CREATED -> !stillOpen
          ? Optional.of(TASK_HAS_ENDED)
          : isToldAboutTheNewTask(task, recipientUserId, dir)
              ? Optional.empty()
              : Optional.of(NO_LONGER_SEES_THE_TASK);
      case CANDIDATE_USER -> !stillOpen
          ? Optional.of(TASK_HAS_ENDED)
          : candidateUserIds(task)
              .contains(recipientUserId) && !excludedCandidateUserIds(task).contains(recipientUserId)
                  ? Optional.empty()
                  : Optional.of(NO_LONGER_A_CANDIDATE);
      case COMPLETED, CANCELED -> Objects.equals(recipientUserId, assigneeId(task))
          ? Optional.empty()
          : Optional.of(NO_LONGER_THE_ASSIGNEE);
    };

  }

  /**
   * Whether the delivery the task asks for, and else the setting of the user, lets a notification
   * through this medium. The order is FORCE, then SUPPRESS, then the setting of the user.
   */
  private static boolean wantsToBeToldBy(
      final UserTask task,
      final CaseProcess caseProcess,
      final String userId,
      final String medium,
      final RecipientDirectory dir) {

    final var delivery = task.getNotificationDelivery(); // null == USER_CONFIG
    if (delivery == NotificationDelivery.FORCE) {
      return true;
    }
    if (delivery == NotificationDelivery.SUPPRESS) {
      return false;
    }
    return NotificationConfigurationResolver.shouldNotify(
        dir.configOf(userId),
        caseProcess.workflowModuleId(),
        caseProcess.bpmnProcessId(),
        medium);

  }

  private static boolean isVisibleTo(
      final UserTask task,
      final java.util.Collection<String> targetGroups,
      final List<String> authorities) {

    if (task.isDangling()) {
      return true; // nobody is candidate of or has taken over the task: visible to everyone
    }
    if (targetGroups == null) {
      // not dangling, yet no target groups: the task was taken over and has no candidates, so
      // only its assignee sees it. 'dangling' and 'no target groups' are not the same thing.
      return false;
    }
    if (authorities == null) {
      return false; // cannot determine visibility (no user directory)
    }
    return authorities.stream().anyMatch(targetGroups::contains);

  }

  private void planForRecipient(
      final UserTask task,
      final CaseProcess caseProcess,
      final String userId,
      final NotificationType type,
      final RecipientDirectory dir,
      final List<PlannedNotification> planned) {

    final var forced = task.getNotificationDelivery() == NotificationDelivery.FORCE;
    for (final var medium : dir.mediaTypes()) {
      if (wantsToBeToldBy(task, caseProcess, userId, medium, dir)) {
        planned.add(new PlannedNotification(task.getId(), type, medium, userId, forced));
      }
    }

  }

  private static String assigneeId(
      final UserTask task) {

    return task.getAssignee() == null ? null : task.getAssignee().getId();

  }

  private static Set<String> candidateUserIds(
      final UserTask task) {

    return personIds(task.getCandidateUsers());

  }

  /**
   * The users a task keeps out of its candidates by name. No work is waiting for them, so they
   * must not be notified about it, and that stays true where the same task admits them as a
   * reader.
   */
  private static Set<String> excludedCandidateUserIds(
      final UserTask task) {

    return personIds(task.getExcludedCandidateUsers());

  }

  private static Set<String> personIds(
      final List<Person> persons) {

    return Optional.ofNullable(persons)
        .orElse(List.of())
        .stream()
        .map(Person::getId)
        .collect(Collectors.toSet());

  }

}
