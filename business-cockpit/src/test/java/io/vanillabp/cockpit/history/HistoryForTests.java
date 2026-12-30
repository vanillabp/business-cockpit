package io.vanillabp.cockpit.history;

import static org.mockito.Mockito.mock;

import org.springframework.data.mongodb.core.MongoTemplate;

import io.vanillabp.cockpit.mongo.MongoDbProperties;
import io.vanillabp.cockpit.mongo.MongoDbProperties.Mode;

/**
 * The history for a test which builds the services of the user tasks and the cases by hand.
 */
public final class HistoryForTests {

  private HistoryForTests() {
  }

  /**
   * A history which keeps nothing, for a test which is not about it. It also starts no
   * transaction, so the MongoDB of the test needs no replica set.
   */
  public static HistoryService whichKeepsNothing() {

    return withoutTransactions(mock(MongoTemplate.class));

  }

  /** The history as a cockpit on MongoDB has it. The MongoDB of the test has to be a replica set. */
  public static HistoryService of(
      final MongoTemplate mongoTemplate) {

    return new HistoryService(mongoTemplate, new MongoDbProperties());

  }

  /** The history as a cockpit on Azure Cosmos DB for MongoDB has it. */
  public static HistoryService withoutTransactions(
      final MongoTemplate mongoTemplate) {

    final var properties = new MongoDbProperties();
    properties.setMode(Mode.AZURE_COSMOS_MONGO_4_2);
    return new HistoryService(mongoTemplate, properties);

  }

}
