### Every change of a user leaves an entry in the history, stored in one transaction with the change

A change of a user task or a case overwrote `updatedBy` and `updatedAt`. Afterwards nobody knew who
did what before, and the old text of a note was gone.

#### What is decided

- The collection `history` holds one entry per action and per user task or case. An entry says who
  (`by`), what (`what`), when (`at`) and the values before and after (`changes`). An action on
  several tasks leaves one entry for each, so the history of a task is complete on its own.
- Entries are only added. Nothing changes one later.
- `RecordedFields` is the one place which says which field is recorded for which kind of entry. The
  business data is never recorded, and neither is a field the GUI API shows to nobody.
- Reading a task is no change of it, so it leaves no entry. An action which leaves every value as it
  was leaves none either.
- Every value in `changes` is a text: an id for a person or a group, an ISO-8601 moment for a date,
  one change per language for a title. So a user interface shows a field it does not know.
- The history starts with the update to this version. Nothing is filled in for what exists already.
- The history stays until its user task or case is deleted. The cockpit deletes neither today.
  Whoever adds that calls `HistoryService.deleteFor`. There is no time limit and no key for one.
- The history is sorted by `atMicros`, the time in microseconds since 1970, whatever kind of entry it
  is. MongoDB keeps a date in milliseconds, and several entries fit into one. `at` is the same time as
  a date, for somebody who reads the collection by hand. Nothing sorts by it.
- There is one index, on `entity`, `entityId`, `atMicros` and `_id`. Every page is read with it. Nothing
  is read by the id of the case, so there is no index for that. Whoever adds the deleting of a case adds
  one. The id at the end only decides between two entries of the same
  microsecond. It keeps them in one order, so no page shows an entry twice. An id of MongoDB and one
  of a workflow module are of different types, so it says nothing about which entry came first.

#### One transaction, and how

The change and its entry are written in one transaction of MongoDB. If the entry fails, the change is
undone.

- The transaction manager is made inside `CockpitTransactions` and is no bean. The cockpit also runs
  inside applications with a transaction manager of their own, and a second one in the context would
  make their `@Transactional` ambiguous. The cockpit's `MongoTemplate` and its repositories join the
  transaction anyway, because Spring binds it to the thread by the database factory.
- A running transaction of the application, for JPA for example, is suspended for that moment and
  goes on afterwards. A MongoDB transaction of the application on the same database is joined, as
  the writes of the cockpit always did.
- Only the writes are in the transaction, not the read before. A save still checks the version, as
  in decision 77.
- MongoDB does not wait for another writer of the same document inside a transaction, it ends the
  transaction with a write conflict. The change is then read and made again after a random pause of
  at most 0.1 seconds, up to ten times.
- The commit carries the write concern of the cockpit, with the time of `mongodb.use-timeout`.
  MongoDB ignores the write concern of a single write inside a transaction.
- The change streams report the change after the commit, with the same content as before. Nobody
  watches `history`, so an entry wakes up no browser.
- With `mongodb.mode: AZURE_COSMOS_MONGO_4_2` there is no transaction, because Azure Cosmos DB for
  MongoDB has none over two collections. The change is written first and the entry after it. If the
  entry fails, a warning names the record and the kind of entry, and the change stays.

A note is personal data. No log line holds one, and the warning names the class of an exception
instead of its message, because MongoDB may repeat a value in it.

#### What it costs

Measured with `HistoryMeasurement` in `container`: 1,000 requests over HTTP with 8 callers at once,
MongoDB with one node, the median of three rounds.

|      Request      |             Way              | Requests per second | Median |  95 %  |
|-------------------|------------------------------|---------------------|--------|--------|
| A note is set     | without a history, as before | 2,040               | 3.7 ms | 5.6 ms |
|                   | the change, then the entry   | 1,489               | 5.1 ms | 7.2 ms |
|                   | both in one transaction      | 1,493               | 5.1 ms | 7.6 ms |
| A task is claimed | without a history, as before | 2,013               | 3.7 ms | 6.3 ms |
|                   | the change, then the entry   | 1,709               | 4.6 ms | 6.2 ms |
|                   | both in one transaction      | 1,732               | 4.4 ms | 6.6 ms |

So the second write costs about a millisecond, and the transaction costs nothing on top. A cluster
with several nodes and `write-concern: majority` waits for the other nodes once per commit, as it
did once per write before. That was not measured.

#### Where it applies

- `HistoryService`, `RecordedFields` and `HistoryEntry` in `business-cockpit`, `CockpitTransactions`
- `UserTaskService` and `WorkflowlistService`
- `EveryUserActionLeavesAnEntryTest` and `AChangeAndItsEntryAreStoredTogetherTest`
- the changeset `io.vanillabp.cockpit.history.model.changesets.V000001`

