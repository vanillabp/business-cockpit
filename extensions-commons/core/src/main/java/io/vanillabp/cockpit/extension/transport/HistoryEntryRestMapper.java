package io.vanillabp.cockpit.extension.transport;

import io.vanillabp.cockpit.bpms.api.v1_1.HistoryEntryAddedEvent;
import io.vanillabp.cockpit.extension.event.HistoryEntryEvent;

/**
 * Turns an entry of the history into the payload of the cockpit's BPMS API.
 */
public final class HistoryEntryRestMapper {

  private HistoryEntryRestMapper() {
  }

  /**
   * Turns an entry into the message the generated client sends.
   *
   * @param event The entry
   * @return What the cockpit's API is sent
   */
  public static HistoryEntryAddedEvent map(
      final HistoryEntryEvent event) {

    final var dto = new HistoryEntryAddedEvent();
    dto.setId(event.eventId());
    dto.setWorkflowModuleId(event.workflowModuleId());
    dto.setWorkflowId(event.workflowId());
    dto.setUserTaskId(event.userTaskId());
    dto.setTimestamp(event.timestamp());
    dto.setTexts(event.texts());
    dto.setInitiator(event.userId());
    dto.setSource(event.source());
    return dto;

  }

}
