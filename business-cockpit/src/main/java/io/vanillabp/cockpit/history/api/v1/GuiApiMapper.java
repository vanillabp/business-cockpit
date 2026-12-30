package io.vanillabp.cockpit.history.api.v1;

import java.time.OffsetDateTime;
import java.util.List;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.springframework.data.domain.Page;

import io.vanillabp.cockpit.gui.api.v1.History;
import io.vanillabp.cockpit.gui.api.v1.HistoryEntity;
import io.vanillabp.cockpit.gui.api.v1.HistoryEntry;
import io.vanillabp.cockpit.mapstruct.NoMappingMethod;

/**
 * Turns stored entries of the history into what the GUI API answers.
 */
@Mapper(implementationName = "HistoryGuiApiMapperImpl")
public abstract class GuiApiMapper {

  /**
   * Used by the implementation MapStruct writes.
   */
  public GuiApiMapper() {

  }

  /**
   * One page of the history, as the GUI API answers it.
   *
   * @param data The page of stored entries
   * @param timestamp The time of the server when the page was read
   * @return The page as the GUI API answers it
   */
  @Mapping(target = "page.number", source = "data.number")
  @Mapping(target = "page.size", source = "data.size")
  @Mapping(target = "page.totalPages", source = "data.totalPages")
  @Mapping(target = "page.totalElements", source = "data.totalElements")
  @Mapping(target = "entries", expression = "java(toApi(data.getContent()))")
  @Mapping(target = "serverTimestamp", source = "timestamp")
  public abstract History toApi(
      Page<io.vanillabp.cockpit.history.model.HistoryEntry> data,
      OffsetDateTime timestamp);

  /**
   * Turns stored entries into entries of the GUI API.
   *
   * @param entries The stored entries
   * @return The entries of the GUI API
   */
  public abstract List<HistoryEntry> toApi(
      List<io.vanillabp.cockpit.history.model.HistoryEntry> entries);

  /**
   * Turns one stored entry into an entry of the GUI API.
   *
   * @param entry The stored entry
   * @return The entry of the GUI API
   */
  @Mapping(target = "entity", expression = "java(entityOf(entry))")
  public abstract HistoryEntry toApi(
      io.vanillabp.cockpit.history.model.HistoryEntry entry);

  /**
   * What the entry is about, by the name the update stream uses for it as well.
   *
   * @param entry The stored entry
   * @return A user task or a workflow
   */
  @NoMappingMethod
  protected HistoryEntity entityOf(
      final io.vanillabp.cockpit.history.model.HistoryEntry entry) {

    return io.vanillabp.cockpit.history.model.HistoryEntry.USER_TASK.equals(entry.getEntity())
        ? HistoryEntity.fromValue("UserTask")
        : HistoryEntity.fromValue("Workflow");

  }

}
