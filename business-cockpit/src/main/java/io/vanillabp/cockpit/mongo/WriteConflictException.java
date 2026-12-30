package io.vanillabp.cockpit.mongo;

import org.springframework.dao.ConcurrencyFailureException;

/**
 * A transaction of {@link CockpitTransactions} met another writer of the same document. Nothing of
 * it is stored, and the same change can go through later.
 */
public class WriteConflictException extends ConcurrencyFailureException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param cause What MongoDB answered
   */
  public WriteConflictException(
      final Throwable cause) {

    super("Somebody else changed the same document at the same time", cause);

  }

}
