package io.vanillabp.cockpit.devshell.simulator.businesscockpit;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import io.vanillabp.cockpit.bpms.api.v1_1.HistoryEntryAddedEvent;
import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.Person;
import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.UserTask;
import io.vanillabp.cockpit.devshell.simulator.businesscockpit.model.Workflow;
import io.vanillabp.cockpit.devshell.simulator.config.Properties;
import io.vanillabp.cockpit.gui.api.v1.History;
import io.vanillabp.cockpit.gui.api.v1.HistoryActor;
import io.vanillabp.cockpit.gui.api.v1.HistoryActorKind;
import io.vanillabp.cockpit.gui.api.v1.HistoryChange;
import io.vanillabp.cockpit.gui.api.v1.HistoryEntity;
import io.vanillabp.cockpit.gui.api.v1.HistoryEntry;
import io.vanillabp.cockpit.gui.api.v1.HistoryEvent;
import io.vanillabp.cockpit.gui.api.v1.Page;

/**
 * The history of a user task or a workflow, made up. The simulator records nothing of what happens to
 * them. It answers one entry of nearly every kind, so the component of a workflow module or a generated user interface
 * has something to show, and shows each kind at least once.
 *
 * <p>The start, the end, the suspension, the title and the note are the ones of the stored record.
 * Everything else is invented, with the users the simulator is configured with. The same record
 * always gets the same entries, so a page can be loaded again.
 *
 * <p>The entries a workflow module adds itself are the real ones, so a developer sees what the own
 * application wrote. They are kept in memory, and a restart of the simulator forgets them.
 */
@Component
public class MadeUpHistory {

  private static final int LARGEST_PAGE = 1_000;

  private final Properties properties;

  /** What the workflow modules added, by the id of the entry, in the order it arrived. */
  private final Map<String, HistoryEntry> added = Collections.synchronizedMap(new LinkedHashMap<>());

  /**
   * Creates the history. Spring creates it, nobody else does.
   *
   * @param properties The users the simulator is configured with
   */
  public MadeUpHistory(
      final Properties properties) {

    this.properties = properties;

  }

  /**
   * Keeps an entry a workflow module added. An entry which is there already stays as it is, because
   * a workflow module may send it twice.
   *
   * @param event The entry as it was reported
   */
  public void add(
      final HistoryEntryAddedEvent event) {

    final var id = "%s/%s".formatted(event.getWorkflowModuleId(), event.getId());
    final var ofAUserTask = event.getUserTaskId() != null;
    added.putIfAbsent(id, new HistoryEntry()
        .id(id)
        .entity(ofAUserTask ? HistoryEntity.USERTASK : HistoryEntity.WORKFLOW)
        .entityId(ofAUserTask ? event.getUserTaskId() : event.getWorkflowId())
        .at(event.getTimestamp())
        .by(new HistoryActor(HistoryActorKind.WORKFLOW_MODULE)
            .id(event.getWorkflowModuleId())
            .initiator(event.getInitiator()))
        .what(HistoryEvent.ADDED_BY_THE_WORKFLOW_MODULE)
        .changes(List.of())
        .texts(event.getTexts()));

  }

  private List<HistoryEntry> addedTo(
      final HistoryEntity entity,
      final String entityId) {

    synchronized (added) {
      return added
          .values()
          .stream()
          .filter(entry -> (entry.getEntity() == entity) && entry.getEntityId().equals(entityId))
          .toList();
    }

  }

  /**
   * The entries of one user task.
   *
   * @param userTask The user task as the simulator holds it
   * @return The entries, in no order
   */
  public List<HistoryEntry> of(
      final UserTask userTask) {

    final var record = new Record(
        HistoryEntity.USERTASK, userTask.getId(), userTask.getWorkflowModuleId(), userTask.getCreatedAt(), userTask
            .getEndedAt());
    final var first = user(0);
    final var second = user(1);

    final var entries = new ArrayList<HistoryEntry>();
    entries.add(created(record, userTask.getTitle()));
    entries.add(record.entry(1, HistoryEvent.ASSIGNED, by(first), new HistoryChange("candidateUsers")
        .added(List.of(second))));
    entries.add(record.entry(2, HistoryEvent.CLAIMED, by(second), new HistoryChange("assignee").after(second)));
    entries.add(record.entry(3, HistoryEvent.UNCLAIMED, by(second), new HistoryChange("assignee").before(second)));
    entries.add(record.entry(4, HistoryEvent.UNASSIGNED, by(first), new HistoryChange("candidateUsers")
        .removed(List.of(second))));
    entries.add(record.entry(5, HistoryEvent.FOLLOW_UP_DATE_SET, by(first), new HistoryChange("followUpDate")
        .after(record.at(60 * 24).toInstant().toString())));
    entries.add(record.entry(6, HistoryEvent.NOTE_SET, by(first), new HistoryChange("note")
        .after("Made up by the dev shell simulator")));
    entries.add(record.entry(7, HistoryEvent.NOTE_SET, by(second), new HistoryChange("note")
        .before("Made up by the dev shell simulator")
        .after(userTask.getNote() == null ? "A second note, made up as well" : userTask.getNote())));
    entries.add(changed(record));
    addSuspensionAndEnd(
        entries, record, userTask.getSuspendedAt(), userTask.getSuspendedBy(), userTask
            .getEndReason() == null ? null : userTask.getEndReason().name(),
        userTask.getInitiator());
    entries.addAll(addedTo(HistoryEntity.USERTASK, userTask.getId()));
    return entries;

  }

  /**
   * The entries of one workflow, with the ones of its user tasks where they are wanted.
   *
   * @param workflow The workflow as the simulator holds it
   * @param userTasks The user tasks whose entries are wanted as well
   * @return The entries, in no order
   */
  public List<HistoryEntry> of(
      final Workflow workflow,
      final Collection<UserTask> userTasks) {

    final var record = new Record(
        HistoryEntity.WORKFLOW, workflow.getId(), workflow.getWorkflowModuleId(), workflow.getCreatedAt(), workflow
            .getEndedAt());

    final var entries = new ArrayList<HistoryEntry>();
    entries.add(created(record, workflow.getTitle()));
    entries.add(record.entry(6, HistoryEvent.NOTE_SET, by(user(0)), new HistoryChange("note")
        .after(workflow.getNote() == null ? "Made up by the dev shell simulator" : workflow.getNote())));
    entries.add(changed(record));
    addSuspensionAndEnd(
        entries, record, workflow.getSuspendedAt(), workflow.getSuspendedBy(), workflow
            .getEndReason() == null ? null : workflow.getEndReason().name(),
        idOf(workflow.getInitiator()));
    entries.addAll(addedTo(HistoryEntity.WORKFLOW, workflow.getId()));
    userTasks.forEach(userTask -> entries.addAll(of(userTask)));
    return entries;

  }

  /**
   * One page of the entries, the newest first, as the cockpit answers it.
   *
   * @param entries The entries, in any order
   * @param pageNumber The number of the page, starting at 0
   * @param pageSize How many entries a page holds
   * @return The page, or {@code null} for a page which cannot be. The cockpit answers 400 then.
   */
  public History pageOf(
      final List<HistoryEntry> entries,
      final int pageNumber,
      final int pageSize) {

    if ((pageNumber < 0) || (pageSize < 1) || (pageSize > LARGEST_PAGE)) {
      return null;
    }
    final var page = entries
        .stream()
        .sorted(Comparator.comparing(HistoryEntry::getAt).thenComparing(HistoryEntry::getId).reversed())
        .skip((long) pageNumber * pageSize)
        .limit(pageSize)
        .toList();
    return new History()
        .serverTimestamp(OffsetDateTime.now())
        .page(new Page()
            .number(pageNumber)
            .size(pageSize)
            .totalElements((long) entries.size())
            .totalPages((entries.size() + pageSize - 1) / pageSize))
        .entries(page);

  }

  private static HistoryEntry created(
      final Record record,
      final Map<String, String> title) {

    final var changes = title == null
        ? List.<HistoryChange>of()
        : title
            .entrySet()
            .stream()
            .sorted(Map.Entry.comparingByKey())
            .map(text -> new HistoryChange("title."
                + text.getKey()).after(text.getValue()))
            .toList();
    return record.entry(0, HistoryEvent.CREATED, record.itsModule(null), changes.toArray(HistoryChange[]::new));

  }

  private HistoryEntry changed(
      final Record record) {

    return record.entry(8, HistoryEvent.CHANGED, record.itsModule(user(0)),
        new HistoryChange("comment").after("A comment, made up as well"),
        new HistoryChange("details").changed(true));

  }

  private static void addSuspensionAndEnd(
      final List<HistoryEntry> entries,
      final Record record,
      final OffsetDateTime suspendedAt,
      final String suspendedBy,
      final String endReason,
      final String endedBy) {

    if (suspendedAt != null) {
      entries.add(record.entry(9, HistoryEvent.SUSPENDED, record.itsModule(suspendedBy)).at(suspendedAt));
    }
    if (record.endedAt() != null) {
      entries.add(record.entry(10, HistoryEvent.ENDED, record.itsModule(endedBy), new HistoryChange("endReason")
          .after(endReason)).at(record.endedAt()));
    }

  }

  private String user(
      final int number) {

    final var users = properties.getUsers();
    return users.get(number % users.size()).getId();

  }

  private static HistoryActor by(
      final String userId) {

    return new HistoryActor(HistoryActorKind.USER).id(userId);

  }

  private static String idOf(
      final Person person) {

    return person == null ? null : person.getId();

  }

  /** The user task or the workflow the entries are about. */
  private record Record(
                        HistoryEntity entity,
                        String id,
                        String workflowModuleId,
                        OffsetDateTime createdAt,
                        OffsetDateTime endedAt) {

    /** So many minutes after the start, and never after the end. */
    private OffsetDateTime at(
        final int minutes) {

      final var start = createdAt == null ? OffsetDateTime.now().minus(Duration.ofHours(1)) : createdAt;
      final var moment = start.plusMinutes(minutes);
      return (endedAt != null) && moment.isAfter(endedAt) ? endedAt : moment;

    }

    private HistoryActor itsModule(
        final String initiator) {

      return new HistoryActor(HistoryActorKind.WORKFLOW_MODULE).id(workflowModuleId).initiator(initiator);

    }

    private HistoryEntry entry(
        final int number,
        final HistoryEvent what,
        final HistoryActor by,
        final HistoryChange... changes) {

      return new HistoryEntry()
          .id("%s/%02d".formatted(id, number))
          .entity(entity)
          .entityId(id)
          .at(at(number))
          .by(by)
          .what(what)
          .changes(List.of(changes));

    }

  }

}
