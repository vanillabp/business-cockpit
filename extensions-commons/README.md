![VanillaBP](../readme/vanillabp-headline.png)

# Business Cockpit extension - Commons

The platform-neutral half of the Business Cockpit's integration into
[VanillaBP](https://www.vanillabp.io) Version 2, plus the two thin modules registering it on Spring
Boot and on Quarkus.

An extension joins the deployment pipeline of the VanillaBP core, watches what a workflow module
does and reports it somewhere. This one reports user tasks and workflows to a Business Cockpit
server. It knows no BPMS: the five halves which do live in their own repositories and consume this
one as a published artifact.

Extension is the core's word for it. A user adds a dependency and calls the result a cockpit
adapter, which is why the wiki uses that word and this file uses both,
[as `AGENTS.md` explains](../AGENTS.md#two-names-for-the-same-thing).

**Contents:**

1. [What is here](#what-is-here)
2. [What a BPMS half implements](#what-a-bpms-half-implements)
3. [How the two platforms carry the cockpit's keys](#how-the-two-platforms-carry-the-cockpits-keys)
4. [How it is tested](#how-it-is-tested)
5. [Noteworthy & Contributors](#noteworthy--contributors)
6. [License](#license)

What an application configures, what a details provider may set, how templates are looked up and
what changed against version 1 are in the
[wiki](https://github.com/vanillabp/business-cockpit/wiki), under
[Configuration](https://github.com/vanillabp/business-cockpit/wiki/Configuration),
[Reporting workflows and user tasks](https://github.com/vanillabp/business-cockpit/wiki/Reporting-workflows-and-user-tasks),
[Templates](https://github.com/vanillabp/business-cockpit/wiki/Templates) and
[Migrating from version 1](https://github.com/vanillabp/business-cockpit/wiki/Migrating-from-version-1).
This file is about the module.

## What is here

|                   Module                   |                Artifact                 |                                      What it is                                      |
|--------------------------------------------|-----------------------------------------|--------------------------------------------------------------------------------------|
| [core](./core)                             | `extensions-commons`                    | Everything below, without Spring and without CDI                                     |
| [test-support](./test-support)             | `extensions-commons-test-support`       | The cockpit server every extension repository tests against, and a reader of the log |
| [spring-boot](./spring-boot)               | `extensions-commons-spring-boot`        | One auto-configuration handing the beans over                                        |
| [quarkus/runtime](./quarkus/runtime)       | `extensions-commons-quarkus`            | The producers doing the same with CDI                                                |
| [quarkus/deployment](./quarkus/deployment) | `extensions-commons-quarkus-deployment` | The build steps of the Quarkus extension, and the tests running it                   |

The core carries the handler contracts of the details providers, the event model, the REST and
Kafka transports, the templating, the outbox operations, the `BusinessCockpitService` and the
interface a BPMS half implements. A platform module finds beans and hands them over; it decides
nothing, which is what keeps a feature from existing on one platform only.

Of VanillaBP, every module here depends on `io.vanillabp:vanillabp-extension-spi` alone, which
brings the integration SPI along. It reads VanillaBP's configuration through `VanillaBpSettings`
and gets the outbox store and the transaction of a workflow aggregate from the resolvers in
`io.vanillabp.integration.extension.spi.resolver`. The core of VanillaBP (`migration-adapter`), the
adapter SPI and the platform integrations are test dependencies only. An enforcer rule stops the
build when one of them arrives in another scope, even through a different dependency. The rule is
written in the root [`pom.xml`](../pom.xml), and each module here switches it on by naming the
plugin. The modules do not share a parent below the root: `core` and `test-support` inherit
`parents/shared`, `spring-boot` inherits `parents/spring-boot` and `quarkus` inherits
`parents/quarkus`, so each gets the versions of its own platform.

The five BPMS halves live in
[business-cockpit-camunda7-adapter](https://github.com/vanillabp/business-cockpit-camunda7-adapter),
[business-cockpit-camunda8-adapter](https://github.com/vanillabp/business-cockpit-camunda8-adapter),
[business-cockpit-cibseven-adapter](https://github.com/vanillabp/business-cockpit-cibseven-adapter),
[business-cockpit-operaton-adapter](https://github.com/vanillabp/business-cockpit-operaton-adapter)
and
[business-cockpit-process-engine-api-adapter](https://github.com/vanillabp/business-cockpit-process-engine-api-adapter).

The path an event takes is drawn in the wiki under
[Architecture](https://github.com/vanillabp/business-cockpit/wiki/Architecture#the-path-a-report-takes).
Two things about it are decisions of this module, not facts a user needs. First, the report is
built while the BPMS event is observed, and it travels as the payload of the outbox entry. So the
cockpit is told the state at the time of the event. The entry itself stays a row of identifiers,
because VanillaBP keeps the bytes beside it. Reports about one task which still wait are merged into
one, and the youngest one is kept. That is why they are planned through
`PhaseTwoOutbox#scheduleReplacingWhatIsStillWaiting`. Second, a transport which fails throws. The
entry stays, and the outbox repeats it. Only if the cockpit server refused the report itself does
the entry end, so it is not repeated forever. Decisions 26 and 11 of the
[decision log](../DECISIONS.md) say why.

The transport itself is a bean of both platforms, and an application which brings one of its own
reports through that instead. Whether it did is the platform's answer rather than a property key, so
`BusinessCockpitConfiguration.readAndValidate` takes it as an argument and an application reporting
its own way needs neither of the two shipped transports. Decision 22 says how each platform finds the
answer without building a transport to get it.

## What a BPMS half implements

Two interfaces in `io.vanillabp.cockpit.extension.spi`. A half which reads keys of its own below
its adapter ids also implements `AdapterCockpitKeys`, see
[The place per adapter](#the-place-per-adapter).

`BusinessCockpitBpmsBridge` is what the neutral half asks an engine. One implementation per
configured adapter id, because during a migration each id holds workflows of its own. It answers
five questions: what the BPMS knows about a user task, what it knows about a workflow, which
workflows of a workflow aggregate it holds, which user tasks of one it holds, and whether one named
task belongs to that aggregate. Two more have a default and are asked by `aggregateChanged`
only, see below.

Every reference a BPMS half hands over, or is asked about, carries the version of the deployed BPMN
process, written the way the engine reports it. The version picks between details providers which
serve different generations of one model. So it is the plain version, never a version formatted for
a screen. A BPMS which reports no version leaves it empty, and then only the providers which name
no version run.

The two `prefilled…` questions are asked at the moment of the event, inside the transaction of the
event, because that is where the report is built. A half answers them from the event it reports,
not from a storage which runs behind the engine. `prefilledUserTaskDetails` is also asked at a
second moment: when `BusinessCockpitService.getUserTask` reads a task. That answer is about the
current state.

Both answers have an optional `createdAt`: when the BPMS created the task or started the workflow.
Only the report of an end sends it. The cockpit reads it if the end is the first report it gets
about the record, because the end overtook the creation. The record then starts at that time. A
half fills it if the event at hand tells it, and leaves it empty if it would have to ask the engine.
Without it the cockpit starts the record at its end. Both records keep their constructors without
the field, so a half which does not fill it needs no change.

The answer of a BPMS half decides whether a report is sent at all. A half which cannot read what
it was asked for throws. The exception reaches the engine which reports the event, so that work
fails and says so. An empty answer means the engine knows nothing about the task or the workflow.
Then a report about a task or a case which is still running is dropped for good. A report of an
end is sent anyway, with its identifiers and without details, because a completion which never
arrives leaves a task open in the cockpit forever. `PhaseTwoRetryLater` is no answer at the
moment of an event, because there is no entry to dispatch again yet.

One way is the exception: `BusinessCockpitService.aggregateChanged(aggregate)`. It runs in the
application's transaction. If the engine of a half writes to a storage behind it, the half cannot
always name the workflows of the case at that point. So the half is asked `workflowsOfAggregateRightAway` first. The
default answers what `workflowsOfAggregate` answers, and the report is built right away as on every
other way. A half which answers nothing gets an outbox entry without a report instead. When that
entry is dispatched, the half is asked `workflowsOfAggregate` and `prefilledWorkflowDetails`, and
the details provider runs in a transaction of the dispatch. An empty answer there means "not yet",
and the entry comes back after two seconds. The pause grows by a tenth of the time the entry has
waited so far, so a BPMS which lags behind for minutes is not asked every two seconds. The
extension gives up after ten minutes, long before the outbox would block the entry on its own. A
change which still has no workflow then is not dropped. Its entry is blocked, like an entry which
used up its attempts, and the log says so at ERROR and names what to check in the BPMS. The outbox
does not dispatch a blocked entry again by itself. The entry keeps the reason in the column
`LAST_FAILURE`, on MongoDB in the field `lastFailure`. The ERROR links to
[Blocked outbox entries](https://github.com/vanillabp/adapter-platform-integration/wiki/Blocked-outbox-entries),
which shows how to find such an entry and open it again or delete it.

A BPMS may remove the history of an ended workflow, and then an empty answer never changes. Once a
change is two seconds old, the half is asked `whyTheWorkflowIsGone` or `whyTheUserTaskIsGone`. If it answers,
the entry ends without a report, and one line at WARN says what was dropped and why. The default of both
cannot tell, so a half which does not override them works as described above.

On this way the extension understands a `PhaseTwoRetryLater` of the half. Any other exception goes to the outbox, which
repeats the entry with its own backoff. The adapter of the change comes from what VanillaBP noted
at the start, or it is the only adapter the application configured. In an application with
several adapters and no such note, the entry names no adapter. Its dispatch reads VanillaBP's rows once
more (`WorkflowElection#recordedLocationOfWorkflow`). If there is still none, the election has to ask a
BPMS, and it may wait there. The dispatch runs in a transaction, so it does not wait. The extension asks
the election on a thread of its own, and the entry comes back for the answer.

`aggregateChanged(aggregate, userTaskIds)` works the same way for user tasks. The half is asked
`reportsAChangedUserTaskRightAway` first, and the default answers `true`, so the reports are built
right away. A half which answers `false` is asked nothing in the application's transaction. The
extension takes the open tasks from what VanillaBP wrote down when it delivered them, and writes
an entry without a report for each of them, or for each task the application named. When the
entry is dispatched, the half is asked `prefilledUserTaskDetails`. A task VanillaBP wrote nothing
down about is looked up there with `userTaskOfAggregate` first. Where the application named no
task and VanillaBP knows of no open one, the dispatch asks `userTasksOfAggregate` for every open
task, and an empty answer of that search sends nothing. An empty answer about a task waits and
blocks the same way as a workflow, and the log names the task.

`addToWorkflowHistory` and `addToUserTaskHistory` need the half for one thing only: the id of the
workflow. The half is asked `workflowsOfAggregateRightAway`, and where it says nothing, the note of
the start is read. If nobody can name the workflow yet, the dispatch asks `workflowsOfAggregate` and
waits the same way as a change. Neither a `prefilled…` question nor a details provider runs. Each
entry has an outbox key of its own, so entries never collapse into one. A half needs no change for
it.

The cockpit sorts its history by the time of each report, to the microsecond. A half passes the time as
exact as it has it. Where an engine tells only milliseconds, the extension moves an event behind the
calls the application made in that millisecond.

An empty answer is silence. It never means that a task ended, because no BPMS can promise that.
Some engines publish what they hold through a storage of their own, and that storage is written
after the engine. There a task created a moment ago is missing from the answer, just like a task
which ended. A half which answers from what its own node was served has the same gap for a case
which another node serves. Only an engine asked inside the caller's transaction really knows. So
where its answer is empty, a half logs both possible meanings. The neutral half writes no report
and leaves the stored data alone. `BusinessCockpitService.getUserTask` hands the empty answer to the
application, and its Javadoc says what the application may read into it. A task leaves a cockpit list when the
half reports an end, never because a search found nothing.

`BusinessCockpitEventPublisher` is the other direction, produced as a bean by the platform module. A
BPMS half calls it when its engine reported something, saying which transaction the entry belongs in
- the current one for an embedded engine invoking its listeners inside the engine's transaction, a
new one for a remote engine's worker thread.

A half reports a suspension of a process instance with the kinds `SUSPENDED` and `ACTIVATED`, of
`UserTaskEventKind` and of `WorkflowEventKind`, through `publishUserTaskSuspension` and
`publishWorkflowSuspension`. Such a report carries the identifiers, the moment and, as its initiator, the
person who suspended or activated the instance where the BPMS says so, and nothing else. The cockpit
stores that initiator as `suspendedBy`. Only these
reports change the suspension in the cockpit. A details provider reads `getSuspendedAt()` and
`getSuspendedBy()` of the prefilled details, which a half fills with `suspendedAt` and `suspendedBy`
of its prefill where it knows them, and cannot change them. The publisher asks neither the half's `prefilled…` questions nor a details
provider for it. A BPMS suspends a process instance and never a single task, so the half reports
`SUSPENDED` for every open task of the instance it saw suspended, and `SUSPENDED` of the workflow
where that instance is the case. A called process instance is not suspended with its caller, so its
tasks are not reported. The timestamp is the moment the BPMS says the instance was suspended or
activated, the same on every node of the application. The cockpit puts the reports in order by
it, and a repeat from a second node changes nothing there. A suspension and an activation of one
task have keys of their own in the outbox, so neither replaces the other while both wait.

The publisher also says which process variables the application's user-task details providers read
with `@TaskParam` (`variablesTheDetailsProvidersRead`). Some engines hand out only the variables a
half asked for. A Camunda 8 worker is one of them. Such a half asks for these names and passes on
what the engine sent as `UserTaskDetailsPrefill.variables`. The half names the workflow module, the
BPMN process, the element id and the task definition, and VanillaBP answers from the providers it
bound there (`ExtensionHandlers#taskParameterNames`). A half whose engine hands out every variable of
a task does not need to ask.

Both are published contracts. A change to them is a change three repositories have to follow.

A BPMS half hands over nothing else. Which of the application's outbox stores an entry is written
into is VanillaBP's own answer on both platforms: the store the workflow aggregate's transaction
reaches, and the transaction is that aggregate's too - `PhaseTwoOutboxResolver` and
`TransactionRunnerResolver` of the extension SPI answer both per aggregate class. A report of `BusinessCockpitService`
names that class outright. An event a BPMS observed names a workflow module, a BPMN process and a
serialized id instead, and the class is looked up: `ExtensionHandlers#workflowAggregateOf` answers
what VanillaBP read off `@WorkflowService` while it built the process services. So an application
whose aggregates live in two persistences has each of its reports written into the store of its own
workflow, in the transaction that workflow is written in. The pair is what the store is looked up
by, because two workflow modules may serve a process of the same name. Decisions 8, 15 and 16 of
the [decision log](../DECISIONS.md) say why.

`EventTransaction.CURRENT` joins the transaction running on the calling thread, which on Quarkus is
a JTA transaction. Joining one means every resource it reaches has to be enlistable, so an
application whose engine runs on a data source of its own needs EVERY data source declared as XA
(`quarkus.datasource.<name>.jdbc.transactions=xa`), the one the outbox store writes into included.
Without that the entry fails with "Failed to enlist" the moment a BPMS half reports with that value,
and the report is lost together with the engine's own transaction.

### What the log says about a report

During normal work nothing here is written above DEBUG. What somebody has to act on is a WARN or an
ERROR. With DEBUG on the logger `io.vanillabp.trail`, a reader follows one report step by step.
VanillaBP's core writes into the same trail, so the lines read as one story. What the trail is says
[EXTENSION-AUTHORS.md](https://github.com/vanillabp/adapter-platform-integration/blob/main/migration-adapter/EXTENSION-AUTHORS.md)
of the platform.

The steps are the enum `CockpitStep` in `io.vanillabp.cockpit.extension.spi.observability`. This is a
user task on its way:

|               Where                |                                           Steps                                           |          Written by          |
|------------------------------------|-------------------------------------------------------------------------------------------|------------------------------|
| the BPMS hands over the event      | `RECEIVED_FROM_BPMS`                                                                      | the BPMS half or its adapter |
| the report is built                | `ASKING_DETAILS_PROVIDER`, `DETAILS_PROVIDER_ANSWERED`, `REPORT_BUILT`                    | here                         |
| the entry is in the outbox         | `PLANNED_IN_OUTBOX` or `REPLACED_IN_OUTBOX`                                               | the store of the outbox      |
| the BPMS goes on                   | `HANDED_BACK_TO_BPMS`                                                                     | the BPMS half or its adapter |
| the outbox dispatches the entry    | `DISPATCHED_FROM_OUTBOX`                                                                  | VanillaBP                    |
| the report is sent                 | `SENDING_TO_COCKPIT`                                                                      | here                         |
| the answer                         | `ACCEPTED_BY_COCKPIT`, `REFUSED_BY_COCKPIT`, `COCKPIT_NOT_READY` or `COCKPIT_NOT_REACHED` | the transport                |
| what a failure means for the entry | `PLANNED_AGAIN_IN_OUTBOX` or `BLOCKED_IN_OUTBOX`                                          | the store of the outbox      |

A call of `BusinessCockpitService` starts with `CALLED_BY_APPLICATION`. A change which waits for its BPMS
says `REPORT_LEFT_TO_THE_DISPATCH` in the call and `CHANGE_NOT_RESOLVED_YET` on every attempt. Over Kafka the trail ends with `ACCEPTED_BY_BROKER`,
because the cockpit answers nothing there. An application which brings its own transport writes the
line about the answer itself.

A BPMS half writes what only it knows. It opens the logging context with `ReportLogContext.of(reference)`
around an event. A question to its BPMS goes through the helper of its adapter, which writes
`CALLING_BPMS` and the answer. A step which VanillaBP, the adapter or the neutral half writes is not written
twice. So nothing here writes what becomes of an outbox entry.

A line holds ids, names, kinds and status codes. Titles, notes, entries of the history, details and the
message of an exception are personal data and are in no line. For the same reason an
exception is named by its class.

The publisher also tells VanillaBP the end of a workflow (`WorkflowElection#reportWorkflowEnd`), whenever a
half reports a workflow as completed or cancelled. VanillaBP then does not have to ask the BPMS for it. It
does so also where the application reports no workflows to the cockpit. It does not where the half
answers `true` to `aReportedEndMayBeRolledBack`. That is an engine which runs in the application and
commits on its own, such as Camunda 7 on a data source of its own. If it rolls the end back, the workflow
runs on, and VanillaBP must not take it for ended.

A test reads the log with `WhatVanillaBpLogged` of [test-support](./test-support).

## How the two platforms carry the cockpit's keys

Neither platform reads anything below `vanillabp.cockpit` by itself, so the extension binds that
tree with the means each of them has: a `@ConfigurationProperties("vanillabp")` overlay on Spring
Boot, a second `@ConfigMapping(prefix = "vanillabp")` on Quarkus. Both are the pattern VanillaBP
documents for an adapter contributing keys of its own, and both hand one neutral object to the core.
The core is what parses and validates it, so a port which is no number and a timeout which is no
ISO-8601 duration are answered by the same message on either platform. A timeout takes the ISO form
only, such as `PT10S`, because Spring Boot reads a number without a unit as milliseconds and Quarkus
as seconds. The message for `1500` shows `PT1.5S` for the milliseconds version 1 counted, and
`PT25M` for seconds.

On Quarkus the mapping is also what lets the application start: a key below `vanillabp` which no
mapping declares ends the startup there. That is what a misspelled key runs into, and the build ends
naming it and the key it was nearest to, or, where it is one of version 1's, what became of it.
A key of the whole application written for one workflow module is named together with the key
it belongs to.
Spring Boot binds around such a key. So on Spring Boot the extension runs the same check,
`ConfigurationKeyCheck`, while it reads the cockpit's settings, and the start ends with the same
message. It checks every property source with names except the environment variables, and it
checks a key in its dashed form, because Spring Boot binds `baseUrl` and `base-url` alike.

### The place per adapter

The check also looks at `vanillabp.adapters.<adapter-id>.cockpit.<key>` and at the same position
below a workflow module, a workflow and a task (`tasks.<t>` and `user-tasks.<t>`). The neutral half
reads nothing there. A BPMS half which reads a key there announces it through
`io.vanillabp.cockpit.extension.spi.AdapterCockpitKeys`: its adapter type, and for each key the
levels it is read at, an example value and why the other levels are not read. The half names its
class in `META-INF/services/io.vanillabp.cockpit.extension.spi.AdapterCockpitKeys`. The service
loader works the same on both platforms, and Quarkus can read it at build time, before any bean
exists. The half still binds the key itself, as before.

Every other key at the place per adapter gets one of three answers. A neutral key belongs to
`vanillabp.cockpit` or to a `cockpit` section of the levels below, and the message names that place.
A key no half of the adapter's type announced is unknown. A key announced for another level gets
the words of the VanillaBP core for a misplaced key (`MisplacedSettings` in
`vanillabp-extension-spi`), so a developer reads one kind of message for both. The type of an
adapter id comes from `vanillabp.adapters.<id>.type`, and an id without it is its own type.

A workflow module's own defaults file, `<module>.yaml` on the classpath root or below a directory of
the module's name, carries these keys as well, below everything the application itself writes. That
is how a module ships a template directory it alone knows about.

One key has no default on purpose: `initiator-source`. It says where the initiator of a report
comes from. A workflow module which reports to the cockpit and does not set it does not start. Any
other missing value shows an empty column until somebody configures it. This one cannot be fixed
later. A report is built at the moment of the event, when the security context of the request is
already gone. So a case which ran without an initiator never learns who started it. A default for
the key would quietly turn a field which was optional in version 1 into an exception. The runtime half of the rule sits in `BusinessCockpitExtension`, after the details provider and
before the titles. It runs at all three places a details object is built, the read path of
`BusinessCockpitService.getUserTask` included.

### What the IDE knows about the keys

The Spring Boot jar ships `META-INF/spring-configuration-metadata.json`. An IDE reads it to offer
the keys in `application.yaml` and to mark a key it does not know. See decision 66 in
[`DECISIONS.md`](../DECISIONS.md).

The configuration processor writes the keys below `vanillabp.cockpit` from
`CockpitOverlayProperties`, with the Javadoc of each field. So a new field there needs a Javadoc.
`spring-boot/src/main/resources/META-INF/additional-spring-configuration-metadata.json` is written by
hand. It adds the defaults, the keys of the levels below a workflow module and the keys of version 1.

A new key goes into three places: its field in the overlay of both platforms, its list in
`ConfigurationKeys`, and, where it has a default or lives below a workflow module, the hand-written
file. `EveryKeyIsKnownToTheIdeTest` fails when one of them is missing.

The processor merges the hand-written file only while `javac` compiles. A change to that file alone
leaves the old metadata in `target`, and the test then reads the old file. Build with `clean` after
such a change.

## How it is tested

The neutral core is tested where it can be tested without a platform: the configuration matrix, the
templating including a record as its data model, both transports against a cockpit server the test
runs itself, and the keys the outbox deduplicates by.

Each platform module then boots an application: a workflow aggregate, a workflow service with
details providers, VanillaBP's BPMS double, a BPMS half played by the test, and the same cockpit
server. An event is reported, the transaction commits, and the test reads what arrived. That
duplication between the two platforms is deliberate - the neutral core being right says nothing
about a platform's glue ever calling it.

That cockpit server is `test-support`, and the five BPMS repositories read it from there rather
than holding a copy. It is a published module because a test classpath cannot read another
repository's test classes, and it lives in `src/main/java` for the same reason. A test asks it
everything over HTTP: a Quarkus extension test initializes its test class twice, once while the
application is built and again inside the class loader of the running application, and the two
copies share no static field. Three numbers are system properties, so a repository whose reports
travel through a cluster waits longer without a class of its own:
`businesscockpit.test-server.wait-millis`, `businesscockpit.test-server.quiet-window-millis` and
`businesscockpit.test-server.quiet-wait-millis`. Its port comes from `OneFreePortPerJvm` of
`io.vanillabp:test-utils`.

The tests also check on both platforms what VanillaBP says about this extension's own
annotations. Two providers of one user task whose versions overlap stop the application from
starting. A provider which names a version the BPMS does not hold is named while the application
boots. A provider which is not public is named in the startup report of handler methods nobody
sees. The platform does all three, and only a booted application shows whether the platform's glue
code registers the contract behind them.

The configuration is asserted twice for the same reason, and there it is the binding rather than the
glue: each platform boots an application whose configuration carries every shape version 1 had - a
list, a group hierarchy as a map of lists, a workflow and one of its user tasks with sections of
their own, timeouts written as ISO-8601 durations, and a workflow module's own defaults file. On Quarkus a misspelled key is asserted as well, because there
it keeps the application from starting.

Coverage is measured separately per platform for the same reason, and the two numbers are published
next to the repository's other two. The Kafka transport is asserted against the Kafka client's own
test double, which is where the content of a message belongs, plus one report through a broker in a
container - what only a broker shows is that the producer this extension configures connects at all
and that what it sends is readable by somebody else. That one test needs a Docker daemon.

```bash
mvn -pl extensions-commons/core,extensions-commons/spring-boot -am install
```

Quarkus tests load the extension from the local Maven repository, so they need `install` rather than
`package`. `mvn spotless:apply` runs before every commit; the formatter is configured for this
subtree only.

## Noteworthy & Contributors

VanillaBP was developed by [Phactum](https://www.phactum.at) with the intention of giving back to
the community as it has benefited the community in the past.

![Phactum](../readme/phactum.png)

## License

Copyright 2026 Phactum Softwareentwicklung GmbH

Licensed under the Apache License, Version 2.0
