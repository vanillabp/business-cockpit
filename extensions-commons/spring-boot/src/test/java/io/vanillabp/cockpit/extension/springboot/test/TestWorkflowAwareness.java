package io.vanillabp.cockpit.extension.springboot.test;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.vanillabp.bpmsdouble.DummyTaskAwarenessSource;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;

/**
 * The BPMS double holds every workflow the test starts. The election reads this when the
 * application asks which BPMS holds the workflow of a workflow aggregate. It writes down whether it
 * was asked inside a transaction, because a BPMS may be slow to answer.
 */
public class TestWorkflowAwareness implements DummyTaskAwarenessSource {

  private final Map<String, Boolean> askedInATransaction = new ConcurrentHashMap<>();

  @Override
  public WorkflowAwareness awarenessOfTask(
      final String adapterId,
      final Object workflowAggregateId,
      final String taskId) {

    return WorkflowAwareness.ACTIVE;

  }

  @Override
  public WorkflowAwareness awarenessOfWorkflow(
      final String adapterId,
      final Object workflowAggregateId) {

    askedInATransaction.merge(
        workflowAggregateId.toString(), TransactionSynchronizationManager
            .isActualTransactionActive(),
        Boolean::logicalOr);
    return WorkflowAwareness.ACTIVE;

  }

  /**
   * How the BPMS was asked about a workflow.
   *
   * @param workflowAggregateId The aggregate of the workflow
   * @return Whether it was ever asked inside a transaction, or {@code null} if nobody asked
   */
  public Boolean askedInATransaction(
      final String workflowAggregateId) {

    return askedInATransaction.get(workflowAggregateId);

  }

}
