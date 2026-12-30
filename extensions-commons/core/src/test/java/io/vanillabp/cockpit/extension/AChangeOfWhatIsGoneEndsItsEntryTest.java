package io.vanillabp.cockpit.extension;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.cockpit.extension.config.BusinessCockpitConfiguration;
import io.vanillabp.cockpit.extension.outbox.BusinessCockpitOperations;
import io.vanillabp.cockpit.extension.outbox.BusinessCockpitOutbox;
import io.vanillabp.cockpit.extension.spi.BusinessCockpitBpmsBridge;
import io.vanillabp.cockpit.extension.templating.Templating;
import io.vanillabp.cockpit.extension.transport.BusinessCockpitTransport;
import io.vanillabp.integration.extension.spi.election.WorkflowElection;
import io.vanillabp.integration.extension.spi.handler.ExtensionHandlers;
import io.vanillabp.integration.extension.spi.resolver.TransactionRunnerResolver;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseOperationRegistry;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.PhaseTwoPermanentFailure;
import io.vanillabp.integration.spi.PhaseTwoRetryLater;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A BPMS may remove the history of an ended workflow. A change of such a workflow can never be
 * resolved. A BPMS half which knows that says so, and the entry ends without a report. A half which
 * cannot tell leaves everything as it was: the entry waits and is blocked in the end.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AChangeOfWhatIsGoneEndsItsEntryTest {

  private static final Duration INSIDE_THE_WINDOW = Duration.ofMinutes(1);

  private static final Duration AFTER_THE_WINDOW = Duration.ofMinutes(11);

  private static final String WHY = "its history was removed";

  private final BusinessCockpitBpmsBridge bridge = mock(BusinessCockpitBpmsBridge.class);

  private final BusinessCockpitTransport transport = mock(BusinessCockpitTransport.class);

  private final PhaseOperationRegistry operations = new PhaseOperationRegistry();

  @BeforeEach
  public void aHalfWhichNamesNothing() {

    when(bridge.adapterId()).thenReturn("c8");
    when(bridge.workflowsOfAggregate(anyString(), anyString(), anyString())).thenReturn(List.of());
    when(bridge.userTaskOfAggregate(anyString(), anyString(), anyString(), anyString())).thenReturn(Optional.empty());

    final var transactions = mock(TransactionRunner.class);
    when(transactions.requireTransaction(any()))
        .thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
    final var transactionRunners = mock(TransactionRunnerResolver.class);
    when(transactionRunners.resolveFor(any())).thenReturn(transactions);
    final var handlers = mock(ExtensionHandlers.class);
    when(handlers.workflowAggregateOf(anyString(), anyString())).thenReturn(Optional.empty());
    new BusinessCockpitExtension(
        mock(BusinessCockpitConfiguration.class), transport, List.of(bridge), List
            .of(), handlers, Templating
                .none(), mock(BusinessCockpitOutbox.class), transactionRunners, () -> mock(WorkflowElection.class))
        .registerOperations(operations);

  }

  @Test
  @DisplayName("A change of a workflow which is gone ends without a report, and one warning says what was dropped and why")
  public void aChangeOfAWorkflowWhichIsGoneEnds(
      final CapturedOutput output) {

    when(bridge.whyTheWorkflowIsGone("module", "Process", "4711", false)).thenReturn(Optional.of(WHY));

    assertDoesNotThrow(() -> dispatchTheChangeOfTheWorkflow(INSIDE_THE_WINDOW));

    verifyNoInteractions(transport);
    theWarningNames(output, "the change of aggregate '4711' of 'module/Process'");

  }

  @Test
  @DisplayName("A change of a user task which is gone ends the same way")
  public void aChangeOfAUserTaskWhichIsGoneEnds(
      final CapturedOutput output) {

    when(bridge.whyTheUserTaskIsGone(any())).thenReturn(Optional.of(WHY));

    assertDoesNotThrow(() -> dispatchTheChangeOfTheUserTask(INSIDE_THE_WINDOW));

    verifyNoInteractions(transport);
    theWarningNames(output, "the change of user task '42' of aggregate '4711' of 'module/Process'");

  }

  @Test
  @DisplayName("The half is told when the wait is over")
  public void theHalfIsToldThatTheWaitIsOver() {

    when(bridge.whyTheWorkflowIsGone(anyString(), anyString(), anyString(), eq(true))).thenReturn(Optional.of(WHY));

    assertThrows(PhaseTwoRetryLater.class, () -> dispatchTheChangeOfTheWorkflow(INSIDE_THE_WINDOW));
    assertDoesNotThrow(() -> dispatchTheChangeOfTheWorkflow(AFTER_THE_WINDOW));

  }

  @Test
  @DisplayName("A change of this moment does not ask, because the BPMS is only a moment behind most of the time")
  public void aChangeOfThisMomentDoesNotAsk() {

    assertThrows(PhaseTwoRetryLater.class, () -> dispatchTheChangeOfTheWorkflow(Duration.ZERO));

    verify(bridge, never()).whyTheWorkflowIsGone(any(), any(), any(), anyBoolean());

  }

  @Test
  @DisplayName("A half which cannot tell keeps the entry waiting, and blocks it after the window")
  public void aHalfWhichCannotTellChangesNothing(
      final CapturedOutput output) {

    when(bridge.whyTheWorkflowIsGone(any(), any(), any(), anyBoolean())).thenCallRealMethod();
    when(bridge.whyTheUserTaskIsGone(any())).thenCallRealMethod();

    assertThrows(PhaseTwoRetryLater.class, () -> dispatchTheChangeOfTheWorkflow(INSIDE_THE_WINDOW));
    assertThrows(PhaseTwoRetryLater.class, () -> dispatchTheChangeOfTheUserTask(INSIDE_THE_WINDOW));
    assertThrows(PhaseTwoPermanentFailure.class, () -> dispatchTheChangeOfTheWorkflow(AFTER_THE_WINDOW));
    assertThrows(PhaseTwoPermanentFailure.class, () -> dispatchTheChangeOfTheUserTask(AFTER_THE_WINDOW));
    assertFalse(output.getAllOfThisTest().contains("Dropping"));

  }

  private static void theWarningNames(
      final CapturedOutput output,
      final String change) {

    final var warnings = output
        .getAllOfThisTest()
        .lines()
        .filter(line -> line.contains("WARN"))
        .toList();
    assertTrue(
        (warnings.size() == 1) && warnings.getFirst().contains("Dropping "
            + change) && warnings.getFirst().contains(WHY),
        warnings.toString());

  }

  private void dispatchTheChangeOfTheWorkflow(
      final Duration waited) {

    dispatch(BusinessCockpitOperations.publishWorkflowEvent(), Map.of(), waited);

  }

  private void dispatchTheChangeOfTheUserTask(
      final Duration waited) {

    dispatch(
        BusinessCockpitOperations.publishUserTaskEvent(),
        Map.of(BusinessCockpitOperations.ARG_USER_TASK_ID, "42"), waited);

  }

  private void dispatch(
      final PhaseOperation operation,
      final Map<String, String> whatItNames,
      final Duration waited) {

    final var args = new LinkedHashMap<>(whatItNames);
    args.put(BusinessCockpitOperations.ARG_EVENT_KIND, "UPDATED");
    args.put(BusinessCockpitOperations.ARG_EVENT_ID, "event-1");
    args.put(BusinessCockpitOperations.ARG_TIMESTAMP, OffsetDateTime.now().minus(waited).toString());
    args.put(BusinessCockpitOperations.ARG_RESOLVED_WHEN_DISPATCHED, "true");
    operations
        .dispatchFor(operation.name())
        .orElseThrow()
        .dispatch(PhaseTwoCall.of(operation, "module", "Process", "4711", "c8", args),
            // the outbox does not count an entry which came back with a PhaseTwoRetryLater
            false);

  }

}
