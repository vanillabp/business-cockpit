### A BPMS half may say that a workflow is gone, and then a change of it ends without a report

This entry narrows decision 43. That one reads every empty answer of a BPMS half at the dispatch as
"not written yet": the entry comes back for ten minutes and is blocked then. A BPMS may also have
removed the history of an ended workflow. The answer never changes in that case, and an operator had to
release an entry nobody could do anything about.

#### What is decided

- `BusinessCockpitBpmsBridge` has two more questions, `whyTheWorkflowIsGone` and `whyTheUserTaskIsGone`.
  The answer is the reason, as text for the log. The default is empty and means "I cannot tell", so a
  half which does not override them works as before. Decision 29 left room for such a question.
- The extension asks them after an empty answer, once the change is two seconds old. Before that it does
  not ask, because most of the time the BPMS is only a moment behind. It goes by the age and not by the
  outbox, which does not count an entry as attempted if it came back with `PhaseTwoRetryLater`.
- If the half gives a reason, the entry ends without a report. It is not blocked.
- One line at WARN says what was dropped and why. It is no ERROR, because nothing is broken and nobody
  has to act. It is not DEBUG either, because the cockpit keeps showing the data of the report before,
  and somebody who wonders about that has to find the reason.
- The half is told when the ten minutes are over. It may then answer with something it would not rely on
  earlier.
- A half answers only if it is sure that the workflow existed. A changed aggregate which never had a
  workflow is blocked as before.

#### Where it applies

- `BusinessCockpitBpmsBridge` and `BusinessCockpitExtension#endsBecauseItIsGone` in
  `extensions-commons/core`
- `AChangeOfWhatIsGoneEndsItsEntryTest`
- `Camunda8CockpitBridge` in `business-cockpit-camunda8-adapter`, the only half which answers today

