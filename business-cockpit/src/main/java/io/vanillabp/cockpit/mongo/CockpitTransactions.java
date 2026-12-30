package io.vanillabp.cockpit.mongo;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.mongodb.MongoException;
import com.mongodb.ReadPreference;
import com.mongodb.TransactionOptions;
import com.mongodb.WriteConcern;

/**
 * Transactions of MongoDB for the few places where the cockpit writes two documents which belong
 * together.
 * <p>
 * The transaction manager lives in here and is no bean. The cockpit also runs inside applications
 * which have a transaction manager of their own, one for JPA for example. A second one in the
 * context would make {@code @Transactional} of that application ambiguous, or would keep Spring
 * Boot from creating the application's own. The {@code MongoTemplate} of the cockpit and its
 * repositories join the transaction all the same, because it is bound to the thread by the
 * database factory they share. A transaction the application runs with another manager is suspended
 * meanwhile and goes on afterwards.
 * <p>
 * MongoDB does not wait for another writer of the same document inside a transaction. It ends the
 * transaction at once with a write conflict. So whoever writes in one also says what is to be done
 * again, see {@link #againOnAWriteConflict(Supplier)}.
 */
public class CockpitTransactions {

  /**
   * How often a change is made at most. The pauses between them add up to about half a second, and
   * a transaction of the cockpit takes a few milliseconds.
   */
  static final int ATTEMPTS = 10;

  private static final long LONGEST_PAUSE_MILLIS = 100;

  private final MongoDatabaseFactory mongoDbFactory;

  private final TransactionTemplate transaction;

  /**
   * Creates the transactions of one database.
   *
   * @param mongoDbFactory The factory the {@code MongoTemplate} of the cockpit uses
   * @param writeConcern What the commit waits for, or {@code null} for the write concern of the
   *        connection. MongoDB ignores the write concern of a single write inside a transaction.
   */
  public CockpitTransactions(
      final MongoDatabaseFactory mongoDbFactory,
      final WriteConcern writeConcern) {

    this.mongoDbFactory = mongoDbFactory;

    // MongoDB refuses a transaction which reads from a secondary, and the connection string may
    // ask for that
    final var options = TransactionOptions.builder().readPreference(ReadPreference.primary());
    if (writeConcern != null) {
      options.writeConcern(writeConcern);
    }
    this.transaction = new TransactionTemplate(
        new MongoTransactionManager(mongoDbFactory, options.build()));

  }

  /**
   * Runs writes in one transaction. If one of them fails, none of them is stored.
   *
   * @param <R> The type of the result
   * @param writes The writes. Everything they read and write through the cockpit's
   *        {@code MongoTemplate} belongs to the transaction.
   * @return What the writes return
   * @throws WriteConflictException if somebody else changed one of the documents at the same time.
   *         Nothing is stored then.
   */
  public <R> R inOneTransaction(
      final Supplier<R> writes) {

    try {
      return transaction.execute(status -> writes.get());
    } catch (RuntimeException e) {
      if (canGoThroughLater(e) && !(e instanceof WriteConflictException)) {
        throw new WriteConflictException(e);
      }
      throw e;
    }

  }

  /**
   * Makes a change again if its transaction met another writer, after a short pause. The change has
   * to read what it changes itself, so each attempt works on what is stored by then.
   * <p>
   * A change which runs inside a transaction of the application on the same database runs once. The
   * conflict has ended that transaction as well, and only the application can begin a new one.
   *
   * @param <R> The type of the result
   * @param readChangeAndWrite The whole change
   * @return What the change returns
   * @throws WriteConflictException if the last attempt met another writer as well
   */
  public <R> R againOnAWriteConflict(
      final Supplier<R> readChangeAndWrite) {

    if (TransactionSynchronizationManager.hasResource(mongoDbFactory)) {
      return readChangeAndWrite.get();
    }
    for (int attempt = 1; true; attempt++) {
      try {
        return readChangeAndWrite.get();
      } catch (WriteConflictException e) {
        if (attempt == ATTEMPTS) {
          throw e;
        }
        pauseBefore(attempt + 1, e);
      }
    }

  }

  /** Random, so that two writers which met do not meet again. */
  private static void pauseBefore(
      final int attempt,
      final WriteConflictException conflict) {

    final var longest = Math.min(LONGEST_PAUSE_MILLIS, 1L << attempt);
    try {
      Thread.sleep(ThreadLocalRandom.current().nextLong(1, longest + 1));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw conflict;
    }

  }

  /**
   * MongoDB marks a failure after which nothing of the transaction is stored and the same writes can
   * go through. A commit nobody knows the outcome of carries another mark, and it is not repeated
   * here: it may have been stored.
   */
  private static boolean canGoThroughLater(
      final Throwable failure) {

    for (var cause = failure; cause != null; cause = cause.getCause()) {
      if ((cause instanceof MongoException mongo) && mongo.hasErrorLabel(
          MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)) {
        return true;
      }
    }
    return false;

  }

}
