### A workflow module adds entries of its own to the history, and every one of them arrives once

The history says which fields changed. It does not say what happened in the business, for example that
a credit check is done. Only the workflow module knows that.

#### What is decided

- `BusinessCockpitService` has `addToWorkflowHistory` and `addToUserTaskHistory`, each with a second
  form which names the user who caused the entry. They write the entry and nothing else. A module
  whose data changed calls `aggregateChanged` as well. The texts are a map per language, like a title.
- The outbox entry is written in the transaction of the caller, and a call without a transaction is
  refused, as for `aggregateChanged` (decision 21).
- Waiting reports of a change replace each other, because the youngest says it all (decision 26). An
  entry of the history says something of its own. So its outbox key holds the id of the entry, and it
  replaces nothing.
- The extension gives each entry its id. The cockpit stores it as `<workflow module>/<id>`, which is
  unique in the collection, and ignores an id it has. So an entry which is sent twice is shown once.
- The outbox keeps no order, so the time of an entry says where it belongs. `MomentsOfThisApplication`
  gives the times of the entries and of the reports `aggregateChanged` sends. It counts microseconds,
  gives no time twice and never goes back. So everything one running application says through
  `BusinessCockpitService` is shown in the order of the calls. Entries of several instances have the
  order of their clocks.
- A BPMS half brings its own time for an event, and some engines tell it in milliseconds. A time from
  the millisecond of the latest call moves behind that call, by less than a millisecond. Otherwise the
  end of a case would be shown before the sentence its last task added. A time from an earlier
  millisecond stays, because the cockpit weighs the reports by it (decision 18).
- A report of a change which takes the place of a waiting one has the time of its own call. So the
  history shows the change after an entry which was added between the two calls, and that is when the
  state it reports was there. A report which is only built when its entry is dispatched also has the
  time of the call, not of the dispatch.
- If the clock of the machine is set back, the times go on by a microsecond per call until the clock
  has caught up. The times a BPMS half brings follow the clock, so in the meantime an event of the
  engine can be shown before a call it came after.
- The cockpit stores an entry for a user task or a case it does not know yet. The creation may still be
  waiting. Nobody can read the entry before that, because the record itself is asked first.
- The entry names its workflow. The id comes from what VanillaBP wrote down, or from a BPMS half which
  answers right away. Otherwise the dispatch asks, with the window of ten minutes a change has. If the
  half knows that the BPMS removed the workflow, the entry is dropped with a warning, as a change is. An
  aggregate with several workflows gets one entry for each.
- For an entry about a user task, the workflow is a guess in one case: the aggregate has several
  workflows, VanillaBP does not have the task as open any more, and the BPMS does not name it either.
  Then the extension sends the first workflow, and one line in the log says so. Nothing on this side
  knows better. The cockpit does: for a task it holds, it stores the case of the task instead of the
  reported one.
- The history of a case finds the entries of its tasks by the ids of the tasks, and not by the case
  stored with the entry. So an entry with a wrong guess which came before its task is shown in the right
  case as well. Only deleting is less exact for such an entry: `HistoryService.deleteFor` finds it
  through its task, but not through the case.
- Inside the start of a workflow by the BPMS, a report of a change is left out, because the creation
  says the same. An entry of the history is not left out. It needs an aggregate with an id, and it is
  refused with a message without one.
- The texts are personal data. They travel in the payload of the outbox entry and not in its arguments,
  and no log line and no message of an exception holds one.

#### A cockpit which does not know the report

- Over REST, a cockpit of version 1.0 answers 404. With `spa-default-file` it answers every unknown path
  with 200 and the page of the user interface. The extension takes 404, 405, 501 and a page as "does
  not know this report". It drops the entry with one warning, and the outbox entry is done. This differs
  from decision 11, where such an answer blocks the entry. A blocked entry waits for an operator, and
  nobody wants one for each sentence of a history.
- A 404 can also come from a wrong address or a proxy. Then every other report fails as well, and each
  of them is blocked and says so.
- Over Kafka, a cockpit of version 1.0 reads the message, finds no event it knows, logs an error and
  goes on with the next record. The module cannot know that.
- `BusinessCockpitTransport` has the method with a default which drops the entry with a warning, so a
  transport an application wrote for 1.0 keeps working.

#### An instance of the workflow module which does not know the entry

Several instances share one outbox. During a rolling update an instance with the extension of version
1.0 can take an entry which a new instance wrote. VanillaBP finds no operation of that name. It counts
a failed attempt and tries again after 30 seconds, then after twice the time, up to five minutes. Any
instance may take the next attempt, so the entry waits for a new one. It is blocked after 50 attempts,
which is almost four hours with the defaults. Entries behind it are not held up.

So a rolling update loses nothing. Going back to 1.0 ends with blocked entries, one ERROR for each. The
new code cannot prevent that. An old instance knows only its own operations, and an entry which pretends
to be one of them would be sent as a report of a change. `UPGRADE.md` says what an operator does.

#### Where it applies

- `BusinessCockpitServiceFactory`, `MomentsOfThisApplication`, `BusinessCockpitOperations` and both
  transports in `extensions-commons/core`
- `HistoryService.add`, the paths `/usertask/{userTaskId}/history` and `/workflow/{workflowId}/history`
  of version 1.1 of the BPMS API, and the Kafka message `historyEntryAdded` (20)
- the interface in `vanillabp/business-cockpit-spi-for-java`
- `AddingToTheHistoryTest`, `MomentsOfThisApplicationTest`, `AWorkflowModuleAddsEntriesTest`,
  `EveryKindOfEntrySharesOneOrderTest`, `AnInstanceWithoutTheHistoryTest` and `AWorkflowModuleAddsToTheHistoryTest`

