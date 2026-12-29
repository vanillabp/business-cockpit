package io.vanillabp.cockpit.extension.quarkus.it;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.quarkus.arc.Arc;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.vanillabp.bpmsdouble.DummyTaskAwarenessSource;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * The BPMS double holds every workflow the test starts. The election reads this when the
 * application asks which BPMS runs the workflow of a workflow aggregate.
 */
@ApplicationScoped
public class TestWorkflowAwareness implements DummyTaskAwarenessSource {

  @Override
  public WorkflowAwareness awarenessOfTask(
      final String adapterId,
      final Object workflowAggregateId,
      final String taskId) {

    return WorkflowAwareness.ACTIVE;

  }

  /** Per workflow, whether each question came with a request context and without a transaction. */
  private final Map<String, Boolean> askedAsItShould = new ConcurrentHashMap<>();

  @Override
  public WorkflowAwareness awarenessOfWorkflow(
      final String adapterId,
      final Object workflowAggregateId) {

    askedAsItShould.merge(
        workflowAggregateId.toString(), Arc.container().requestContext().isActive() && !QuarkusTransaction
            .isActive(),
        Boolean::logicalAnd);
    return WorkflowAwareness.ACTIVE;

  }

  /**
   * How the BPMS was asked about a workflow.
   *
   * @param workflowAggregateId The aggregate of the workflow
   * @return Whether each question came with a request context and without a transaction, or
   *         {@code null} if nobody asked
   */
  public Boolean askedWithARequestContextAndWithoutATransaction(
      final String workflowAggregateId) {

    return askedAsItShould.get(workflowAggregateId);

  }

}
