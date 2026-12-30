package io.vanillabp.cockpit.history;

import static io.vanillabp.cockpit.history.model.HistoryEntry.USER_TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.bson.Document;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.mongodb.WriteConcern;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import io.vanillabp.cockpit.history.model.HistoryEntry;
import io.vanillabp.cockpit.mongo.CockpitTransactions;
import io.vanillabp.cockpit.mongo.WriteConflictException;
import io.vanillabp.cockpit.tasklist.UserTaskService;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A change and its entry in the history are one transaction of MongoDB. So a failed entry undoes the
 * change, and the transaction gets in the way of nobody: not of another writer of the same task,
 * and not of the transactions of an application the cockpit runs inside of.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
class AChangeAndItsEntryAreStoredTogetherTest extends HistoryTestBase {

  static Stream<Arguments> everyWayAChangeIsWritten() {

    return Stream.of(
        way("a task saved whole", tasks -> tasks.claimTask(EVERY_TASK, "task-1", person(PETRA))),
        way("several tasks saved whole", tasks -> tasks
            .assignTask(EVERY_TASK, List.of("task-1", "task-2"), person(PETRA))),
        way("a note", tasks -> tasks.setNote(EVERY_TASK, MARTIN, "task-1", "Call back")),
        way("the note of several tasks", tasks -> tasks
            .setNote(EVERY_TASK, MARTIN, List.of("task-1", "task-2"), "Call back")),
        way("a task given back", tasks -> tasks.unclaimTask(EVERY_TASK, MARTIN, "task-1", MARTIN)),
        way("several tasks given back", tasks -> tasks
            .unclaimTask(EVERY_TASK, MARTIN, List.of("task-1", "task-2"), MARTIN)));

  }

  private static Arguments way(
      final String name,
      final Consumer<UserTaskService> change) {

    return Arguments.of(Named.of(name, change));

  }

  private List<Document> twoTasksOfMartin() {

    List.of("task-1", "task-2").forEach(this::aTaskWithoutAHistory);
    tasks.claimTask(EVERY_TASK, List.of("task-1", "task-2"), person(MARTIN));
    return storedTasks();

  }

  private List<Document> storedTasks() {

    return mongoTemplate.getCollection("usertask").find().into(new ArrayList<>());

  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("everyWayAChangeIsWritten")
  void aFailedEntryUndoesTheChange(
      final Consumer<UserTaskService> change) {

    final var before = twoTasksOfMartin();
    noEntryCanBeWritten();

    assertThatThrownBy(() -> change.accept(tasks)).isInstanceOf(RuntimeException.class);

    assertThat(storedTasks()).isEqualTo(before);

  }

  /**
   * Another transaction has written the task and is not done yet. MongoDB ends the change of the
   * user at once then, instead of waiting. The change is made again until the other one is done, so
   * the user gets no error, and nothing of the two is lost.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("everyWayAChangeIsWritten")
  void aChangeWhichMeetsAnotherWriterIsMadeAgain(
      final Consumer<UserTaskService> change) throws Exception {

    twoTasksOfMartin();
    final var entriesBefore = historyOf(USER_TASK, "task-1").size();
    final var written = new CountDownLatch(1);

    final var theOther = CompletableFuture.runAsync(() -> {
      try (var session = mongoClient.startSession()) {
        session.startTransaction();
        mongoTemplate
            .getCollection("usertask")
            .updateOne(session, Filters.eq("_id", "task-1"), Updates.combine(
                Updates.set("comment", "by the other one"), Updates.inc("version", 1)));
        written.countDown();
        Thread.sleep(60);
        session.commitTransaction();
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    });
    assertThat(written.await(20, TimeUnit.SECONDS)).isTrue();
    change.accept(tasks);
    theOther.get(20, TimeUnit.SECONDS);

    assertThat(historyOf(USER_TASK, "task-1")).hasSize(entriesBefore + 1);
    assertThat(tasks.getUserTask("task-1").getComment()).isEqualTo("by the other one");

  }

  /** The other writer never ends, so there is a last attempt, and the user gets an error. */
  @Test
  void aChangeIsNotMadeAgainForEver() {

    twoTasksOfMartin();
    try (var session = mongoClient.startSession()) {
      session.startTransaction();
      mongoTemplate
          .getCollection("usertask")
          .updateOne(session, Filters.eq("_id", "task-1"), Updates.inc("version", 1));

      assertThatThrownBy(() -> tasks.claimTask(EVERY_TASK, "task-1", person(PETRA)))
          .isInstanceOf(WriteConflictException.class);

      session.abortTransaction();
    }
    assertThat(tasks.getUserTask("task-1").getAssignee().getId()).isEqualTo(MARTIN);

  }

  /**
   * The application calls the cockpit inside a transaction of its own, one of JPA for example. The
   * change of the cockpit is stored on its own, as it always was. The transaction of the application
   * goes on afterwards with everything it registered, whatever becomes of it.
   */
  @Test
  void aTransactionOfTheApplicationIsLeftAlone() {

    aTaskWithoutAHistory("task-1");
    final var ofTheApplication = new TransactionsOfTheApplication();
    final var completed = new ArrayList<Integer>();

    new TransactionTemplate(ofTheApplication).executeWithoutResult(status -> {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

        @Override
        public void afterCompletion(
            final int outcome) {

          completed.add(outcome);

        }

      });
      tasks.claimTask(EVERY_TASK, "task-1", person(PETRA));
      assertThat(completed).as("the application's transaction is still running").isEmpty();
      assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
      status.setRollbackOnly();
    });

    assertThat(ofTheApplication.outcomes).containsExactly("rolled back");
    assertThat(completed).containsExactly(TransactionSynchronization.STATUS_ROLLED_BACK);
    assertThat(tasks.getUserTask("task-1").getAssignee().getId()).isEqualTo(PETRA);
    assertThat(historyOf(USER_TASK, "task-1")).hasSize(1);

  }

  /**
   * The application runs a MongoDB transaction of its own on the same database. The writes of the
   * cockpit always joined such a transaction, and so do the change and its entry.
   */
  @Test
  void aMongoDbTransactionOfTheApplicationIsJoined() {

    aTaskWithoutAHistory("task-1");
    final var ofTheApplication = new TransactionTemplate(
        new MongoTransactionManager(mongoTemplate.getMongoDatabaseFactory()));

    ofTheApplication.executeWithoutResult(status -> {
      tasks.claimTask(EVERY_TASK, "task-1", person(PETRA));
      status.setRollbackOnly();
    });
    assertThat(tasks.getUserTask("task-1").getAssignee()).isNull();
    assertThat(numberOfEntries()).isZero();

    ofTheApplication.executeWithoutResult(status -> tasks.claimTask(EVERY_TASK, "task-1", person(PETRA)));
    assertThat(tasks.getUserTask("task-1").getAssignee().getId()).isEqualTo(PETRA);
    assertThat(numberOfEntries()).isEqualTo(1);

  }

  /**
   * MongoDB ignores the write concern of a single write inside a transaction, so the commit has to
   * carry it. A concern no node can meet shows that it does.
   */
  @Test
  void theCommitWaitsForTheWriteConcernOfTheCockpit() {

    final var threeNodes = new CockpitTransactions(
        mongoTemplate.getMongoDatabaseFactory(), new WriteConcern(3).withWTimeout(200, TimeUnit.MILLISECONDS));

    assertThatThrownBy(() -> threeNodes.inOneTransaction(() -> aTaskWithoutAHistory("task-1")))
        .isNotInstanceOf(WriteConflictException.class)
        .hasStackTraceContaining("WriteConcern");

  }

  /** Azure Cosmos DB for MongoDB has no transaction over two collections. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("everyWayAChangeIsWritten")
  void withoutTransactionsAFailedEntryIsAWarningAndTheChangeStays(
      final Consumer<UserTaskService> change,
      final CapturedOutput output) {

    wireWith(HistoryForTests.withoutTransactions(mongoTemplate));
    final var before = twoTasksOfMartin();
    noEntryCanBeWritten();

    change.accept(tasks);

    assertThat(storedTasks()).isNotEqualTo(before);
    assertThat(output.getAll())
        .contains("The history of usertask 'task-1' misses an entry")
        .doesNotContain("Call back");

  }

  @Test
  void withoutTransactionsAChangeAndItsEntryAreBothStored() {

    wireWith(HistoryForTests.withoutTransactions(mongoTemplate));
    aTaskWithoutAHistory("task-1");

    tasks.setFollowUpDate(EVERY_TASK, "task-1", OffsetDateTime.parse("2027-01-10T08:00:00Z"));

    assertThat(tasks.getUserTask("task-1").getFollowUpDate()).isNotNull();
    assertThat(historyOf(USER_TASK, "task-1")).extracting(HistoryEntry::getEntityId).containsExactly("task-1");

  }

  /** Stands for the transaction manager of the application, which knows nothing about MongoDB. */
  private static final class TransactionsOfTheApplication extends AbstractPlatformTransactionManager {

    private static final long serialVersionUID = 1L;

    private final List<String> outcomes = new ArrayList<>();

    @Override
    protected Object doGetTransaction() {

      return new Object();

    }

    @Override
    protected void doBegin(
        final Object transaction,
        final TransactionDefinition definition) {
    }

    @Override
    protected void doCommit(
        final DefaultTransactionStatus status) {

      outcomes.add("committed");

    }

    @Override
    protected void doRollback(
        final DefaultTransactionStatus status) {

      outcomes.add("rolled back");

    }

  }

}
