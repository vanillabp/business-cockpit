package io.vanillabp.cockpit.history;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import io.vanillabp.cockpit.history.model.HistoryChange;
import io.vanillabp.cockpit.history.model.WhatHappened;
import io.vanillabp.cockpit.tasklist.model.UserTask;
import io.vanillabp.cockpit.users.model.Group;
import io.vanillabp.cockpit.users.model.Person;
import io.vanillabp.cockpit.workflowlist.model.Workflow;

/**
 * Which fields of a user task or a case the history records, and how it compares them. This is the
 * one place which decides it. A field which is not named here never reaches the history.
 * <p>
 * An instance holds the fields as they were at one moment. A report is laid onto the stored record
 * in place, so the state before has to be taken first.
 */
public final class RecordedFields {

  /** The assignee. In: it says who works on the task. */
  private static final String ASSIGNEE = "assignee";

  /** The candidates. In: they say who was asked to work on the task. */
  private static final String CANDIDATE_USERS = "candidateUsers";

  private static final String CANDIDATE_GROUPS = "candidateGroups";

  /** Who may open a case. In: it is for a case what the candidates are for a task. */
  private static final String ACCESSIBLE_TO_USERS = "accessibleToUsers";

  private static final String ACCESSIBLE_TO_GROUPS = "accessibleToGroups";

  private static final String FOLLOW_UP_DATE = "followUpDate";

  /** The note. In for the user who writes it. A report never carries it. */
  private static final String NOTE = "note";

  /**
   * The business data. In only as "it changed". The content can be large and sensitive, and the
   * workflow module keeps it.
   */
  private static final String DETAILS = "details";

  /** Why the record ended. In for an end only, because nothing else sets it. */
  private static final String END_REASON = "endReason";

  /**
   * What a report which creates or changes a record is recorded with: what a user reads in the list
   * and the detail, the texts, the people and the dates.
   * <p>
   * These fields of a user task and a case stay out:
   * <ul>
   * <li>{@code detailsFulltextSearch}, a copy of the business data,</li>
   * <li>{@code excludedCandidateUsers} and {@code admittedUsers}, because the GUI API shows them to
   * nobody, and the history is read by everybody who sees the record,</li>
   * <li>{@code createdAt}, {@code endedAt}, {@code suspendedAt} and {@code suspendedBy}, because the
   * entry itself says what happened, when and by whom,</li>
   * <li>{@code readBy}, because reading is no change,</li>
   * <li>the technical fields, like the ids of the BPMN process, the address of the user interface
   * and the version. They mean nothing to a user.</li>
   * </ul>
   */
  private static final Set<String> OF_A_REPORT = Set.of(
      "title", "comment", ASSIGNEE, CANDIDATE_USERS, CANDIDATE_GROUPS, ACCESSIBLE_TO_USERS, ACCESSIBLE_TO_GROUPS,
      "dueDate", FOLLOW_UP_DATE, DETAILS);

  private static final Map<WhatHappened, Set<String>> ALLOWED = new EnumMap<>(Map.ofEntries(
      Map.entry(WhatHappened.CLAIMED, Set.of(ASSIGNEE)),
      Map.entry(WhatHappened.UNCLAIMED, Set.of(ASSIGNEE)),
      Map.entry(WhatHappened.ASSIGNED, Set.of(CANDIDATE_USERS)),
      Map.entry(WhatHappened.UNASSIGNED, Set.of(CANDIDATE_USERS)),
      Map.entry(WhatHappened.FOLLOW_UP_DATE_SET, Set.of(FOLLOW_UP_DATE)),
      Map.entry(WhatHappened.NOTE_SET, Set.of(NOTE)),
      Map.entry(WhatHappened.CREATED, OF_A_REPORT),
      Map.entry(WhatHappened.CHANGED, OF_A_REPORT),
      Map.entry(WhatHappened.ENDED, with(OF_A_REPORT, END_REASON)),
      // the entry says it all: who suspended or activated the process instance, and when
      Map.entry(WhatHappened.SUSPENDED, Set.of()),
      Map.entry(WhatHappened.ACTIVATED, Set.of()),
      Map.entry(WhatHappened.ADDED_BY_THE_WORKFLOW_MODULE, Set.of())));

  /** The fields which hold one text, already in the form the history stores. */
  private final Map<String, String> values = new LinkedHashMap<>();

  /** The fields which hold a text per language. */
  private final Map<String, Map<String, String>> translatedTexts = new LinkedHashMap<>();

  /** The fields which hold a list of people or groups, as their ids. */
  private final Map<String, Set<String>> lists = new LinkedHashMap<>();

  private final Map<String, Object> details = new LinkedHashMap<>();

  /** Whether there was no record at this moment. */
  private final boolean ofNothing;

  private RecordedFields(
      final boolean ofNothing) {

    this.ofNothing = ofNothing;

  }

  /**
   * Takes the fields of a user task as they are now.
   *
   * @param userTask The user task, or {@code null} for one which does not exist yet
   * @return Its fields
   */
  public static RecordedFields of(
      final UserTask userTask) {

    final var fields = new RecordedFields(userTask == null);
    if (userTask == null) {
      return fields;
    }
    fields.translatedTexts.put("title", copyOf(userTask.getTitle()));
    fields.values.put("comment", userTask.getComment());
    fields.values.put(ASSIGNEE, userTask.getAssignee() == null ? null : userTask.getAssignee().getId());
    fields.lists.put(CANDIDATE_USERS, idsOf(userTask.getCandidateUsers(), Person::getId));
    fields.lists.put(CANDIDATE_GROUPS, idsOf(userTask.getCandidateGroups(), Group::getId));
    fields.values.put("dueDate", moment(userTask.getDueDate()));
    fields.values.put(FOLLOW_UP_DATE, moment(userTask.getFollowUpDate()));
    fields.values.put(NOTE, userTask.getNote());
    fields.values.put(END_REASON, nameOf(userTask.getEndReason()));
    fields.takeDetails(userTask.getDetails());
    return fields;

  }

  /**
   * Takes the fields of a case as they are now.
   *
   * @param workflow The case, or {@code null} for one which does not exist yet
   * @return Its fields
   */
  public static RecordedFields of(
      final Workflow workflow) {

    final var fields = new RecordedFields(workflow == null);
    if (workflow == null) {
      return fields;
    }
    fields.translatedTexts.put("title", copyOf(workflow.getTitle()));
    fields.values.put("comment", workflow.getComment());
    fields.lists.put(ACCESSIBLE_TO_USERS, idsOf(workflow.getAccessibleToUsers(), Person::getId));
    fields.lists.put(ACCESSIBLE_TO_GROUPS, idsOf(workflow.getAccessibleToGroups(), Group::getId));
    fields.values.put(NOTE, workflow.getNote());
    fields.values.put(END_REASON, nameOf(workflow.getEndReason()));
    fields.takeDetails(workflow.getDetails());
    return fields;

  }

  private void takeDetails(
      final Map<String, Object> toBeTaken) {

    if (toBeTaken != null) {
      details.putAll(toBeTaken);
    }

  }

  /**
   * What changed between this moment and a later one, limited to the fields the kind of entry
   * records.
   *
   * @param after The fields at the later moment
   * @param what The kind of entry
   * @return One change per field which changed, or per language for a text
   */
  public List<HistoryChange> changesUntil(
      final RecordedFields after,
      final WhatHappened what) {

    final var allowed = ALLOWED.get(what);
    final var changes = new ArrayList<HistoryChange>();

    after.translatedTexts.forEach((
        field,
        texts) -> {
      if (allowed.contains(field)) {
        final var textsBefore = translatedTexts.getOrDefault(field, Map.of());
        languagesOf(textsBefore, texts).forEach(language -> addValue(
            changes, field
                + "."
                + language,
            textsBefore.get(language), texts.get(language)));
      }
    });
    after.values.forEach((
        field,
        value) -> {
      if (allowed.contains(field)) {
        addValue(changes, field, values.get(field), value);
      }
    });
    after.lists.forEach((
        field,
        ids) -> {
      if (allowed.contains(field)) {
        final var idsBefore = lists.getOrDefault(field, Set.of());
        final var added = without(ids, idsBefore);
        final var removed = without(idsBefore, ids);
        if (!added.isEmpty() || !removed.isEmpty()) {
          changes.add(HistoryChange.ofList(field, added, removed));
        }
      }
    });
    // a record which is new has business data which is new, and nobody has to be told
    if (allowed.contains(DETAILS) && !ofNothing && !sameContent(details, after.details)) {
      changes.add(HistoryChange.withoutContent(DETAILS));
    }
    return changes;

  }

  private static void addValue(
      final List<HistoryChange> changes,
      final String field,
      final String before,
      final String after) {

    if (!Objects.equals(before, after)) {
      changes.add(HistoryChange.ofValue(field, before, after));
    }

  }

  /**
   * Compares business data the way a reader does. What is read back from MongoDB is not always of
   * the type it was reported with: a number may come back as another class. So numbers are compared
   * by their value.
   */
  private static boolean sameContent(
      final Object one,
      final Object other) {

    if ((one instanceof Map<?, ?> first) && (other instanceof Map<?, ?> second)) {
      return first.keySet().equals(second.keySet()) && first
          .entrySet()
          .stream()
          .allMatch(entry -> sameContent(entry.getValue(), second.get(entry.getKey())));
    }
    if ((one instanceof Collection<?> first) && (other instanceof Collection<?> second)) {
      if (first.size() != second.size()) {
        return false;
      }
      final var others = second.iterator();
      return first.stream().allMatch(value -> sameContent(value, others.next()));
    }
    if ((one instanceof Number first) && (other instanceof Number second)) {
      return first.equals(second) || sameNumber(first, second);
    }
    return Objects.equals(one, other);

  }

  private static boolean sameNumber(
      final Number one,
      final Number other) {

    try {
      return new BigDecimal(one.toString()).compareTo(new BigDecimal(other.toString())) == 0;
    } catch (NumberFormatException e) {
      // a value like NaN, which only equals itself
      return false;
    }

  }

  private static Set<String> languagesOf(
      final Map<String, String> before,
      final Map<String, String> after) {

    final var languages = new TreeSet<>(before.keySet());
    languages.addAll(after.keySet());
    return languages;

  }

  private static List<String> without(
      final Set<String> ids,
      final Set<String> others) {

    return ids.stream().filter(id -> !others.contains(id)).toList();

  }

  private static Map<String, String> copyOf(
      final Map<String, String> texts) {

    return texts == null ? Map.of() : new LinkedHashMap<>(texts);

  }

  private static <T> Set<String> idsOf(
      final List<T> list,
      final Function<T, String> id) {

    final var ids = new LinkedHashSet<String>();
    if (list != null) {
      list.stream().map(id).filter(Objects::nonNull).forEach(ids::add);
    }
    return ids;

  }

  /**
   * MongoDB keeps milliseconds. A report with a finer time would otherwise differ from what is
   * stored about it. {@link OffsetDateTime#MAX} is how the cockpit stores a task without a due date.
   */
  private static String moment(
      final OffsetDateTime date) {

    return (date == null) || date.equals(OffsetDateTime.MAX)
        ? null
        : date.toInstant().truncatedTo(ChronoUnit.MILLIS).toString();

  }

  private static String nameOf(
      final Enum<?> value) {

    return value == null ? null : value.name();

  }

  private static Set<String> with(
      final Set<String> fields,
      final String oneMore) {

    final var all = new LinkedHashSet<>(fields);
    all.add(oneMore);
    return Set.copyOf(all);

  }

}
