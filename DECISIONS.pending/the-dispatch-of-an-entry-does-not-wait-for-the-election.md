### The dispatch of an entry without an adapter does not wait for the election

This entry changes one point of decision 43. An entry of an application with several adapters names no
adapter if nothing VanillaBP wrote down named it. Its dispatch asked the election, which may ask a BPMS
and wait up to ten seconds for it. VanillaBP runs the dispatch in a transaction. So the wait held that
transaction and its database connection, although decision 43 says that the election runs outside the
application's transaction.

#### What is decided

- The dispatch reads VanillaBP's rows once more, with `WorkflowElection#recordedLocationOfWorkflow`. The
  row of the start or of an open task may have come since the report. This asks no BPMS.
- If there is still no row, the election is asked on a thread of the extension, in no transaction. The
  entry goes back to the outbox with `PhaseTwoRetryLater` and reads the answer the next time, after two
  seconds at first. Four threads ask at most, so a mass change does not flood a BPMS.
- The answers live in the memory of the node. If another node takes the entry, it asks once more itself.
- The window of ten minutes stays. An entry is blocked only for an answer the election gave after the
  window had ended. While the election has not answered, nothing blocks the entry. The entry carries a
  deadline of its own then, which replaces `vanillabp.outbox.wait-for-visibility-at-most`.
- An adapter which asks its BPMS without a time limit can keep the election for good. Then nothing
  blocks the entry. After ten minutes one warning per workflow says that the election has not returned.
- A failure of the election which does not say "no adapter" goes to the outbox, which counts it as an
  attempt, as before.
- `BusinessCockpitService.getUserTask` is a read and may wait. It reads the rows first as well, and asks
  the election only without one.

#### Why the election is still asked

Some workflows never get a row: one which started with version 1 or before VanillaBP wrote such rows,
and one whose row is past `vanillabp.delivery.workflow-start-retention`. Only a BPMS knows them. If the
dispatch only waited for a row, every report about them would end blocked after ten minutes, and it
worked before. The same holds for a change which is dispatched for the first time hours later, because
the application was down.

#### What it costs

- A report about a workflow without a row arrives about two seconds later than before.
- After a restart the question is asked again.

#### Where it applies

- `BusinessCockpitExtension.withItsAdapter`, `ElectionInTheBackground`, `BusinessCockpitServiceFactory`
- `BusinessCockpitProducer` on Quarkus, which gives the thread a request context
- `AReportWithNoKnownAdapterIsResolvedWhenDispatchedTest`, and
  `aChangeOfAWorkflowWithoutARowIsReported` in `BusinessCockpitExtensionTest` of both platforms
- `extensions-commons/README.md`

