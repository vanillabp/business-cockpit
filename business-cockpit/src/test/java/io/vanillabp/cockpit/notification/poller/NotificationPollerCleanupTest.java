package io.vanillabp.cockpit.notification.poller;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import com.mongodb.client.result.DeleteResult;

import io.vanillabp.cockpit.notification.NotificationService;
import io.vanillabp.cockpit.notification.model.NotificationOutboxEntry;
import io.vanillabp.cockpit.notification.model.NotificationOutboxRepository;
import io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService;
import io.vanillabp.cockpit.tasklist.model.UserTaskRepository;
import io.vanillabp.cockpit.workflowmodules.GroupHierarchyService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

@ExtendWith(SuppressOutputExtension.class)
class NotificationPollerCleanupTest {

  @Test
  void runCleanup_removesSentAndDroppedEntriesOlderThanRetention() {
    final var mongoTemplate = mock(MongoTemplate.class);
    final var deleteResult = mock(DeleteResult.class);
    when(deleteResult.getDeletedCount()).thenReturn(3L);
    when(mongoTemplate.remove(any(Query.class), eq(NotificationOutboxEntry.class)))
        .thenReturn(deleteResult);

    final var poller = new NotificationPoller(
        mongoTemplate, mock(UserTaskRepository.class), mock(
            NotificationOutboxRepository.class), List
                .of(mock(NotificationService.class)), mock(
                    UserDirectoryService.class), new GroupHierarchyService(), 120, Duration
                        .ofHours(48), Duration.ofDays(90));

    poller.runCleanup();

    final ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
    verify(mongoTemplate).remove(query.capture(), eq(NotificationOutboxEntry.class));
    // only entries which were sent (sentAt set) or dropped (droppedAt set) before the threshold
    // are removed
    final var queryObject = query.getValue().getQueryObject();
    final var eitherOf = (List<?>) queryObject.get("$or");
    assertTrue(eitherOf != null && eitherOf.size() == 2, queryObject.toString());
    for (final var field : List.of("sentAt", "droppedAt")) {
      assertTrue(eitherOf
          .stream()
          .map(org.bson.Document.class::cast)
          .anyMatch(
              criteria -> criteria.containsKey(field) && ((org.bson.Document) criteria.get(field)).containsKey("$lt")),
          queryObject.toString());
    }
  }

}
