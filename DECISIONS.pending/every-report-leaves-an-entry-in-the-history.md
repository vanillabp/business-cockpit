### Every report the cockpit takes over leaves an entry in the history, with the changed fields only

This entry goes with the one about the changes of a user, and it uses the same collection and the
same transaction. A report overwrites the whole record. Afterwards nobody knew when a case was
suspended, what a change changed, or who the workflow module named.

#### What is decided

- One report leaves one entry. `by` names the workflow module and, as `initiator`, the user the
  report names. `at` is the time of the report, to the microsecond on every way it comes in. `recordedAt` is the clock of the cockpit, for
  somebody who has to find out why a report came late.
- The first report about a record writes down every recorded field it brings. So the history has a
  first state, and a later change has something to refer to.
- A change writes down only the fields which changed, and leaves no entry if none did. A list of
  people or groups is recorded as what was added and what was removed. The business data is recorded
  as "it changed", without its content.
- A suspension, an activation and an end always leave an entry. An end names its `endReason`.
- A creation which arrives late leaves an entry if the cockpit takes something from it, even if that
  is only an earlier start.
- A report which is dropped, because it is older than what is stored or a repetition, leaves nothing.
  So a report which is delivered twice is recorded once.
- Two values which mean the same are no change. A number is compared by its value and a time by its
  milliseconds, because MongoDB gives both back a little different from how they were reported.
- `RecordedFields` lists what is recorded, and says for each field which stays out why.

A report whose transaction meets another writer of the same record is weighed and stored again, like
a change of a user. Before, such a report failed the version check, and the workflow module had to
send it again. If it does not get through after ten attempts, that is still what happens.

#### What it costs

Measured with `HistoryMeasurement` in `container`: 1,000 reports over HTTP to version 1.1 of the BPMS
API, 8 callers at once, MongoDB with one node, the median of three rounds.

|      Report       |             Way              | Reports per second | Median |  95 %  |
|-------------------|------------------------------|--------------------|--------|--------|
| A task is created | without a history, as before | 2,490              | 3.0 ms | 5.0 ms |
|                   | the report, then the entry   | 1,720              | 4.3 ms | 7.3 ms |
|                   | both in one transaction      | 2,294              | 3.3 ms | 5.0 ms |
| A task is changed | without a history, as before | 2,188              | 3.4 ms | 6.2 ms |
|                   | the report, then the entry   | 1,734              | 4.4 ms | 6.2 ms |
|                   | both in one transaction      | 1,842              | 4.1 ms | 6.4 ms |

- The cockpit takes 8 to 16 percent fewer reports per second. A single report takes up to a
  millisecond longer. The numbers of one way differ by about 15 percent from run to run.
- 1,000 entries are 500 KB of documents. On disk they are about 100 KB, plus 130 KB of indexes.
  A second index was there when this was measured. It is gone, so the indexes take less now.
- Reports about different records never met: no write conflict in any run.
- 1,000 changes of one single task, 8 at once, met 438 times. The cockpit took 726 of them at the
  first try, and 399 without the transaction, because it now tries again itself.

A second write means twice as many documents written per report. With a cluster of several nodes the
commit waits for them once, as a single write did before. That was not measured.

#### Where it applies

- the methods `report...` of `UserTaskService` and `WorkflowlistService`, which every way in uses:
  version 1 and 1.1 of the REST API, and Kafka
- `EveryReportLeavesAnEntryTest` and `TheHistoryOfReportsTest`

