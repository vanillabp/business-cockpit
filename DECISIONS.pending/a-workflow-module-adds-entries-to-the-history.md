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
- The outbox keeps no order, so the entry says itself where it belongs. The time of an entry is always
  later than the one before, within one application. The cockpit stores milliseconds and sorts the
  entries of one millisecond by their id, so the id starts with the same time in microseconds. Entries
  of two instances of the application have the order of their clocks.
- The cockpit stores an entry for a user task or a case it does not know yet. The creation may still be
  waiting. Nobody can read the entry before that, because the record itself is asked first.
- The entry needs the workflow id, because the history of a case is read by it. It comes from what
  VanillaBP wrote down, or from a BPMS half which answers right away. Otherwise the dispatch asks, with
  the window of ten minutes a change has. An aggregate with several workflows gets one entry for each.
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

#### Where it applies

- `BusinessCockpitServiceFactory`, `OrderOfHistoryEntries`, `BusinessCockpitOperations` and both
  transports in `extensions-commons/core`
- `HistoryService.add`, the paths `/usertask/{userTaskId}/history` and `/workflow/{workflowId}/history`
  of version 1.1 of the BPMS API, and the Kafka message `historyEntryAdded` (20)
- the interface in `vanillabp/business-cockpit-spi-for-java`
- `AddingToTheHistoryTest`, `AWorkflowModuleAddsEntriesTest` and `AWorkflowModuleAddsToTheHistoryTest`

