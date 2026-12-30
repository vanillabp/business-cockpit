package io.vanillabp.cockpit.bpms.kafka;

import io.vanillabp.cockpit.bpms.api.protobuf.v1.HistoryEntryAddedEvent;
import io.vanillabp.cockpit.history.HistoryService;
import io.vanillabp.cockpit.history.model.HistoryActor;
import io.vanillabp.cockpit.util.protobuf.ProtobufHelper;

/**
 * An entry a workflow module adds to the history, read from Kafka. It comes on the topic of the user
 * tasks or on the one of the workflows, so both listeners store it this way.
 */
final class AddedHistoryEntry {

  private AddedHistoryEntry() {
  }

  /**
   * Stores the entry.
   *
   * @param history Stores the entries of the history
   * @param event The entry as it was reported
   * @throws ReportNotStoredException if the same report can go through when it comes again
   */
  static void storeIn(
      final HistoryService history,
      final HistoryEntryAddedEvent event) {

    RepeatUntilStored.storedOrThrow(history.add(
        event.getId(),
        event.hasUserTaskId() ? event.getUserTaskId() : null,
        event.getWorkflowId(),
        HistoryActor.workflowModule(
            event.getWorkflowModuleId(), event.hasInitiator() ? event.getInitiator() : null),
        ProtobufHelper.map(event.getTimestamp()),
        event.getTextsMap()));

  }

}
