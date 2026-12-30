package io.vanillabp.cockpit.extension.event;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An entry a workflow module adds to the history of a workflow or of a user task.
 * <p>
 * The texts are about a business case and may name people. {@link #toString()} leaves them out, so an
 * entry which ends up in a log line gives nothing away.
 *
 * @param eventId The id of the entry. The cockpit ignores an id it has already, so an entry which is
 *          sent twice is shown once.
 * @param workflowModuleId The workflow module which adds the entry
 * @param workflowId The BPMS' own identifier of the workflow, also for an entry about a user task
 * @param userTaskId The user task the entry is about, or <code>null</code> for one about the workflow
 * @param timestamp When the workflow module added it. The cockpit sorts the history by it, so it is
 *          later than the time of every entry and report the application made before
 * @param texts What happened, as a text per language
 * @param userId The user who caused it, or <code>null</code> where the application named nobody
 * @param source The instance of the workflow module which added it
 */
public record HistoryEntryEvent(
                                String eventId,
                                String workflowModuleId,
                                String workflowId,
                                String userTaskId,
                                OffsetDateTime timestamp,
                                Map<String, String> texts,
                                String userId,
                                String source) {

  /**
   * Takes a copy of the texts, so the application may change its own map afterwards.
   */
  public HistoryEntryEvent {
    texts = texts == null ? Map.of() : new LinkedHashMap<>(texts);
  }

  /**
   * The same entry for another workflow of the same aggregate, or for the workflow which was not
   * known when the entry was planned.
   *
   * @param eventId The id of the entry for that workflow
   * @param workflowId The workflow
   * @return The entry
   */
  public HistoryEntryEvent forWorkflow(
      final String eventId,
      final String workflowId) {

    return new HistoryEntryEvent(
        eventId, workflowModuleId, workflowId, userTaskId, timestamp, texts, userId, source);

  }

  /**
   * What the entry is about, for a log line or a message.
   *
   * @return The user task or the workflow with its id
   */
  public String describedSubject() {

    return userTaskId != null
        ? "user task '%s'".formatted(userTaskId)
        : "workflow '%s'".formatted(workflowId);

  }

  @Override
  public String toString() {

    return "HistoryEntryEvent[%s about %s]".formatted(eventId, describedSubject());

  }

}
