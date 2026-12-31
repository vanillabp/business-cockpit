### The extension writes nothing at INFO during normal work, and its steps go into VanillaBP's trail

#### What was wrong

The extension wrote four lines at INFO while an application worked. One of them, "Reporting ... later",
was meant to appear once per change. It came with every attempt, up to 46 times, because the outbox does
not count an entry as attempted if it came back with a `PhaseTwoRetryLater`. And who switched DEBUG on
could not follow one report. The lines said that a report was sent, but not why another one was not.

#### What is decided

- After the start, nothing is at INFO. What somebody has to act on stays a WARN or an ERROR.
- Every step of a report is one DEBUG line of the logger `io.vanillabp.trail`: from the event or the call of
  `BusinessCockpitService` to the answer of the cockpit. The steps are named in `CockpitStep`. Where a
  step means the same as one of VanillaBP's core, it has the same name.
- The neutral half writes every step which is the same for each BPMS. A BPMS half writes what its BPMS told
  it and what it asked its BPMS.
- A change which waits for its BPMS says so on every attempt, at DEBUG. Nothing tells the first attempt
  from a later one, so "once" cannot be promised.
- The transport says what the cockpit answered, also a transport of the application. What that means for the
  outbox entry is said by the store of the outbox: planned, planned again and when, or blocked. The
  extension does not say it a second time.
- No line holds a title, a note, an entry of the history, a detail or the message of an exception. They
  are personal data. An exception is named by its class, and the answer of a server by its status.
- The extension tells VanillaBP each end of a workflow a BPMS half reports
  (`WorkflowElection#reportWorkflowEnd`). It does so also where the application reports no workflows to the
  cockpit, because the half heard of the end all the same.
- An end which the engine may still roll back is not told. The BPMS half says so
  (`BusinessCockpitBpmsBridge#aReportedEndMayBeRolledBack`), because `EventTransaction.NEW` does not: Camunda 8
  uses it as well, and there the end is final.

#### Whole bodies in the log

The REST clients of `support` can log requests and answers with their bodies. Only the key `log` of a client
switches that on, and its default is `false`. No log level does, so DEBUG for the trail does not bring
them. The lines stay at INFO, because whoever sets the key asked for them. New is a warning at the
start for each client which has the key, because a forgotten key writes personal data in production.
The transport of the extension logs no body at all.

#### What it costs

Without DEBUG, an event sets the ten MDC keys of the logging context and builds no line. An ended workflow
costs one update of VanillaBP's row about its start.

An engine which runs in the application and commits on its own costs one question per workflow and period,
because VanillaBP is not told its ends. Telling them was tried first. If the engine then rolls its step
back, the workflow runs on, but its row counts as ended and is deleted without a question.

#### Where it applies

- `BusinessCockpitExtension`, `BusinessCockpitServiceFactory`, `ElectionInTheBackground`, the two transports and
  the package `io.vanillabp.cockpit.extension.spi.observability`
- `LoggingInterceptor` and `ExchangeLog` in `support`
- `TheTrailOfAReportTest`, and `TheTrailToTheCockpitTest` of both platforms
- `extensions-commons/README.md`, "What the log says about a report"

