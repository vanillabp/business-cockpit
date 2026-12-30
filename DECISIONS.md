# Decision log

The decisions this repository's code points at. A number is handed out once. It is never reused and
never renumbered, so a citation stays resolvable. A decision which is overturned keeps its entry.
That entry is marked as superseded and names the entry which replaced it.

A citation in code reads `see decision 3 in the repository's DECISIONS.md`. It names an entry of
THIS repository only. A decision the platform shares has its own entry in
`adapter-platform-integration`, written from that side. One a BPMS half of the extension shares has
its entry in that adapter's repository. A pointer into another repository is the fragile kind this
log exists to avoid.

### 1. The generated BPMS API client names its own dependencies

`apis/bpms-api/client` used to get everything it compiles against from the cockpit's `commons`
artifact. That artifact brings Spring Boot, Spring Data MongoDB and Spring Security with it. The
generated code touches none of them. The OpenAPI generator's Feign library with `interfaceOnly`
emits Feign, Jackson and `jakarta.annotation`, and nothing more.

The client now names those nine artifacts itself. `extensions-commons` has to stay free of both
platforms, and it cannot use a client which pulls a web framework into every consumer. The two
consumers the client already had declare `commons` on their own, so nothing they use went away.

### 2. The neutral half of the extension compiles against no platform integration - the price it names superseded by decision 15

`extensions-commons/core` sees the two VanillaBP SPI artifacts, the platform-neutral
`migration-adapter` and the cockpit's own API artifacts. It does not see
`vanillabp-spring-boot-integration`, `vanillabp-quarkus-integration`, Spring or CDI.

The price is easy to see. Each platform module carries a `TransactionRunner` of its own, doing what
the platform's own runner does. What it buys is that no feature can quietly exist on one platform
only. VanillaBP asks this of every extension, and its own sample extension is built that way, so a
reviewer of either repository expects this shape.

Note (2026-11-22): Since decision 120 `extensions-commons/core` no longer sees `migration-adapter`.
It sees the extension SPI of VanillaBP and the cockpit's own API artifacts.

### 3. An outbox entry carries identifiers, and the event is built when it is dispatched - the moment the event is built superseded by decision 26

By contract, VanillaBP's outbox holds at most 2048 characters of arguments per entry. Version 1
serialized the whole event into the entry, and that does not fit any more. An entry now carries the
kind of event, the adapter id, the identifiers of the task and the workflow, the task definition,
the BPMN element id, the event's own id and its timestamp.

Everything else is read while the entry is dispatched. The BPMS half is asked what it knows now, the
application's details provider is called, the titles are rendered, and the result is sent.

Two things follow from that, and both are wanted. Several pending reports about one task collapse
into one, because the surviving entry reports what the discarded ones would have reported. And a
change a details provider makes to the workflow aggregate is committed while the entry is
dispatched, not with the transaction the BPMS event arrived in. A provider which writes is writing
later than it looks.

### 4. The idempotency key of a report names the operation, the BPMS, the entity and the kind - which of two entries of one key survives superseded by decision 26

A task or a workflow gets `<operation>|<adapterId>|<taskId or workflowId>|<eventKind>`. The
registration of a workflow module gets `<operation>|<workflowModuleId>`. Every key starts with the
operation, the way the core's own keys do.

So two pending updates of one task share a key and only one of them survives. That is the point and
not a side effect: by decision 3 the survivor reports the current state. The BPMS' own event id is
deliberately left out of the key, and so is any clock reading. Version 1 built an event id from
`System.nanoTime()`, which turned every repetition into a new event.

The keys are a persisted contract. An entry written before an upgrade is deduplicated after it. So
an operation is never renamed, and the rule a key is derived by never changes.

### 5. The extension dispatches its own operations, and routes them by adapter id

The operations are `businesscockpit:PUBLISH_USER_TASK_EVENT`,
`businesscockpit:PUBLISH_WORKFLOW_EVENT` and `businesscockpit:REGISTER_WORKFLOW_MODULE`. All of them
are `Election.OWN_DISPATCH`. The core elects nothing here, the extension dispatches them itself.

The adapter id an entry carries says which BPMS half serves the dispatch. The election answered that
id when the event was observed. If no BPMS half is registered for the id, the dispatch ends with a
message which names the registered ids and the three artifacts one comes from.

### 6. A workflow module registers itself through the same outbox, once the application is up

The registration is an outbox entry like every other report. So a cockpit server which is down while
the application starts does not stop the application from booting. The entry is written, the boot
goes on, and the outbox keeps trying.

The entry is written once the application is up, not while its workflow modules are deployed. On
Quarkus the outbox store creates its table in a startup observer of its own, and that observer runs
after the deployment pipeline. An entry written any earlier would find no table. Both platforms
write at the same point, so the two halves stay comparable.

### 7. The `version` attribute of `@UserTaskDetailsProvider` is reserved and refused - who refuses it superseded by decision 16, the refusal itself by decision 24

Version-aware matching means picking a different method for each deployed version of a process. The
events this extension reacts to carry no process version. A task listener says which task fired, not
which version of the model it came from.

Version 1 documented the attribute and never read it, so applications wrote it and believed it
worked. A value is now refused while the application starts. The message names the attribute and the
two attributes to match by instead. For an application which left the attribute alone, nothing about
the annotation changes.

Superseded by decision 24: the events do carry a version now. The platform passes it with every
call of a handler, so there is something to decide by. Refusing the attribute would leave the
Business Cockpit behind what `@WorkflowTask` has always been able to do.

### 8. The outbox store of an entry is VanillaBP's answer for the workflow aggregate

An entry of the extension is written into the store which the transaction of the workflow aggregate
reaches. That is the store VanillaBP attributes to the aggregate the report is about, and it is
where an entry of the core about the same aggregate is written. An application with a store per
persistence, or with a store of its own for one aggregate, is served the way it expects.

The extension never attributes a store itself. It asks the platform's `PhaseTwoOutboxResolver`.
That is a bean on Spring Boot, and the Quarkus integration offers it as one too. So both platforms
are served by the same answer.

Two simpler shapes were tried first, and both were wrong.

- One store for the whole extension. An application whose stores all come from
  `PhaseTwoOutboxAware` beans has no plain store bean at all, and it was told to add a data source
  it already had. An application with two persistences did not boot, although the platform
  attributes a store to every aggregate of it. And where one of two stores was marked as primary,
  entries went into a store the aggregate's transaction never reaches. That is the one thing an
  outbox must not do.
- A resolution of the extension's own. Which of the platform's two default stores serves which
  persistence, and whether a default is switched on and usable at all, is knowledge of the platform
  integration. An extension does not compile against one (decision 2). So the copy refused an
  application which the platform serves. And where the platform refuses, the copy returned the
  store of the other technology, which writes an entry next to the aggregate instead of into its
  transaction.

A report made through `BusinessCockpitService` knows the class of its aggregate, and the store is
asked for that class.

An event a BPMS observed carries a workflow module, a BPMN process and a serialized id, but no
class. It does not have to. `@WorkflowService` declares both halves: the aggregate the service is
written for, and the BPMN processes it serves, the primary one and the secondary ones. VanillaBP
read those annotations while it built the process services, and
`ExtensionHandlers#workflowAggregateOf` names the aggregate a process works on (decision 16). So
every BPMN process of the application turns into an aggregate class while it boots, and that class
into VanillaBP's answer about the store.

The lookup is keyed by the workflow module AND the BPMN process. Two modules of one application may
serve a process of the same name, because a module is the boundary which makes that legal. Their
aggregates may live in different persistences, so a key without the module would write the reports
of one module into the other's store.

Two workflow services may declare one BPMN process of one workflow module for different
aggregates. That is VanillaBP's case to decide (decision 16). It serves the process with the class
it found first, warns about the other, and names only that first class to an extension. So the
entry is written for that class, and nothing more is logged about it.

A report whose BPMN process belongs to no workflow service is refused, and the message names the
declared processes, because nobody can say where that report goes. An application with a single
store is spared even that. With one store there is nothing to decide.

The registration of a workflow module belongs to no aggregate at all. It is written in a transaction
of its own, so any store carries it correctly. But it has to be the same store after a restart,
because the same registration in two stores would be sent twice. So the store taken is the one of
the module's first aggregate by class name. The aggregates of a module are known, because VanillaBP
says which module deployed which BPMN process while it wires them.

Every workflow aggregate of the application is resolved once while it boots, the way VanillaBP
validates the outbox of its own process services. A store which cannot be attributed then ends the
boot with the platform's own message. It does not show up later inside the transaction of the first
report.

### 9. One event class per side, with the kind as a field

Version 1 had one class per kind of event, twelve of them, because its publishing dispatched on the
class. The extension has `UserTaskEvent` and `WorkflowEvent`. Each of them carries the kind, and the
transports switch on it.

In the mappers the four kinds still look alike. The cockpit's API declares one schema per kind, and
the generator made four classes for them. Folding the four mappings into one would mean converting
between generated classes, and converting a timestamp is the kind of thing which goes wrong without
anybody noticing.

### 10. The outbox store is the one the workflow aggregate's transaction reaches - the Quarkus half superseded by decision 12

*Merged into decision 8 on 2026-10-12, before the 1.0 release.* Decision 8 now says that an entry
goes into the store the transaction of its workflow aggregate reaches, on both platforms.

### 11. A failed report says whether repeating it can help - 501 changed by decision 42

The outbox repeats what a dispatch threw. That is right for a cockpit server which was restarting,
and wrong for a report the server will refuse every time. An entry retried forever sits in the store
and hides the defect. So the transports classify what they get back.

Over REST a status the server blames the client for ends the entry for good. That is anything from
400 up to 499, except the two which mean "later". 503 and 429 mean "not now". They give the entry
back with the time the server named in `Retry-After`, so the dispatching thread is free while the
entry waits. Everything else is repeated with the store's own backoff. An entry a workflow module adds
to the history is dropped with a warning instead, if the server does not know this report.

Over Kafka the client's own classification is used. It marks as retriable a broker which is busy,
gone for a moment, or leading another partition now. Everything else is about the record itself: a
topic which does not exist, a message larger than the broker takes, or a client which may not write
there.

An entry naming an adapter id no BPMS half serves stays repeatable, because the jar carrying that
half may be missing from one deployment and back in the next.

### 12. The store of an entry is VanillaBP's answer, asked while the application boots - the shared-store rule superseded by decision 13

*Merged into decision 8 on 2026-10-12, before the 1.0 release.* Decision 8 now says why the
extension asks the platform's resolver and never attributes a store itself, and that every
aggregate is resolved while the application boots.

### 13. The BPMN process an event names is what its outbox store is looked up by - how it is looked up superseded by decision 16

*Merged into decision 8 on 2026-10-12, before the 1.0 release.* Decision 8 now says how the store
of an event a BPMS observed is found through the workflow module and the BPMN process, and where
the registration of a workflow module is written.

### 14. The configuration keeps the version 1 keys

An application upgrades to version 2 by changing a dependency. That the Business Cockpit is now an
extension of the VanillaBP platform is a detail of this repository. No application should have to
rewrite its configuration to learn about it. So the keys stay the ones version 1 read, in the places
it read them: `vanillabp.cockpit` for what holds for the whole application,
`vanillabp.workflow-modules.<id>.cockpit` for one workflow module, and
`vanillabp.workflow-modules.<id>.workflows.<process>.cockpit` with its `user-tasks.<task>.cockpit`
for the two levels below. Lists are lists again, and the group hierarchy is a map of lists again,
because that is how an application already wrote them.

Neither platform reads anything below `vanillabp.cockpit` by itself, so the extension binds that
tree. On Spring Boot it is a `@ConfigurationProperties("vanillabp")` overlay, on Quarkus a second
`@ConfigMapping(prefix = "vanillabp")`. That is the pattern the platform documents for an adapter
which contributes keys of its own. Both hand one neutral object to the core, and the core parses and
validates it. So a port which is no number, or a timeout which is no span of time, gets the same
message on either platform. On Quarkus the mapping is also what lets the application boot. A key
below `vanillabp` which no mapping declares ends the startup there, which is why every key the
cockpit reads is declared, including the one key its Process-Engine-API half reads.

A misspelled key runs into that strictness, and so does a version 1 key which is gone. On Quarkus
the build ends and names the key, together with the key it was nearest to or with whatever became of
it. On Spring Boot such a key is ignored. That difference is the platform integration's decision
about the two frameworks, not this repository's.

These keys do not come back. One reason each:

- `rest.log`: the client logs through SLF4J, so the logging configuration switches it on. Set the
  logger `io.vanillabp.cockpit.bpms.api.v1_1.BpmsApi` to `DEBUG`.
- `rest.additional-get-parameters.<name>`: it appended query parameters to GET requests, and every
  report is a POST.
- `rest.retry.enabled`, `.max-attempts`, `.period`, `.max-period`: a failed report waits in the
  outbox and is repeated from there. `vanillabp.outbox.*` configures that.
- `kafka.group-id-suffix`: it made a consumer group unique, and the extension only produces.
- `jwt.hmacSHA256-base64` and `jwt.cookie.*`: version 1 bound them and read them nowhere, and the
  cockpit server configures its own tokens.
- `group-hierarchy-bean-name`: the hierarchy is configuration, and which groups may see a workflow
  module is answered by the `WorkflowModuleDetailsProvider` bean. A hierarchy which changes while the
  application runs comes from a bean, see decision 88.
- `workerId`: it named the instance a report came from, and the extension takes the host name for
  that and asks for nothing.
- `spring.application.name`: only the Camunda 8 exporter path read it, and that path is gone.
- `spring.kafka.consumer.*` and `camunda.zeebe.kafka-exporter.topic-name`: version 1 also consumed a
  topic a Camunda 8 exporter wrote, and version 2 learns the same from the listeners it puts into
  the models.
- The Camunda 8 keys below `vanillabp.workflow-modules.<id>.adapters.camunda8`: a worker of the
  cockpit is a worker on the same cluster, and it is opened the way the Camunda 8 adapter opens its
  own, so the adapter's keys are read rather than copied. `workflow-visibility-timeout` is gone
  together with the waiting it configured. A report about something the cluster has not exported yet
  goes back into the outbox, and `vanillabp.outbox.block-after-attempts` says how long it keeps
  coming back. The adapter's key of that name is read in the one place where the extension does wait
  after all: on a Camunda 8.8 cluster a listener job has to ask for the call hierarchy of its
  process instance, because the job does not carry its root, and the answer comes from the same
  lagging storage the adapter waits out. The time between two attempts of a report is not that
  number. It stays the extension's own, because it is multiplied by the attempts the outbox allows:
  ten seconds there would mean five hundred seconds of waiting per report.
- `io.vanillabp.businesscockpit.tasklistener.prefixes`,
  `io.vanillabp.businesscockpit.executionlistener.prefixes` and `io.vanillabp.deployment.priority`:
  entries of an in-memory map of version 1's deployment, never keys of a configuration file. A job
  type of this extension is recognized by its own prefix.

One behaviour of version 1 comes back with its keys, and it is worth naming. The token client of the
client-credentials flow configures its own connection. It inherits nothing from `rest.*`. So an
authorization server behind another proxy, with another certificate or a slower answer, stays
reachable. What the flow does not say for itself falls back to the default, not to what the cockpit
server's client uses.

Where the keys stand is the cockpit's business. How the levels are asked is not. VanillaBP walks the
levels of every plug-in the same way (decision 7 of `adapter-platform-integration`), and the
cockpit hands it one section per level instead of writing a second walk. The names stay
`vanillabp.cockpit.*`, and the order lives in one place for every plug-in. That walk also knows a
position per configured adapter at every level. This extension does not use it yet: nothing binds
those keys, and a position nothing binds is not one an application can write.

Two keys move into the cockpit's own tree instead of being read out of Spring's.
`kafka.bootstrap-servers` and `kafka.properties.*` are what version 1 took from
`spring.kafka.bootstrap-servers` and `spring.kafka.producer.*`. The extension builds its own
producer now, on both platforms. One key is new with the Process-Engine-API integration:
`process-engine-api.remembered-user-tasks` sizes what that half remembers between a delivery and its
dispatch.

What was mandatory per workflow module stays mandatory per workflow module, and there is no global
default for it. Version 1 had none either. A `ui-uri-path` written once for every module would
promise something the cockpit cannot keep, because the modules answer at different addresses. Every
setting is read and validated while the application starts, not when the first event arrives, so a
developer works from the log of the first boot.

### 15. The extension is handed the transaction of the workflow aggregate, never one of its own

An outbox entry of the extension has to be written in the very transaction which persists the
workflow aggregate it reports about. The extension cannot say which transaction that is. An
application may have contributed a `TransactionRunnerAware` bean for that aggregate, or a runner
which serves every aggregate no aware bean covers. Neither is visible to something which compiles
against no platform integration.

So the extension injects `TransactionRunnerResolver`, a bean of both platforms, and asks
`#resolveFor(workflowAggregateClass)` for every entry. That is the same question the process
services ask, and where the application contributed nothing it is answered with the platform's own
runner. One entry belongs to no aggregate, the registration of a workflow module. It asks for the
root of the type hierarchy, which is the runner serving every aggregate nobody claimed.

The two runners the platform modules used to carry are gone with it. They opened a transaction of
their own, and that was the defect, not the duplication. Wherever an application had a runner of its
own, the entry then rode a different transaction than the aggregate. The copies also dropped
`beforeCommit`, the rollback-only verdict and the recognition of an optimistic-locking failure. A
caller which promised a running transaction and brought none now reads the platform's refusal
instead of one of ours, and that is the same message a workflow task produces.

### 16. What the application declared is VanillaBP's answer, per workflow module and BPMN process

Decisions 7 and 8 both rest on the `@WorkflowService` annotations of the application: which
aggregate a BPMN process works on, and what a method wrote into the reserved `version` attribute.
The extension used to read those annotations itself, once per platform, unwrapping whatever proxy
Spring or ArC had put around the bean. That second reading never saw the same methods as VanillaBP's
own.

It asks instead. `ExtensionHandlers#bpmnProcessesOf` names the BPMN processes a workflow module
holds, and `#workflowAggregateOf` names the aggregate one of them works on.
`HandlerContract.Builder#validatingAnnotation` runs the `version` check while the scan still holds
the method, so the refusal names the annotation, the class, the method and this extension.

Three things follow.

The store of an event is looked up by the workflow module AND the BPMN process. Before, it was keyed
by the process alone. Two modules of one application may serve a process of the same name, because a
module is the boundary which makes that legal, and their aggregates may live in different
persistences. So the old key wrote the reports of one module into the other's store.

A provider which is not public is no longer refused here. It is not wired either way, and
VanillaBP's startup report about the handler methods nobody sees names it. That is the answer the
defect deserves.

And the old refusal of two aggregates on one process does not come back. Two workflow services which declare one BPMN
process of one workflow module for different aggregates are VanillaBP's case to decide. It serves
the process with the class it found first, warns about the other, and tells an extension about that
first class alone. So the entry is written for that class, and a report naming another one is served
with it instead of being refused. Nothing is logged about it either. The boot said what there was to
say about the other class long before the first report was written.

The same rule holds everywhere else in this extension. It validates the way the core and the
adapters do. What they let pass with a warning it lets pass with a warning of the same kind, and
what ends the boot there ends the boot here. Seeing a defect from another angle does not make an
extension stricter, and being optional does not make it more lenient.

### 17. A details provider is asked a question, so the platform saves nothing after it

A `@UserTaskDetailsProvider` and a `@WorkflowDetailsProvider` are called to fill a report. They
answer what the cockpit should show, and answering a question does not change a case. VanillaBP
saves the workflow aggregate after a `@WorkflowTask` method returned. It does not save it after a
details provider returned, on any of the three ways a provider is reached: the report of a user
task, the report of a workflow, and the read behind `BusinessCockpitService.getUserTask`. Only the
last of them used to say so.

The old behaviour cost concurrency in a place which does not need it. A report is dispatched after
the engine's transaction committed, on the outbox's own thread, while the application may be working
on the same case. A save which belongs to the reporting run then competes with the writes of the
workflow itself, and one of the two reads the version conflict.

An application which really wants to change something in a provider calls `save` itself and carries
what follows from it. That differs from a `@WorkflowTask` method on purpose: the one is meant to
write, the other is not.

Only the save of the platform is switched off. A persistence which writes the changes of a managed
object by itself, which is what JPA's dirty checking does, still writes them when the transaction
commits. So the sentence for the reader is not "a change here has no effect". It is "change nothing
here, and if you do it anyway, it is your change with your consequences".

Two stricter ways were weighed and left alone.

The first was running the provider in a read-only transaction. Under JPA that would make the promise
true, and it would break what is allowed: an application which deliberately saves in a provider, and
every other write the same transaction carries, the outbox entry of the report among them. A
reporting run which may not write cannot record that it reported.

The second was detaching the aggregate before the call. That hides the writes, and it hides the
aggregate with them. A detached JPA entity throws as soon as a provider touches a lazy association,
which is what reading a case usually comes down to. A rule which turns the ordinary use of the
parameter into an error is worse than the leak it closes.

### 18. The timestamp of the event decides which report the cockpit stores

VanillaBP's outbox gives its entries no order. It dispatches them in parallel, and an entry whose
dispatch failed comes back after entries planned later have gone through. So the reports about one
user task or one case reach the cockpit in an order which is not the order they happened in. A
change can arrive after the change which followed it, and an end or a change can arrive before the
creation. Some creations never arrive at all. The Process-Engine-API half reports a case together
with its first user task, so a case which never had one is first reported by a change. And a cockpit
added to a running system hears of older cases the same way.

The cockpit weighs every report against what it already holds. It weighs by the timestamp of the
event, not by the moment the report arrived. A user task and a case each carry `latestEventAt`, the
timestamp of the event behind the latest report the cockpit stored. The next report is weighed
against that. `updatedAt` cannot serve for it, because it is audit information and every save
overwrites it with the cockpit's own clock. The decision is made in `UserTaskService` and
`WorkflowlistService`, not in a controller. So every way in is held to it alike: version 1 and
version 1.1 of the REST API, and Kafka.

A report carries the state of its event (decision 26). Which fields of a report the cockpit then
writes is decision 19. Who sees a user task is set by the report which creates the task, and no
later report changes it (decision 54).

#### A report about a record the cockpit holds

- A report older than what is stored changes nothing.
- An end is never undone, so nothing which arrives after it clears `endedAt`.
- A change writes every field it carries onto the stored record, and a field it leaves empty is
  written as empty. Unlike the mapping of an end in decision 19, `toUpdatedWorkflow` has no `IGNORE`
  strategy. For a case the fields are `initiator`, `updatedAt`, `updatedBy`, `source`,
  `workflowModuleId`, `comment`, `bpmnProcessId`, `bpmnProcessVersion`, `businessId`, `title`,
  `uiUriPath`, `uiUriType`, `accessibleToUsers`, `accessibleToGroups`, `details` and
  `detailsFulltextSearch`. The cockpit keeps `id`, `version`, `reportedAt`, `latestEventAt`,
  `createdAt`, `endedAt`, `targetGroups` and `dangling`. So a record created by a change is only as
  complete as its latest change.
- A creation of a record known only from its end fills in what the end could not report. Its start
  replaces the start the end gave the record.
- A creation of any other record the cockpit holds compares its timestamp with the stored
  `createdAt`. If the creation is earlier, its timestamp becomes the new `createdAt`. Nothing else
  is taken from it, and `latestEventAt` stays. The report which created the record is newer, so the
  rest stays as that report stored it. If the creation is at the same time or later, nothing is
  stored, and the log says so, as for any report which changes nothing. The rule only compares two
  timestamps, so it holds for every record, however it got its start. It is
  `OrderOfReports.isEarlierThanTheStoredStart`, used by `WorkflowlistService.reportCreatedWorkflow`
  and `UserTaskService.reportCreatedUserTask`.

#### A report about a record the cockpit does not hold

Every report creates the record. A record without a start would break the user interface: the
schema `apis/official-gui-api/openapi/v1.yaml` requires `createdAt` on `UserTask` and on
`Workflow`. So `createdAt` is never empty.

- A creation creates the record as it is.
- A change creates it with the mapping a creation uses as well, `toNewWorkflow` for a case. So it
  holds everything the change reports and nothing else. `createdAt` and `latestEventAt` are the timestamp
  of the change, because a change does not say when the record began and this is the closest answer
  there is. `reportedAt` is the cockpit's own clock, and `endedAt` stays empty. The rule sits in
  `WorkflowlistService.reportChangedWorkflow` and `UserTaskService.reportChangedUserTask`.
- An end creates the record, ended. The creation may still be waiting in the outbox, and a dropped
  end would leave a task the cockpit shows as open for good. The four ends of the BPMS API,
  `UserTaskCompletedEvent`, `UserTaskCancelledEvent`, `WorkflowCompletedEvent` and
  `WorkflowCancelledEvent`, have an optional `createdAt` in version 1 and version 1.1. The Kafka
  messages have `created_at`: the four messages of version 1, and the two created-or-updated
  messages which version 1.1 also uses for ends, where the field is only read from an end. The
  server sets `createdAt` from that field. If the field is empty, it takes the timestamp of the end,
  the earliest moment the cockpit knows of. Only such an end sets `knownFromItsEndAlone`, the
  property of `UserTask` and `Workflow` which marks a record that waits for its creation.

`extensions-commons` takes the start of an end from the answer of the BPMS half.
`UserTaskDetailsPrefill` and `WorkflowDetailsPrefill` have an optional `createdAt`, and only the
report of an end sends it. Both keep their constructors without the field, so a half which does not
fill it needs no change. A half fills it if the event it reports carries the start. It leaves it
empty if it could only ask the engine, because decision 26 rules out a read at that moment.

A changeset fixed the records stored before there was a start for them. It gave them their end as
their start and set `knownFromItsEndAlone`, so they still accept their creation. If the end is
missing too, it takes the latest event the cockpit knows of, and after that the moment the cockpit
stored the record.

#### What it costs

A record created by a change starts at the time of its first change, and a record known only from an
end which does not say when it began starts at its end. That stays until the creation arrives, and
for good if it never does. The other way round would be worse: a creation which never comes would
keep the record out of the list for good. So the same case can look different for a while,
depending on which report came first.

A creation which corrects the start writes to a record it used to leave alone. A record whose start
changes shows up again in the update stream of every browser which shows it.

### 19. An end overwrites what it reports, and a field it left empty counts as not reported

An end carries the same fields as a change. That is what lets the list of finished work show the
data a case was finished with. A BPMS does not always still have those fields. Camunda 7 reads an
ended task from its history, and history keeps no variables. The Process-Engine-API answers out of a
store which may have been cleared by the time the report is sent. The report goes out anyway,
because a completion which never arrives leaves a task the cockpit shows as open for good. Such a
report then carries little more than the identifiers and the timestamp.

Such an end overwrites nothing. Every field it does not report keeps the value the cockpit holds,
and every field it does report replaces it.

Each mapper used to list field by field what an end may not write. Whatever nobody had thought of
fell through MapStruct's default and was written as `null`. What fell through was the due date the
task list sorts by, the titles a task is found under, the business id, the version of the process,
the sub workflow, the comment, the way notifications are to be delivered, and for a case who started
it and who may open it. Only the business data was held back.

A field which was not reported usually arrives as `null`, and there the mappers say the rule with
MapStruct's `IGNORE` strategy. Maps and lists arrive empty instead. A report builds its collections
whether it fills them or not, and over Kafka it could not do otherwise, because protobuf gives a map
and a repeated field no presence information. So an empty collection counts as nothing reported.
Both ways in answer alike. A workflow module writing to a topic reports what one calling the server
reports, and a rule which held on one of them only would turn the choice of transport into a
business decision.

The price is a report which can no longer empty a collection. Once the cockpit holds an answer, a
workflow module cannot say that a case has lost its title, or that nobody may open it any more. The
other way round would be far worse. A BPMS which has forgotten the case would erase what the cockpit
knows, at the moment somebody opens the finished list to look at it. A module which really wants the
readers of a case narrowed reports that as a change, before the end.

One field is cleared by an end on purpose. Who ended a user task is written as reported, and nobody
reported means the process ended it. The notification poller reads that field to tell a completion
by somebody else from one the reader did themselves, so a name left over from an earlier report
would name the wrong person.

Note (2026-10-12): Since decision 26 a report is built at the event. Camunda 7 no longer reads an
ended task from its history, so the first example above is out of date. The rule of this entry
stays as it is.

### 20. The warning about a writing details provider is VanillaBP's, and this extension adds none

A `@UserTaskDetailsProvider` and a `@WorkflowDetailsProvider` run while a report is built, and they
can still change the workflow aggregate. VanillaBP does not save after them (decision 17). But a
persistence which writes the changes of a managed object by itself still writes them when the
transaction around the provider commits. Where that transaction is not the application's own, the
provider is a second writer beside the application (decision 26 says when that is). A case which
cannot notice a second writer then loses a change without a word. It is the same defect as two
branches of one model writing one aggregate, with the report in the place of the second branch.

VanillaBP warns about such a handler while the application boots, over the handler contracts an
extension registered. The warning is about what a handler is allowed to do, not about what one did.
So both handler contracts of this extension say while they are wired that their providers never
write. VanillaBP reads that statement where it wires the methods, long before anybody calls one, and
the check about a second writer passes over them. Without it, every application with the Business
Cockpit would read that warning at every start, about something VanillaBP never does. A warning
which is always there is one people stop reading. The platform wrote the same rule down from its
side, and it names the Business Cockpit as the case the statement was built for.

The statement is what the contract promises VanillaBP, not a lock on the provider. A provider which
writes the aggregate anyway is written to the database by a persistence which writes managed objects
by itself, and an aggregate without a version attribute still loses the application's change without
a word. What ended is the report at every start, not the effect. The sentence for the reader stays
the one of decision 17: change nothing in a provider, and if you do it anyway, it is your change with
your consequences. The wiki page `Architecture` says this next to what a report carries.

The warning is still alive for a handler which may write. An extension which registers a contract
without that statement is reported exactly as before. A test of this repository boots such an
extension next to the cockpit and reads both answers: the line about the writing handler, and no line
about the details providers.

The extension adds no check of its own. The condition is the platform's to answer. Whether a
persistence notices a second writer is `AggregatePersistenceAware#detectsConcurrentModification`, a
method of the application's own persistence, and an extension which compiles against no platform
integration reaches neither the bean nor its answer. What it could read instead is the version
attribute on the class. That is the DEFAULT behind the method, not the method itself. A check of our
own would therefore warn about a store which notices a second writer some other way and said so, and
being stricter than the core is what decision 16 rules out. Two warnings about one aggregate would
also say one thing twice.

### 21. A question of the service works in the caller's transaction, a report demands one

`BusinessCockpitService` offers two shapes in one interface. `aggregateChanged` reports something,
`getUserTask` asks something. They looked alike and behaved differently. The report was written into
the transaction the caller was in, while the read ran in a transaction of its own. So an application
could report a change and, in the same method call, read an answer which did not know that change.
Nothing in the interface said so, and nobody can guess it.

The read now runs in the form the platform calls `CURRENT_OR_NEW`: the transaction running on the
calling thread, and one of VanillaBP's own where nothing runs. Both halves are needed. Joining the
caller's transaction is what makes the answer match what the caller sees. The aggregate the details
provider is handed is then read in the caller's unit of work, which under JPA is the persistence
context holding the change nobody has written yet. Opening a transaction where nothing runs is what
keeps a REST controller answerable, because such a controller reads a task without a transaction of
any kind. The third form demands a running transaction. It would refuse that controller, and a
question may not do that.

One transaction wraps the whole read, not the aggregate alone. The BPMS is asked which task it
holds, then the aggregate is read for the provider. Two units of work would let those two describe
two different moments. On a BPMS whose store is a database of the application, which is the
Process-Engine-API, both reads then also sit in the caller's transaction instead of beside it.

A caller who brought no transaction pays for that with one open connection, for as long as the
engine takes to answer. For a remote engine that is an HTTP call. The exchange is worth it. A reader
who has to work out which of two moments an answer came from is worse off than one whose read is a
little more expensive. And a caller who already runs a transaction pays nothing, because the engine
was asked inside that transaction before.

Exactly one method of the service reads, so exactly one changed. The two reporting methods keep the
running transaction and nothing else, for the reason decision 15 gives: the entry belongs in the
transaction which persists the change it reports, and an entry committed on its own would tell the
cockpit of a change which is still free to roll back.

What they gained is a refusal of their own. The platform refuses a missing transaction with a
sentence about a BPMS half reporting from a worker thread. That is the right sentence for an adapter
and the wrong one for a workflow service which calls this interface. So the service asks whether a
transaction is open before it writes, and says what the application has to do. A runner an
application contributed itself may answer that it cannot tell, and then the refusal is left to that
runner.

Taking part in the caller's transaction has a price, and it is paid knowingly. A details provider
which changes the workflow aggregate now leaves that change where the caller will commit it, and a
persistence which writes the changes of a managed object by itself writes it there. So wherever a
provider writes on the read path, reading can end in a version conflict at the caller's commit.
Decision 17 weighed the two ways out and they stay rejected: a read-only transaction breaks the
outbox entry a reporting run has to write, and detaching the aggregate breaks every provider which
touches a lazy association. What is left is the sentence in the Javadoc of `getUserTask`, which a
provider reached by a read has to read: read only.

### 22. The transport is a bean an application replaces, and each platform answers whether it did

Version 1 declared its three publishing beans with `@ConditionalOnMissingBean`, and applications
used that seam to report their own way. Version 2 built the transport inside
`BusinessCockpitAssembly.transportOf` and handed it to the extension, so there was no bean left to
replace. Nobody decided that, it just happened, and a customer who used the seam could not upgrade.

The transport is a bean again. Spring Boot declares it `@Bean @ConditionalOnMissingBean`, Quarkus
`@Produces @DefaultBean`, and since Quarkus 4 `@Produces @Reserve`. The one interface carries the three methods version 1 spread over three
beans. The seam sits at the end of the outbox dispatch, not where the BPMS event arrives. So a
transport an application wrote is handed a finished report, and it inherits the repetition with a
backoff and the transaction of the workflow aggregate.

So `BusinessCockpitTransport` is a published contract, like the interfaces of
`io.vanillabp.cockpit.extension.spi` which the three BPMS halves implement. It lives in
`io.vanillabp.cockpit.extension.transport`, because that is where the two shipped transports are and
moving it would break the applications this decision is for. `BusinessCockpitConfiguration` is a
bean of both platforms for the same reason. An application which wants to wrap a shipped transport
builds it with `BusinessCockpitAssembly.transportOf(configuration)`, and without that bean it would
have to reimplement the transport instead of adding to it.

Whether an application brought a transport of its own is the platform's answer, not a property key.
`readAndValidate` takes it as an argument. The check stays in the neutral core, the message comes at
the same moment as every other configuration message, and no key can claim a bean which is not
there. Spring Boot reads the bean definitions of the type and counts the ones it did not contribute
itself. Quarkus asks the container for the beans of the type and looks for one which is not the
default bean. Both answers were settled while the application was built, and neither creates an
instance. The shipped transport loads a Kafka client an application may not have, and it is built
from the very configuration being read.

What such an application reads while it boots follows from that. Neither shipped transport is
missing any more, because the reports have a way out. A shipped transport configured next to a bean
of the application is named in one line, as a key the extension does not read. Saying nothing about
it would be the worst of the three answers. Both shipped transports next to a bean of the
application still end the boot. A shipped transport is what an own one wraps, and nothing says which
of the two was meant.

### 23. The details providers say while they are wired that they never write

*Merged into decision 20 on 2026-10-12, before the 1.0 release.* Decision 20 now says that both
handler contracts state that their providers never write, so VanillaBP's warning about a second
writer passes over them.

### 24. Both details providers pick their method by the version of the deployed process - what the dispatch reads again changed by decision 26

The extension reads the `version` attribute of `@UserTaskDetailsProvider`.
`@WorkflowDetailsProvider` has the attribute too. Both pick their method the same way VanillaBP's
own `@WorkflowTask` does. This replaces decision 7, which refused any value for the attribute.

What changed is the event. A task listener still says which task fired and not which model it came
from. But an event now travels in a reference which carries the version the BPMS reported, and the
platform passes it on with the call. Camunda 7 knows the version of every process definition.
Camunda 8 reports it with every job. An engine behind the Process-Engine-API fills in a version tag
if it wants to. So wherever the BPMS says anything at all, there is something to pick a method by.

This repository builds none of the selection. The platform keeps the version ranges of a handler
method in one place and answers all questions about them. It does so for its own three annotations
and for the methods of an extension alike. This extension only names the attribute which holds its
versions, and says that its calls carry a version. The platform decides which range covers which
deployment, how a version tag is resolved and when two methods are duplicates. A `@WorkflowTask`
method gets the same answer.

The version travels with the outbox entry, although the dispatch reads everything else again. An
entry names its event, and the version is part of that name. A model deployed while the entry
waited must not move the event to the method of the newer model.

Three things follow.

A method naming no version serves every version, so an application which never wrote the attribute
reports what it always reported. An application which wrote it under version 1, where it was
documented and never read, gets what it believed it had.

If the BPMS reports no version, only a method which names no version runs. A method which does
name one is reported while the application boots, so nobody waits for an event which never comes.
This is the platform's report about a method which serves no deployed version. It is a warning and
does not stop the boot, because during a rolling deployment a version may simply not be deployed
yet.

A method of a details provider does not take over the version range of its `@BpmnProcess`. A
`@WorkflowTask` method does, because that range says which generation of a model the workflow
service runs. Reporting to the cockpit is not the same as running the workflow. A range meant for
the one would quietly narrow the other.

Note (2026-10-11): Since decision 26 the dispatch no longer reads everything else again. A report is
built at the event and travels with its entry. Only the changes of decision 43 are still built when
the entry is dispatched. The version still travels with the entry as an argument of its
own, and it still names the event.

### 25. A report is to carry the state of its event, and the auditing id is the way there - superseded by decision 26 on 2026-09-17

A report is built when the outbox entry is dispatched, not when the event happened (decision 3).
The case can move on in between. So a report is right about the state of now and wrong about the
state the event left behind. VanillaBP offers two ways out, and this entry says which one the
Business Cockpit takes.

The first way is to carry the report in the entry. An outbox entry can hold bytes, which VanillaBP
keeps in a store of its own and hands back at the dispatch. The second way is to carry the name of a
state. An application which keeps a history of its workflow aggregates answers
`AggregatePersistenceAware#getAuditingId` with the state an aggregate stands at, and
`loadByIdAndAuditingId` gives that state back later.

The cockpit takes the second way.

The first way asks for something this extension cannot do. A report is more than the workflow
aggregate. The assignee, the candidates, the due date and the follow-up date, the business key, the
version of the deployed process and the variables a `@TaskParam` binds all come from the BPMS. The
extension asks the BPMS half for them while the entry is dispatched. The details provider runs after
that, on the event those answers filled in (`BusinessCockpitExtension#dispatchUserTaskEvent`). To
put the finished report into the entry, the BPMS would have to answer in the transaction of the
event. A remote engine cannot promise that. Its read model lags behind the engine. That is why a
BPMS half which may know the task in a moment asks for the entry to come back later. But at the
moment the entry is written, there is no entry yet which could come back.

Building the report early would also end what decision 3 bought. Several pending reports about one
task collapse into one because they would all say the same thing. Reports which each carry their own
bytes say different things, so none of them may be dropped.

Each call makes this choice, not a setting. Every report this extension plans is about an event,
and every one of them asks for the state of that event. There is nothing to switch on, and no report
of this extension asks for anything else.

What the BPMS answers still shows the state at the dispatch, and that is wanted. The assignee of a
task and its dates are facts of the engine, not of the workflow aggregate. The engine keeps no
history the extension could ask for by an auditing id. So these fields say what the engine says when
the report goes out. A reader finds this on the wiki page `Architecture`.

The extension cannot take this way yet, and the missing half is the platform's. When the extension
plans an entry, it holds the id of the workflow aggregate, not the aggregate. So it has nothing to
pass to `getAuditingId`. A report of a BPMS event never has the aggregate in hand. When the
extension dispatches an entry, it does not load the aggregate either. VanillaBP loads it inside the
handler call which runs the details provider (`ExtensionHandlerRegistry#invoke`), and a
`HandlerCall` carries no auditing id. The only way to `AggregateServiceContext`, which has both
methods, is `AggregateServiceFactory#createService`. On both platforms, the service bean behind it
is only built when an application injects it. So the platform needs two things: an auditing id it
can be asked for by the id of an aggregate, and a handler call which can be told to load the state
of the event. This extension follows once the platform has them.

### 26. The report is built at the event and travels with its entry - narrowed by decision 43, which builds a change the BPMS half cannot name right away when its entry is dispatched, and by decision 46, which does the same for a changed user task

This replaces decision 25. A report carries the state of its event, as 25 already decided. It gets
there the other way: the report is put together while the BPMS event is observed, and it travels as
the payload of the outbox entry. The dispatch sends what the entry carries and asks nobody anything.

Decision 25 chose the auditing id because we thought a report needed an answer from the BPMS which
only a later read could give. That was wrong. What a BPMS says about a user task is a copy of what
the application decided. The values reach the model, go to the application as
`PrefilledUserTaskDetails`, and may be changed there. Everything a report needs is at hand in the
event which triggers it.

We measured this on 2026-09-17 in the three BPMS halves. The Process-Engine-API half already builds
the whole prefill when the task is delivered, and keeps it until the dispatch reads it. The Camunda
7 listeners are built-in task listeners. They run inside the engine's own command, where every field
of the task is at hand without a query. On Camunda 8 the activated job carries the assignee, the
candidates, the due date and the follow-up date. The two BPMN names come from the model the adapter
deployed itself. A user task report written as JSON is about one kilobyte, and a payload may be one
mebibyte.

This fixes the case which used to lose data. While the cockpit server is down, the entries pile up.
Each of them used to be read hours later, against a case which had moved on. Now each of them says
what was true when it was planned.

A failure while the report is built is meant to be noticed. The details provider runs in the
transaction of the event, so a failure there fails the engine's work. On Camunda 8 the listener job
holds the transition until it is answered. On the Process-Engine-API the failure leaves the observer
the adapter calls and fails the delivery, so the engine offers the task again until the provider
works. The end of a task is the one event that engine does not repeat. Decision 10 of
`businesscockpit-process-engine-api-adapter` says what that costs. Only reading happens here, but
what is read has to be right. A defect which retries hide is a defect nobody fixes. The way to the
cockpit server is the other half, and it stays quiet. It runs over the outbox, and a cockpit which
is down for ten minutes is not worth a single error in anybody's log.

Corrected on 2026-09-18. The sentence about the end of a task mixes up two events, and the
Process-Engine-API keeps them apart. A completion ends a task because somebody asked the engine to
finish it. A cancelation is the engine taking the task away, for example through a boundary event.
We measured both against the API's reference implementation for an embedded Camunda 7 and against
the test application of that half. A completion reaches the engine through a phase-two outbox entry.
So a report which fails there fails that entry, and the entry comes back. An engine which takes part
in the transaction of the dispatch even hands the task back, and the next attempt reports the end.
A cancelation is the one event this extension gets only one shot at. Decision 10 of
`businesscockpit-process-engine-api-adapter` has the numbers. Every text of ours about tasks uses
these two words.

The idempotency key stays exactly as decision 4 wrote it. Only the direction of the discard turns
around. An entry used to be the intention to report. So the entry which waited was as good as the
one which came after it, and the newer call was dropped. Now an entry carries its report. Dropping
the newer call would keep the oldest state, and a user would read the first report of a step instead
of the last. So the reports of the two lists are planned through
`PhaseTwoOutbox#scheduleReplacingWhatIsStillWaiting`. It puts the newest call in the place of the
waiting entry, payload included. Waiting reports of one task still collapse into one, and that keeps
a backlog from turning into a flood of notifications. Putting the step into the key would do the
opposite, because every step would then keep an entry of its own. An entry which a dispatch has
already claimed is not replaced. Then two reports arrive where one was asked for, and the server
holds back the older one by the timestamp of its event (decision 18).

The registration of a workflow module is planned the old way, with `schedule` and without a payload.
It says that a module exists and where it answers. Both are read from the configuration and are the
same whenever the entry goes out. A second registration of one module says what the waiting one
says, so keeping the waiting one is right.

*Changed on 2026-11-12 by decision 88.* The group hierarchy of a module can now change while the
application runs, so a second registration may say something new. The registration is planned
through `scheduleReplacingWhatIsStillWaiting` now, see point 9 of decision 88.

An entry which outlives its own payload is sent with its identifiers alone, and a line in the log
names the case. The platform decided on 2026-09-23 that the retention of the outbox goes by the
entry. An entry which is still in the outbox keeps its payload, whether it waits or is blocked. A
dispatched entry loses entry and payload together after `vanillabp.outbox.retention`. A payload no
entry names any more is removed by age. So waiting alone can no longer cause this. What is left is a
write of the entry and its payload which never committed together. That can happen where MongoDB
writes outside a transaction. The extension answers it the way it answers an end whose BPMS said
nothing: the cockpit keeps what it stored before, because a report which never arrives would leave a
task open in the list for good.

This makes two sentences of older entries untrue. The event is no longer built when the entry is
dispatched, which is the second half of decision 3. And what the BPMS answers is no longer the state
at the dispatch, which was the last paragraph of decision 18 and a paragraph of 25. Decisions 3 and 25
keep their number and their text, and their headline says which part of them this entry replaced.
Decision 18 now says what holds today.

One effect is worth naming, because the wiki promised the opposite. A details provider which writes
the workflow aggregate used to be a second writer. It ran in the transaction of the dispatch, long
after the event, and wrote over what the application had changed in between. Now the provider runs
in the transaction of the event. Sometimes that transaction is the application's own: with an
embedded engine, and for every report through `BusinessCockpitService`. Then the provider's write is
the application's write, and there is no second writer left. When the event arrives on a worker
thread of a remote engine, the extension opens a transaction for it. A provider which writes there
is still a writer beside the application. Decision 17 says a provider is asked a question and
answers it, and that is still the way out in both cases.

### 27. The description of a cockpit user interface lives in this repository - where it lives superseded by decision 136

Version 1.0 does not ship a user interface per framework any more. It ships a description of what a
cockpit user interface has to do, precise enough that somebody can build one from it without
reading the React sources. The React application stays in the repository as the worked example of
that description.

The description is written in the skill format, as a `SKILL.md` with pages below `references/`, so
an agent can load it. It does not live in `vanillabp/skills`, where the other VanillaBP skills are.
It lives here, in `skills/business-cockpit-user-interface`.

#### Why not in the skills repository

The skills repository has one rule it stands on: a skill links the documentation instead of copying
it, so an agent ends up in the current wiki and not in a snapshot of it. A description of the GUI
API, of the module federation contract and of the types of `@vanillabp/bc-types` cannot follow that
rule. There is no other document it could link. It *is* the document, and what it describes is the
surface of this repository.

A copy of that surface in another repository goes stale at its own pace. Nobody who changes
`UserTaskService` here opens a pull request there, and nothing fails when the two drift apart. Kept
here, the description sits next to the code it describes. A change which breaks it shows up in the
same diff, and the reviewer of that change is the person who knows.

So `vanillabp/skills` gets a skill named `business-cockpit` which points here for everything about
the user interface. An agent finds the skill, and the skill leads it into this repository. That is
the rule of the skills repository applied, not bent.

#### Why the directory is named after the user interface

The directory is `skills/business-cockpit-user-interface`, not `skills/business-cockpit`. Two
reasons.

An agent matches the name of a skill against a task. It should load this one when somebody wants a
front end, not whenever the Business Cockpit is mentioned. A skill called `business-cockpit` here
would compete with the skill of the same name in `vanillabp/skills`. Two skills with one name in one
installation is a problem nobody needs.

And `skills/` here is a directory, not a repository. Other descriptions of this kind will follow,
for the cockpit server or for an extension of it, and each gets its own directory next to this one.
A directory named after the product would have taken the whole space.

#### What this means for maintenance

The description is a published surface of this repository, like the OpenAPI specifications and like
the wiki. Three consequences:

A change to the GUI API, to the module federation contract or to the types of the NPM packages is
not finished while the description still says the old thing. The description names the files it
describes, so `grep` finds what to read.

Where the description and the code disagree, the code is right and the description is the defect.
The description says so itself, at the top. That is the same rule the wiki follows.

Nothing in the description may be an unproven promise. Every sentence about behaviour in it was
read out of the code. Where the code said nothing, the text names the gap instead of guessing. A gap
somebody can see is cheaper than a promise which turns out to be wrong. Whoever builds a user
interface from this text has no second source to check it against.

#### Where this decision is referred to

- `skills/business-cockpit-creator/SKILL.md`, the paragraph saying why the text lives in
  this repository.
- the skill `business-cockpit` in `vanillabp/skills`, which points here instead of repeating.
- the wiki page `Customizing the user interface`.

#### Still open when this was written

The text stays German until it has been reviewed. Translating it into English is a task of its own.
The front matter stays English, because an agent matches a task against the `description` field.
Every file of the description says this in its first lines, and those lines go away with the
translation.

Note (2026-10-12): Since decision 63 the React application is no longer in this repository. So it
is no longer the worked example next to the description. The description in
`skills/business-cockpit-user-interface` stays, and the Git history keeps the sources it was read
from.

Note (2026-11-05): The maintainer renamed the directory to `skills/business-cockpit`, and the
skill's `name` with it. The skill no longer describes only a user interface. It now generates both
repositories of a cockpit: the npm repository of the user interface and the Maven repository of
the backend application. A name that says "user interface" would send an agent away from the
backend half.

Note (2026-11-05, later the same day): The name `business-cockpit` collided with the skill of the
same name in `vanillabp/skills`, which is the problem the second reason above warns about. The
maintainer renamed this skill to `business-cockpit-creator`, in `skills/business-cockpit-creator`.
The skill in `vanillabp/skills` keeps its name. It only tells an agent that the cockpit exists and
where to read more, and for building a cockpit it points to this skill.

### 28. An initiator is always set, and the application is the only one who knows it

The initiator is the user who caused something. A process started from a button in a user
interface has the person who pressed it as its initiator, and so does a user task which somebody
assigned to a candidate group or took for themselves. An action no user caused has no initiator,
and the answer for it is the constant `system`.

#### Why no BPMS answers this

Camunda 8 names nobody. The Process-Engine-API names nobody. Camunda 7 has
`HistoricProcessInstance#getStartUserId`, which `Camunda7CockpitBridge` reads, and the engine
fills it only where the application set an identity context of its own. None of the three says
anything about who changed a user task.

VanillaBP cannot fill the gap either. A details object is prefilled at the moment of the event, and
by then the security context of the logged-in user is gone. It is gone on a retry as well, so no
later moment knows more. Only the application can carry the user from its own request into the
report. It can only do that by writing the user down where the report can read it, which is the
workflow aggregate.

#### Why it has to be forced

The cockpit is hard to use without it. A list of cases which does not say who started them, and a
list of tasks which does not say who last touched them, leaves a reader with nothing to sort by
and nothing to recognize.

Unlike other missing values, this one cannot be added later. Once a case has run without an
initiator, nobody knows who started it. If the field is switched on later, new cases carry it and
the older ones stay empty for good. Nobody can explain that split to a user. A developer who forgets
this and finds out a year later has lost that year.

So the field is mandatory, and after a details provider has run there is a value in every details
object. Never `null`. A provider which wants to throw away what an adapter prefilled sets the
constant, and silence stops being an answer.

#### How it is forced

Two layers, because neither alone is enough.

The first layer is the start of the application. The property `initiator-source` has no default.
It says which of two ways this workflow module goes: `by-application` if the application sets the
initiator itself, or `system` if this module has no action a user triggers. The key is named after
where the value comes from, not after the value, because it settles who answers and not who the
initiator is. It resolves at three levels: the application, a workflow module and a single
workflow. The most specific level wins, like for every other key of this extension with several
levels. A module which reports to the cockpit and sets no value is a defect, and the application
does not start. The message names the module, says what the initiator is and that it cannot be
reconstructed, and spells out both values.

The second layer is the moment a report is built, and only where the first said `by-application`.
If there is still no value after the provider ran, the extension throws. Since decision 26 the
report is built in the transaction of the event. So this fails the engine's work, not only the
delivery. That weight is intended. A missing initiator is not a report which arrives late. It is a
case which will never be able to name its initiator.

The second layer alone would miss the case which matters most. A details provider is optional, and
an application without one still reports. A check inside the provider would never see the
application which forgot to write one. The first layer alone would miss a provider which exists and
leaves the field empty.

The first layer also keeps the promise that defaults stay compatible with version 1. In version 1
the initiator was optional. Turning that into an exception by changing a default would change the
behaviour without a word. A property with no default is not a default. The developer meets the
question once, at the first start, and answers it for good.

There is no grace period. An application moving from version 1 writes one line of configuration,
and `UPGRADE.md` says which.

#### What stays untouched

The order is prefill, then provider, then the rule. An adapter fills in what its BPMS knows. The
provider may set or overwrite it. Only what is still empty afterwards meets the rule. Prefilling
`system` before the provider would be wrong twice: it would overwrite the Camunda 7 value, and a
provider reading the object would see a value nobody ever gave.

One case is exempt. If the BPMS answers nothing at all, the extension reports an end without
details. The provider never runs then, and that report carries `system` whatever the property says.
An end has to be reported, and a configuration cannot answer for an event nobody was asked about.

One consequence is worth naming. A provider which deliberately calls `setInitiator(null)` to drop
a Camunda 7 value looks exactly like a provider which did nothing, and under `by-application` it
throws. The way out is the same constant, set on purpose.

The constant is `system`, the same string the cockpit server writes as `SYSTEM_USER`. The two live
in modules which do not see each other. So they stay two constants, and each names the other in its
Javadoc. `COCKPIT_USER`, which is `cockpit`, is a different answer and stays as it is: it means a
change the cockpit itself caused.

### 29. An empty answer of a BPMS is silence, and 1.0 says so in words rather than in a type

`BusinessCockpitService.getUserTask` promised that an empty `Optional` means the BPMS does not know
a task of that id. Two of the three BPMS cannot keep that promise. Camunda 8 answers from a search
storage which an exporter fills behind the engine. So a task created a moment ago is missing from
the answer, just like a task which has ended. The Process-Engine-API answers from what the asking
node was sent. That is a second way into the same gap, and entry 7 of its `GAPS.md` already says so.
Camunda 7 asks its own engine inside the caller's transaction, so there empty really means empty.

We measured the gap on Camunda 8 on 2026-10-01: 219 ms on 8.10.0-rc1, 649 ms on 8.9.21 and 1667 ms
on 8.8.39, each on an idle machine with one cluster. When the exporter lags behind, the gap is as
long as that lag.

#### What 1.0 does about it

No answer changes. What changes is what the two interfaces say about an empty answer, what the
Camunda 8 half writes into the log when it gives one, and what a test holds in place.

The Javadoc of `getUserTask` says three things. Empty means the BPMS said nothing about the task.
That covers a task which ended and a task the BPMS has not published yet. And a caller who reads it
as "there is no such task" claims more than it was told. The three `…OfAggregate` methods of
`BusinessCockpitBpmsBridge` say the same in their own words. The Javadoc of the type says that a
BPMS half must not answer empty to say that a task is over.

The two readers in `BusinessCockpitServiceFactory` have a comment which says what an empty answer
costs and what it does not do. Two tests hold this in place. An empty answer reports nothing to the
cockpit and ends nothing. And reading a task the BPMS says nothing about answers empty without
reporting.

The Camunda 8 half now logs both meanings on the two paths which were silent. Decision 8 of that
repository had already settled this, but it was only half done.

#### Why there is no third answer state

Javadoc gives an application nothing to branch on. To let a caller tell "gone" from "not yet",
`getUserTask` would need a third state, the way `WorkflowAwareness` has one. That changes the shape
of a published SPI. So it is an open question and not a repair, and the release gate says the cheap
way goes first for 1.0.

The cheap way is not a quick fix we will regret. Adding the third state later costs no more than
adding it now. Both interfaces can get a new question without breaking anybody.

`BusinessCockpitService` is implemented nowhere outside this repository. There is no `implements
BusinessCockpitService` in the whole workspace. The only implementation is the anonymous class which
`BusinessCockpitServiceFactory.createService` builds. So no application implements that interface,
and a method added next to `getUserTask` cannot break one.

The BPMS halves implement `BusinessCockpitBpmsBridge`. A question added there can be a default
method which answers "I cannot tell" until a half knows better. A half which never learns stays
correct.

So after 1.0 a third answer state can be added to both interfaces without breaking anything. The
words written now stay true whether that ever happens or not.

#### What was weighed and not taken

On Camunda 8, asking the partition instead of the index answers in 12 to 21 ms. For this question
that is ten to a thousand times faster than the index. It is still the wrong question. An empty
`UpdateUserTask` only says whether the task exists. Both callers need the process version, the
workflow id, the task definition and the BPMN element id, and the index is there to read those. It
also drops a promise: an id somebody guessed must not read a task of another case. The aggregate's
id is part of the index filter, but no part of an update command. And it writes where a read is
expected. The command lands in the task's audit log. It fires a modelled `updating` listener which
changes nothing. And it keeps the task in `UPDATING` while it runs, so every other sender is refused
for 60 to 145 ms. A screen refresh is the worst caller to pay that price.

We also thought about waiting for the export inside the bridge. A REST endpoint held open for up to
ten seconds is worse than a wrong 404. And the time to wait is known by
`MigratableProcessService.workflowVisibilityDelay()`, which the cockpit bridge cannot reach.

One idea is worth keeping: a probe which searches the index first and asks the partition once if the
search found nothing. It costs a command only when the answer is empty, and it answers "is this task
over" correctly. It still gives no reference, so `getUserTask` could only say "I cannot tell you".
Nobody has settled whether a read may fire an `updating` listener somebody modelled. For exactly
that reason the Camunda 8 adapter keeps its probe for the whole workflow switched off by default.

### 30. A key of the cockpit application starts with `business-cockpit`

The cockpit application reads its own configuration below `business-cockpit`. That is the prefix of
`ApplicationProperties`. The other prefix, `vanillabp.cockpit`, belongs to the workflow module side,
where `ConfigurationKeys.GLOBAL_PREFIX` of `extensions-commons` names it. The two do not mix. One
configures the application which shows the lists, the other configures the extension which reports
to it.

The question came up because two `@Scheduled` placeholders used other names. The collector of the
update stream asked for `businessCockpit.guiSse.collectingInterval`, and the follow-up scheduler for
`businesscockpit.follow-up.check-rate`. Both are now spelled the way the configuration spells them.

A placeholder is not a bound property, so Spring's relaxed binding does not apply. Spring looks it
up by its exact name. If the lookup finds nothing, the default of the annotation is used, and the
log says nothing. So a wrong key here is invisible. The application starts, the work runs, and only
the interval is not the one somebody configured. `EveryScheduledPlaceholderNamesACockpitKeyTest`
catches the next one.

The key of the follow-up scheduler was not documented anywhere, neither in the wiki nor in this
repository. So fixing its spelling takes nothing away from anybody. Both keys are on the wiki page
`Configuration` now.

### 31. A change event is built without the document behind it - who gets an event changed by decision 48

A notification about a changed user task or workflow is built from the change event alone. It
carries the kind of entity, its id and what happened to it. It does not carry the target groups any
more, and the change stream is not asked to look the document up.

#### What was measured

`ChangeStreamNotificationsTest` writes the same document three times and counts what arrives at a
stream subscribed the way the two services subscribe, without a lookup:

|                      write                       | MongoDB operation | document in the event | notification before | after |
|--------------------------------------------------|-------------------|-----------------------|---------------------|-------|
| a newly reported task                            | `insert`          | yes                   | yes                 | yes   |
| a claim, which Spring Data sends as `replaceOne` | `replace`         | yes                   | yes                 | yes   |
| giving the task back, an `$unset`                | `update`          | no                    | no                  | yes   |

Two of three before, three of three after. The workflow side counted three of three before as well,
because `WorkflowChangedNotification.build` already passed `null` for the target groups and never
touched the document.

Less was lost than it looked like, but it is not a rare case. `UserTaskService.unclaimTask` and
`unassignTask` are the only two writes which send an update operator. Both of them are somebody
giving work back.

#### Why not ask for the document

The other way was to subscribe with `FullDocument.UPDATE_LOOKUP`. MongoDB then reads the document
again after the change. That buys a value nobody reads. The target groups of an event end up in
`GuiEvent`, and nothing calls `GuiEvent.getTargetGroups`. The filter in
`LoginApiController.updateClients` is commented out. The `matchesTargetGroups` next to it compares
a collection with a string and can never be true. So today every open stream gets every event,
whether the target groups are in it or not.

A browser sees one change: the event written to the server-sent event stream has no `targetGroups`
property any more. Nothing reads it. No API description has the property, and
`grep -rn targetGroups ui/ apis/` finds nothing.

The concept `concepts/scoping-the-update-stream.md` keeps it that way on purpose. There an event is
only a wake-up call. Each stream decides whom it concerns, and asks the same visibility question the
list asks. That concept needs events built without the document. The filter itself is separate work
which still waits for its review.

#### One place reports a lost change

An exception from a listener used to be caught twice, in `UserTaskService.publishUserTaskChange` and
in `ChangeStreamUtils.catchExceptionsListener`. Neither log line said which change was lost. Only
the wrapper in `ChangeStreamUtils` is left, because only it knows all three things worth knowing:
the collection, the key of the document and the operation. A listener does not catch any more, and
whatever it throws ends up there.

Note (2026-10-11): `LoginApiController.updateClients`, `GuiEvent.getTargetGroups` and
`matchesTargetGroups` no longer exist. Decision 48 removed them. Each update stream now decides with
the visibility of the lists which event concerns it.

### 32. `uiUriType` is carried and never read, and the address is built in the user interface - the class and the names in the hint superseded by decision 65

Decided by Stephan on 2026-10-03.

`uiUriType` is a string in all four published schemas. The cockpit server stores it, hands it out
and never compares it to anything. Which kind of user interface sits behind a workflow module is
agreed between that module and the user interface which loads it. The server only passes it on, like
a post office.

Two things follow, and both are the point of the change.

The address is built in the browser. Until now `GuiApiMapper` answered `uiUri` as
`/wm/<workflowModuleId>` plus the reported path, and left the path alone when the type was
`EXTERNAL`. Both mappers now answer the reported path, whatever the type says. The shipped user
interface puts the proxy route in front of it, in one place: `addressOfFederatedBundle` in
`ui/bc-ui/src/utils/module-federation.ts`. It does that as an example of the convention. The server
promises nothing about it.

The deep link of an `EXTERNAL` module is the same kind of agreement. It was never a property of the
server. The cockpit does not proxy that application and knows nothing about it. The user interface
which opens such a path knows that it is already an address.

### The field stays required

Making it optional was the obvious next step, and it was turned down. A module with a federated user
interface would leave the key out today, and its entries would carry nothing. Once a second value
exists, those entries would have to mean something, and nobody wrote down what. For somebody else,
`EXTERNAL` already is that second value. A required field forces one decision now, and that is
cheaper than moving data later.

So the start of an application still refuses a workflow module which reports without
`ui-uri-type`. The check only asks that there is a value. It suggests `EXTERNAL` and
`WEBPACK_MF_REACT`, because the shipped user interface knows those two. Any other string is accepted
without a word. The server does not ship the user interface, so it cannot know which names that user
interface understands. What it can ask for is that the application thought about it at all.

### What is no longer a type

`io.vanillabp.cockpit.tasklist.model.UiUriType` is gone. It was the stored type of two fields, and
the two mappers compared against it. Both reasons are gone.
`io.vanillabp.cockpit.extension.config.UiUriType` stays, as two string constants and the list of
names for that one message. It lists what is known, not what is allowed.

`workflow-provider-api` called the same thing `UiComponentsType` and gave `WEBPACK_REACT` as its
example, while the enum said `WEBPACK_MF_REACT`. Three words for one thing would have gone into 1.0.
Now all four schemas call it `uiUriType`, as a string, with the same description.

### Where this decision is referred to

Each of these says it in its own words, so none of them has to cite a number:

- `business-cockpit/src/main/java/io/vanillabp/cockpit/tasklist/api/v1/GuiApiMapper.java`, the
  Javadoc of `toApi`
- `business-cockpit/src/main/java/io/vanillabp/cockpit/workflowlist/api/v1/GuiApiMapper.java`, the
  Javadoc of `toApi`
- `extensions-commons/core/src/main/java/io/vanillabp/cockpit/extension/config/UiUriType.java`
- `extensions-commons/core/src/main/java/io/vanillabp/cockpit/extension/config/BusinessCockpitConfiguration.java`,
  the comment above the `ui-uri-type` check
- `ui/bc-ui/src/utils/module-federation.ts`, `UiUriType` and `addressOfFederatedBundle`
- `UPGRADE.md`, the section about the address
- `skills/business-cockpit-creator/references/gui-api.md` and
  `references/module-loading.md`
- the wiki pages `User-task-forms-and-status-sites` and `Customizing-the-user-interface`

Note (2026-10-12): Since decision 63 the shipped user interface is gone, and with it
`ui/bc-ui/src/utils/module-federation.ts` and `addressOfFederatedBundle`. What this entry says
about the server still holds. A user interface which loads a workflow module builds the address
itself.

### 33. One property turns the whole npm side of the build off, and no registry runs beside it - superseded by decision 62

Decided on 2026-10-03.

A build of this repository which does not touch the user interface runs no npm step at all. The
switch is the property `skip.npm`. On the command line you pass the profile `java-install`. The
local npm registry stays what it is today: a frontend developer starts it by hand, as
`development/README.md` describes. It does not become part of building this repository, and it does
not move into the dev container.

### What the three modules did before

`business-cockpit`, `container` and `development/simulator` are the modules with a user interface.
Each of them called npm in the middle of its own build, so each wanted the registry at
`http://localhost:4873/`. Nothing serves that in a dev container. The error said `ECONNREFUSED`, or
in `development/simulator` only exit code 254 from `npm link`. Both look like a broken clone rather
than a missing service.

The profile already existed and already covered the whole npm side of the three modules. But nobody
used it. The guidance named it for a build of the whole reactor, so a build of a single module ran
without it and failed. That is why story 1378 measured eleven modules of this repository and left
these three out.

### Why one property and not seven

The profile used to set seven properties, and that list could go stale. `skip.npm` and
`skip.installnodenpm` are the npm plugin's own properties. So they already reach every execution
without a `skip` of its own. The other five exist because five executions do have one, and each of
them had to be listed in the profile by hand. A later execution with its own `skip` would have
escaped the switch. The profile would have looked complete while a build in the dev container failed
in that step.

Now the five follow `skip.npm` in the root POM. The profile sets one value and every skip follows
it. `-Dskip.npm=true` does the same without the profile. We checked each module with
`help:evaluate`: a build which passes no switch sees the same seven values as before, and so does
each of the five npm profiles.

### Why not run the registry in the container

A registry in the container would be one more service to start and to clean up afterwards. It would
also publish snapshot versions of the user interface packages which nothing reads. The frontend is
checked on its own, next to the Java build, by `bin/frontend-checks.sh`. That script is where a
frontend developer needs the registry. The Java build does not need the packages. It needs them to
stay out of the way.

### What points at this

|                 place                 |                                 what it says                                  |
|---------------------------------------|-------------------------------------------------------------------------------|
| `pom.xml`, the `skip.npm` properties  | the switch, and that the other skips must keep deriving from it               |
| `pom.xml`, the profile `java-install` | what the switch is for and which three modules need it                        |
| `AGENTS.md`, section `Building`       | pass it for a single module as well, and what the errors look like without it |
| `README.md`, section `Building it`    | the registry belongs to a frontend build, not to building this repository     |

### 34. A wait for a report has to name the report

Decided on 2026-10-03.

`CockpitServer.awaitAnyRequest` and `CockpitServer.awaitRequests` refuse a path which carries no
id of a case. A test which waits on `/usertask/created` or `/workflow/created` has to say which
report it waits for. It uses `awaitRequest` if it reads the report afterwards, and `awaitRequestOf`
if only the arrival matters. The refusal is thrown before the wait starts. So the test which gets
it wrong is the test which fails.

#### What went wrong

All tests of a module report into one server, and an outbox entry may be dispatched after the test
which caused it has ended. So a report of an earlier test can arrive on a collecting path at any
moment. A wait which takes the next report of its kind accepts it, and the test moves on although
nothing it caused has happened yet.

Eight places in the Process-Engine-API adapter showed this, because each of them called
`forgetRequests()` one line below the wait:

```java
aDeliveredUserTask(aggregate, "task-6");
CockpitServer.awaitAnyRequest("/usertask/created");
CockpitServer.forgetRequests();
```

The wait takes the old report, and the forget throws away the report of `task-6`. A second wait
further down then waits for a report which will never come. The failure shows up in a later test or
as a timeout, never where the mistake is.

The `forgetRequests()` in that pattern is right and stays. It is how a test tells two reports about
the same case apart: it waits for the first report, forgets it, causes the second and waits again.
Only the wait in front of it was broken.

#### Why the mechanic cannot do it alone

A wait could note how many reports had arrived and accept only what arrives after that. That would
be wrong. A test causes its report first and waits afterwards. So the report is often already there
when the wait runs, and a wait which refuses what it finds would never return. Only a mark set
before the trigger could work that way, and that would split each of the 26 call sites into three
steps.

And it would gain nothing. A late report of the previous test lands on the same path as the report
under test. The only difference is what it carries. Time does not tell them apart, content does. A
wait which names the content is safe from another case's report, whenever that report arrives. A
mark set in time is only safe from the reports which arrive early.

What the mechanic can do is refuse a wait which cannot be right, and now it does. The rule is read
from the path. The cockpit is told about something new on a path of two parts, because it does not
know the id yet and the body carries it. Every later report about that case has the id between the
kind and what happened. So a suffix of two parts collects, and a longer one names its case.

#### What it covers

|                  repository                  | collecting waits before | after |
|----------------------------------------------|-------------------------|-------|
| `business-cockpit`                           | 0                       | 0     |
| `businesscockpit-process-engine-api-adapter` | 17                      | 0     |
| `businesscockpit-camunda7-adapter`           | 9                       | 0     |
| `businesscockpit-camunda8-adapter`           | 0                       | 0     |

The main repository was already clean. The commit which added `awaitRequestOf` moved the four waits
of `BusinessCockpitExtensionTest` to it at the same time. The six `awaitAnyRequest` calls left in
`extensions-commons` all carry the id of their case. The Camunda 8 adapter was counted the same way
and has no wait on a collecting path.

The two adapters fail as soon as this snapshot reaches them. So their branches have to be merged
before it is published.

#### References

- `extensions-commons/test-support/.../CockpitServer.java`: the refusal, and the Javadoc of
  `awaitAnyRequest`, `awaitRequest`, `awaitRequestOf`, `awaitRequests` and `forgetRequests`
- `extensions-commons/test-support/.../WaitMarkTest.java`: five tests, among them a wait which
  fails when its report does not come, and a wait which gets a report that arrives while it runs
- `refuseRequestsAbout(marker, count)`, which asks for the event by name for the same reason: a
  refusal which took whatever arrived next was used up by a report of a test class which had
  finished long ago
- story `1351`, which introduced `awaitRequest(pathSuffix, bodyPart)`, story `1373`, which moved
  the 30 waits reading a body onto it, and the commit beside them which added `awaitRequestOf`

### 35. The chain of cockpit repositories is checked once a night, from this repository - the open question answered by decision 52, where the snapshots are read superseded by decision 82

Decided on 2026-10-03, as the default of stories 1396 and 1400. The question below is open and
belongs to the maintainer.

One script in this repository, `bin/check-the-chain.sh`, looks at the main branches of
`business-cockpit`, `businesscockpit-camunda7-adapter`, `businesscockpit-camunda8-adapter` and
`businesscockpit-process-engine-api-adapter` from the outside. A nightly workflow,
`.github/workflows/chain-check.yaml`, runs it. It asks four questions:

1. Do the four repositories name the same version where they have to?
2. Has a pin fallen behind without anybody saying so? That means: a release older than Renovate's
   waiting time, no open pull request which moves the pin, and no rule in `renovate.json` which
   tells Renovate to leave it alone. The same question checks that Renovate still lists the pin on
   its dependency dashboard, with the version main has.
3. Was the newest run of every workflow on main green?
4. Does the published snapshot belong to the head of main?

The MongoDB changeset library, `Phactum/mongodb-changesets`, gets questions 3 and 4. It belongs to
another account and is released on its own. But this repository builds against its snapshot, so a
broken main or an old snapshot there hits us first. Its pins are not compared, because none of them
ends up next to an extension in a workflow module.

#### Why one script and why here

This repository is the root of the chain. Each adapter repository builds against its snapshot. So
a check which starts here reads the chain in the order it is built. One script with four questions
keeps one list of repositories and one way of reporting. Four copies, one in each repository, would
compare the same pins four times and still not say which repository is right.

Nothing is built and no test runs again. Everything comes from the GitHub API, Maven Central and
GitHub Packages. Running the tests again would cost CI time every night and say less, because one
flaky test would make the report useless.

#### Why it is no pull-request check

Every finding comes from something which did not happen. Pins drift apart because one repository
got its update and the other did not. A main branch stays red because nobody pushed. A snapshot
stays old because its publish run failed and nobody looked. None of this belongs to a pull request.

#### How a finding is reported

A finding becomes an issue with the label `chain-check`. If the finding is still there the next
night, it becomes a comment on that issue, never a second issue. A green night after a red one is a
comment as well. The issue stays open until somebody closes it, because one green night does not
prove a fix.

Every report, a green one too, starts and ends with the time of the check, and goes into the
summary of its run. A question which could not be answered counts as red. Otherwise a check which
cannot see, for example because a token is missing, would look the same as a check which saw
nothing.

#### Which pins are a promise

A pin is compared when its value has to be the same for a reason. The script carries one sentence
per pin:

|              pin               |                                       why the four have to agree                                        |
|--------------------------------|---------------------------------------------------------------------------------------------------------|
| release parent                 | it decides the plugins, the Javadoc gate and how a release is cut, and the four are released together   |
| Java                           | the lowest Java an application needs is the highest of the four                                         |
| Spring Boot                    | the extension and its BPMS half run in the same Spring Boot application                                 |
| Quarkus                        | both are Quarkus extensions of the same application, and an extension is built for one Quarkus version  |
| JaCoCo                         | the coverage gate is the same number everywhere, and means the same only when the same JaCoCo counts it |
| VanillaBP platform             | the extension and its BPMS half join the same platform in one application                               |
| `business-cockpit` in adapters | an adapter has to build against the extension this repository builds                                    |

Not compared, and the report says so every night:

- The Camunda 8 client pins of the release lines, the Camunda 8 adapter per line, and protobuf. The
  Camunda 8 cockpit adapter takes them from `camunda-community-hub/vanillabp-camunda8-adapter` and
  raises them by hand. Its own nightly matrix checks them against that repository. Comparing them
  here would make the check red every day.
- `testcontainers.version`. Only tests use it, no jar of one of the four carries it into another,
  and only the Camunda 8 adapter names it.
- `lombok.version`. It is gone once the class file exists, so it never meets another repository.

*Changed on 2026-11-06 by story 1770.* The first point names the wrong repository now. The Camunda 8
adapter is built in `vanillabp/camunda8-adapter` again, with the groupId `io.vanillabp`, and the
copy in the Camunda Community Hub holds only version 1. The Camunda 8 cockpit adapter follows
`vanillabp/camunda8-adapter`, and its nightly matrix checks the pins against that repository. They
are still not compared here, for the same reason.

This repository names its versions `version.<name>`, the adapters name them `<name>.version`. So
Quarkus is `version.quarkus` here and `quarkus.version` there. The name stays, because every other
version of this repository follows that pattern, and Renovate reads both names. The script knows
both. A comment at the property in `extensions-commons/pom.xml` says why it differs.

**Addendum:** the property moved from `extensions-commons/pom.xml` to the root `pom.xml`, together
with its comment, because the Quarkus module of `support` has to run on the same Quarkus as the
extension. The script reads it there.

#### Which version is right when they differ

The check does not decide this. The report lists the value of every repository and names the
highest. The default answer is the highest, because catching up costs less than going back. But the
report gives both numbers and does not claim which one is right.

#### The open question

Should this become one tool together with the platform strand? Its main repositories have the same
gap: nothing on a schedule looks at their main branch. And one of its stories asks for a tool which
checks a set of repositories against each other. One tool for nine repositories would be one answer
instead of two. But the two strands would have to agree, and the platform has more than one chain.
Until the maintainer decides otherwise, the default is this script, for the four cockpit
repositories.

### 36. A change of a case the cockpit never saw created creates the case - the start of such a case narrowed by decision 45, and corrected by a late creation in decision 50, and who sees a user task changed by decision 54

*Merged into decision 18 on 2026-10-12, before the 1.0 release.* Decision 18 now says that a change
of a record the cockpit does not hold creates it, what such a record holds, and what a later report
does to it.

### 37. A report whose path and body name different records is refused

Decided on 2026-10-03 for story 1426. Before, the server took such a report and answered `200 OK`.

A report about a user task or a case the cockpit may already hold carries the id twice. The path
names it, for example `workflow/{workflowId}/updated`, and the body names it again, in `workflowId`
or `userTaskId`. The schema of the body requires that field. The service looks up the stored record
by the id in the path. The mapper which builds a record the cockpit does not hold yet takes the id
from the body. Decision 18 lets a change create a case, so both ids were used in one call. A change
whose body named another case was stored under the id of the body, and the next change with the
same path did not find it.

So both ids have to be the same. If they differ, the server answers `400 Bad Request`, stores
nothing, and logs a warning which names both ids. This holds for version 1 and version 1.1 of the
REST API, and for every report whose path carries an id: `updated`, `completed` and `cancelled`, of
user tasks and of cases. A body which leaves the id out differs from the path as well, so it is
refused too. The schema asks for the id anyway.

The Kafka way in is not touched. A Kafka record has no path, and its body is the only place the id
is named.

#### Who sends such a report

Nobody we know of. The Version 2 extension, `RestTransport` in `extensions-commons/core`, takes the
id in the path and the id in the body from the same field of the same event. The Version 1
integration, at the tag `0.4.0`, did the same in `UserTaskRestPublishing` and
`WorkflowRestPublishing`. The three BPMS halves do not call the REST API themselves. They hand their
events to `extensions-commons`.

#### What it costs

A client which sent different ids got `200 OK` before and gets `400 Bad Request` now. That client
did not get what it wanted before either: its report was stored under one id, and its next report
used the other.

### 38. A report the cockpit could not store comes again, unless MongoDB refuses it every time

A save into MongoDB can fail for a moment: MongoDB cannot be reached, or another report about the
same record was stored at the same time. Then the report has to come again, because a report which
is given up is lost for good. A save can also fail every time, because of the document alone. Then
repeating it only blocks what comes behind it. So the cockpit tells the two apart, on every way in.

The services which store a report answer with an `OutcomeOfStoring`. It says whether the cockpit is
up to date about the record. If not, it says whether the failure goes away or comes back every time.
A report older than what is stored is no failure. The service keeps what it has, logs that the
report changed nothing, and the cockpit is up to date. So is an end of a record which has ended
already, and a creation which changes nothing (decision 18).

#### Which failures come back every time

Three, and each of them depends on nothing but the document:

- `BsonMaximumSizeExceededException`. The driver throws it before it sends anything, because the
  document is larger than the 16 MB MongoDB takes. Spring does not translate it.
- A write which breaks the validation rules of the collection. MongoDB answers it with error code
  121, the driver throws a `MongoWriteException` with that code, and Spring wraps it into a
  `DataIntegrityViolationException`. The cockpit sets no such rules, but an operator can add them.
- A `MappingException` of Spring Data. It is thrown while Spring Data turns the record into a
  document, before anything is sent. The known case is a key with a dot in the business data, like
  `order.id`, where no replacement for the dot is configured (decision 44).

Everything else counts as a failure for now: a MongoDB which cannot be reached, a report about the
same record which was stored at the same time, a duplicate key, a timeout. Repeating a report which
could have gone through costs a few attempts. Giving it up loses it. A test against a real MongoDB,
`WhatMongoDbRefusesEveryTimeTest`, shows which exception reaches the service in each case.

#### What REST answers

This holds for version 1 and version 1.1 of the REST API, for every report about a user task or a
case.

- `200 OK` for a report which was stored, and for a report older than what is stored.
- `503 Service Unavailable` when the save failed for now. The sender, `RestTransport` in
  `extensions-commons/core`, repeats a 503 (decision 11). The answer has no `Retry-After` header,
  because the server does not know when MongoDB is back. So the outbox store waits as long as its
  own backoff says. The report still counts against `vanillabp.outbox.block-after-attempts`. If
  MongoDB never comes back, the entry ends up blocked and is not repeated forever.
- `422 Unprocessable Content` when MongoDB refuses the report every time, with one line of plain
  text, for example:

  > The user task 'task-1' cannot be stored: it is larger than the 16 MB MongoDB takes for one document.

  The sender gives up a 422, as it gives up any status from 400 to 499 except 408 and 429
  (decision 11). The body names the record and the reason. It never repeats a value of the report.
  For a key with a dot it does repeat the key, because the sender needs it to find what to change.

- `400 Bad Request` for a report whose path and body name different records (decision 37). That
  check runs before anything is stored, so it answers 400 even while MongoDB is gone.

A read which throws before the save reaches the catch-all of the exception handler and is answered
with 500, which the sender repeats as well.

Why 503 and not 500: both make the sender repeat the report. A 500 says that something unexpected
went wrong, and the server gives it for a defect. A 503 says that the server cannot take the report
right now, which is what happened. It is also the status decision 11 names for "not now". So it
keeps that meaning even if the sender treats a 500 differently some day.

Why 422 and not 400: a 400 would end the entry as well. But a 400 of this API says that the report
breaks a rule of the API and has to be changed. Decision 39 gives such a 400 a body which names the
field, and the sender's log points at the fields, the path and the version of the API. A report
MongoDB cannot store breaks no rule of the API. The cockpit understood it and still cannot keep it,
and that is what 422 means. The body is one line of text, like the body of decision 39, so the
sender's log shows it.

#### What Kafka does

A listener throws when the service answers that it could not store the report. The three listeners
run in their own listener container factory, `businessCockpitKafkaListenerContainerFactory`. The
factory is built with the Kafka settings of Spring Boot, so `spring.kafka.*` applies to it. Other
listeners of an application built on the cockpit keep the factory and the error handler of Spring
Boot.

Its error handler, `RepeatUntilStored`, hands the same record to the listener again after a pause.
The pause starts at one second, doubles each time and stops growing at one minute. There is no last
attempt. Only a failure to store for now is repeated. That is the service's answer that the save
failed, and an exception of Spring's data access or of the MongoDB driver anywhere in the chain of
causes.

A save which fails every time makes the listener throw a `ReportCannotBeStoredException`. The error
handler never repeats it and skips the record at once. The log gets one error which starts with
`Passing over a Kafka record the cockpit cannot store`. It names the topic, the partition, the
offset and the key, with the reason and the stack trace of the save. The exception carries the
failure of the save as its cause, and that cause is a `DataAccessException`, which the handler would
repeat. When the handler looks through the causes, it stops at the first class it knows. So
`ReportCannotBeStoredException` is listed as one it never repeats, and the handler finds it before
its cause.

Everything else is a problem of the record itself: bytes which are not a protobuf message, an event
type this cockpit does not know, or a field the mapping cannot take. Such a record fails the same way
each time, and repeating it would stop the partition for good. So it is skipped at once. The log gets
an error which starts with `Passing over a Kafka record the cockpit cannot read`. It names the topic,
the partition, the offset and the key, so that somebody can find the record on the topic.

Why no dead-letter topic: a workflow module sends every report about one task or one case with its
id as the key. So all of them sit on one partition, in the order they were sent. If one report is
moved to a topic of its own, the reports behind it overtake it. A change which overtakes the
creation creates the record, and the record shows the time of the change as its start until the
creation arrives (decision 18). Repeating the report in place keeps the order. The price is that one
partition stops while MongoDB is away. Nothing behind the record could be stored anyway, because all
of it goes to the same MongoDB.

A report which was not stored left nothing behind. When it comes again, it is weighed against what is
stored, like any report (decision 18 and decision 26). A creation of a record the cockpit holds
follows the rules of decision 18. A change older than what is stored is dropped. An end of a record
which has ended changes nothing. A record which was stored and comes again because the commit of its
offset was lost is weighed the same way.

#### One error for each attempt

Each failed attempt is logged once, as an error, by the way in the report came through. Only that
way in knows what happens to the report next.

- Over REST, `AnswerToAReport` logs `Returning HTTP 503 Service Unavailable` or `Returning HTTP 422
  Unprocessable Content`, with the reason and the stack trace.
- Over Kafka, a retry listener of `RepeatUntilStored` logs `Handing a Kafka record over again,
  attempt <n> failed`, with the record, the attempt and the stack trace. It does so for every
  failure it repeats, a failed save and a failed read alike.

The services log nothing when a save fails. The listener container logs no error of its own either.
Measured with Spring Kafka 4.1.1, it logs `Record in retry and not yet recovered` at INFO, without
the cause.

#### What it costs

A MongoDB which is away for an hour writes about sixty errors per listener. A report MongoDB refuses
every time is given up, and the report is lost. It could not be stored anyway. The log of the
cockpit and the log of the sender say which record it was and why.

If a defect in the cockpit threw a `MappingException` for every record, every record would be skipped
instead of held until a fixed release is deployed. No such defect is known. A mapping the cockpit
cannot write at all would fail its own tests.

Nothing is configurable. The pauses are short enough for a MongoDB which restarts, and long enough
not to flood the log. The longest pause stays well below the five minutes Kafka allows between two
polls by default, because the container waits in the thread which polls.

### 39. A request which breaks the rules of its schema is answered with 400 and the field

Decided on 2026-10-03 for story 1432. Before, the server answered such a request with `500
Internal Server Error`, and the body held the whole message of the exception.

The REST API of the BPMS side validates every report against its schema. If a report leaves out a
required field, like `timestamp` or `workflowId`, Spring throws a
`MethodArgumentNotValidException`. `RestfulExceptionHandler` in `commons` had no handler for it, so
its catch-all answered 500. The sender, `RestTransport` in `extensions-commons/core`, repeats a 500
(decision 11). So it repeated a report which could never go through, until the outbox blocked the
entry after its last attempt. And the entry did not say that repeating was pointless.

Now the handler answers `400 Bad Request` with a body of one line in plain text, for example:

> The request is not valid: 'bpmnProcessId' is missing, 'title' is missing.

The line names every field which breaks a rule, sorted by name. A missing field "is missing". Any
other rule is named after its constraint, like "breaks the rule @Size". The validator's own message
is left out, because it is in the language of the server's locale. The value the request sent is
never repeated, because it can be large or personal. The server logs the same line as a warning
which starts with `Returning HTTP 400 Bad Request`, without a stack trace.

A `HandlerMethodValidationException` gets the same answer. Spring throws it when a parameter of a
controller method has a constraint itself, like `@Size` on a path variable. No API of the cockpit
has such a parameter today. The handler is there so that one added later does not end in the
catch-all.

This holds for version 1 and version 1.1 of the REST API, for every report.

#### Why plain text and not Problem Details

Spring can answer with Problem Details (RFC 9457). Nothing in this repository uses them, and every
other handler of `RestfulExceptionHandler` answers with plain text. The sender shows the body of a
refusal in its log, and one line of text reads well there.

#### What is left out

A `ConstraintViolationException` keeps the answer of the catch-all. In the cockpit it can only come
from validation inside the server, like a service checking its own arguments. That is a defect of
the server and not of the request, so a 500 is the right answer for it.

#### The graphical user interface

The handler is global, so the API of the graphical user interface reaches it too. That API is
generated with `useBeanValidation` switched off, and none of its controllers validates a parameter.
So neither of the two exceptions can come from it, and its answers stay as they were. The same holds
for the simulator under `development/simulator`, which uses the handler with the classes of
`official-gui-api-server`. None of those classes carries a validation annotation.

#### What it costs

A client which read 500 as "invalid" reads 400 now, with a body which names the field instead of
the message of an exception.

### 40. A report from Kafka the cockpit could not store comes again until it is stored - a save which fails every time and what an attempt logs changed by decision 41, and the start of a case created by a change narrowed by decision 50

*Merged into decision 38 on 2026-10-12, before the 1.0 release.* Decision 38 now says how the Kafka
way in repeats a report the cockpit could not store, and which records it skips.

### 41. A report MongoDB refuses every time is given up, and every other failed save comes again - a key with a dot narrowed by decision 44

*Merged into decision 38 on 2026-10-12, before the 1.0 release.* Decision 38 now says which failures
of a save come back every time, how REST and Kafka give such a report up, and that each failed
attempt logs one error.

### 42. A report answered with 501 is given up, and suspended and activated say that they answer it - suspended and activated superseded by decision 78

Decided on 2026-10-04 for story 1438. Before, the sender repeated a report answered with 501, and
the BPMS API did not say that two of its operations answer it.

Related entries: 11 (a failed report says whether repeating it can help) and 38 (a report the
cockpit could not store comes again, unless MongoDB refuses it every time). This entry adds one status to what 11 calls "not like this". Entry 11 stays as it is.

The REST API of the BPMS side has two operations which the server does not implement:
`usertask/{userTaskId}/suspended` and `usertask/{userTaskId}/activated`, in version 1 and version
1.1. The controllers leave them to the generated interface, which answers `501 Not Implemented`
without looking at the report. The sender, `RestTransport` in `extensions-commons/core`, only gave
up a status from 400 to 499. So it repeated a 501 until its outbox blocked the entry. Repeating
never helps, because the server answers the same report the same way every time.

Now `RestTransport` gives up a report answered with 501, just like a status from 400 to 499 except
408 and 429. Its message names two possible causes. Either the workflow module and the cockpit
server speak different versions of the BPMS API. Or something other than the cockpit server
answered, for example a proxy which does not pass the request on. For that case the message names
the key of the base URL to check.

For the two operations, both specifications now say that they are not implemented and answer 501.
They describe the 501 as a shared response, `NotImplemented`. This only changes the Javadoc of the
generated client and server, and the `@Operation` and `@ApiResponse` annotations of the generated
server.

#### Who sends the two reports

Nobody. `RestTransport` and `KafkaTransport` only send a user task as created, updated, completed
or cancelled. The three BPMS halves hand their events to `extensions-commons` and call neither API
themselves. The simulator under `development/simulator` has code which sends both reports, but it
sits behind `doUpdate = true` and never runs.

The Kafka way in has the same two events in `v1.proto`. `KafkaUserTaskController` does not handle
them and throws. So such a record is skipped at once, like any record the cockpit cannot read
(decision 38). This entry leaves that as it is.

#### Why not implement them

Nothing sends them, so nothing would show whether an implementation does what a sender expects.
They are implemented when a sender needs them.

#### What it costs

A sender which used to repeat a report answered with 501 now gives it up. It was never stored before
either. If a server answered 501 only for a moment and would take the report later, that report
would be lost. No cockpit server does that.

### 43. A change the BPMS half cannot name right away is built when its entry is dispatched - narrowed by decision 144, which ends a change of what is gone

This entry narrows decision 26 for the two ways an application reports a change itself:
`BusinessCockpitService.aggregateChanged(aggregate)` for the case, and
`aggregateChanged(aggregate, userTaskIds)` for its user tasks. The headline of decision 26 says so.

#### What was wrong

Both ways run in the application's transaction, and the report was built there. On Camunda 8 the
BPMS half can only find the workflows and the tasks of a case, and read their assignee, candidates
and dates, in the cluster's search storage, unless VanillaBP wrote down what it needs. An exporter
fills that storage, and it lags behind the engine. So a change reported while the exporter was
behind was dropped with a warning, and nothing reported it later. The last change of a case, and
every change while the exporter was stuck, never reached the cockpit. No task created while the
exporter was stuck got a change report at all. If the storage was down, the application's
transaction failed as well, so a report rolled back the application's own work. And where nothing
VanillaBP wrote down named the adapter, the election asked a BPMS and waited up to ten seconds while
it held the application's transaction and its database connection.

#### What is decided

A report never waits in the application's transaction. A BPMS half says itself whether it can build
a report there.

- For the case it answers `BusinessCockpitBpmsBridge#workflowsOfAggregateRightAway`. By default this
  method answers what `workflowsOfAggregate` answers, so a half which does not override it works as
  before. If the half answers, the report is built right away, and decision 26 holds unchanged.
- For a user task it answers `BusinessCockpitBpmsBridge#reportsAChangedUserTaskRightAway`. The
  default answers `true`, so a half which does not override it works as before. A half which answers
  `false` is asked nothing in the application's transaction.

Where the half cannot answer, the entry is written without a report.

- The entry of a case carries what is known without the BPMS: aggregate, module, process, adapter,
  event id, the time of the change, and the workflow and its version if VanillaBP wrote them down.
- The entries of user tasks come from what VanillaBP wrote down when it delivered the tasks
  (`WorkflowElection#openUserTasksOf`). No BPMS is asked for that. Each task gets an entry which
  carries what the delivery log knows: the task, the workflow of its case, the BPMN process the task
  belongs to, the task definition, the BPMN element and the version. If the application named tasks,
  only those tasks get an entry, and a named task the log does not know gets an entry with only its
  id. A task of a called process names the case above it as its workflow. The log takes that case
  from the note of the start, and without that note the task also gets an entry with only its id. A
  task of the aggregate's own BPMN process runs in the case itself, so it needs no note. If the
  application named no task and the log knows no open one, one entry without a task is written. That
  covers tasks delivered before VanillaBP wrote them down, and a log which cannot be read.

When the entry is dispatched, the half is asked, and only then is the report built: for a case
`workflowsOfAggregate` and `prefilledWorkflowDetails`, for a task `prefilledUserTaskDetails`. An
entry with only the id of a task asks `userTaskOfAggregate` first. An entry without a task asks
`userTasksOfAggregate` for every open task. On this way the application's details provider runs in
a transaction of the dispatch. It reads the aggregate as it was committed, which is what decision 26
wanted to get away from. But that price is only paid when the report cannot be built at the event.

The adapter of a change comes from what VanillaBP wrote down: the note of the start, the one adapter
an application configured, or, for user tasks, the adapter which delivered the open tasks. If none
of these names it, the entry is written without an adapter, and nothing is asked in the
application's transaction. The entry of a case then carries no workflow and no version, because the
note which could name them belongs to no known adapter. An entry of user tasks names the task the
application named, or no task if it named none. The dispatch reads what VanillaBP wrote down once
more. If that names no adapter, the election is asked in the background, in no transaction, and the
entry comes back for the answer. With the adapter either of them names, the dispatch goes on as
above. That also holds for a half which builds its reports
right away, like Camunda 7: on this way its details provider runs in a transaction of the dispatch.
The platform keeps an entry without an adapter as it is. `PhaseTwoCall#adapterId` may be `null`, the
outbox stores write `null`, and the dispatch of an extension's own operation hands the call to the
extension and elects nothing. A read may wait, so `BusinessCockpitService.getUserTask` still asks the
election if nothing names the adapter.

The entries use the same operations as every other report, `PUBLISH_WORKFLOW_EVENT` and
`PUBLISH_USER_TASK_EVENT`, and are marked by the argument `resolvedWhenDispatched`. A new operation
would get a key of its own. Then a waiting entry of one kind and a newer one of the other kind would
both go out. With the same operation, the newest entry still takes the place of the waiting one. That
is the brake against a flood which decision 26 set up. An entry which names its workflow or its task
keeps the key decision 4 gave it, so a newer report of the same task takes its place. An entry which
does not know its workflow yet, and an entry without a task, is keyed by its aggregate.

#### Waiting for the BPMS

An empty answer about a case or a task at the dispatch means "not written yet". The entry goes back
to the outbox with `PhaseTwoRetryLater`. A `PhaseTwoRetryLater` which the half throws there is passed
on as well. So is an election which names no adapter, because on a BPMS with a storage behind its
engine a workflow started a moment ago looks exactly like that. An empty answer to the search for
every open task is accepted as it is, because an aggregate without an open task is nothing unusual.
Nothing is sent then. Any other exception goes to the outbox, which repeats the entry with its own
backoff.

The first wait is two seconds. After that, the wait is a tenth of the time the change has waited so
far. So after twenty seconds it grows by a tenth with each attempt. An exporter which is stuck for
minutes therefore does not get its BPMS asked every two seconds for every waiting change: ten minutes
take about 46 attempts instead of 300. The maintainer chose to keep the wait growing.

The extension itself stops waiting after ten minutes. That is how long an exporter may be stuck
before a report gets lost. The outbox does not count a `PhaseTwoRetryLater` as an attempt. It only
blocks such an entry after `vanillabp.outbox.wait-for-visibility-at-most`, which is hours by default.
So the ten minutes always end first.

A change which has no answer after ten minutes is not dropped. The dispatch throws
`PhaseTwoPermanentFailure`, so the outbox blocks the entry right away. That is the same state an
entry gets after `block-after-attempts`. The extension logs at ERROR what it waited for and what to
check: whether the aggregate has a workflow or the task in that BPMS, whether the BPMS writes down
what its engine does, or what the election answered. Ten minutes without an answer mean that
something is wrong, and a dropped change could not be reported again. A blocked entry stays in the
outbox, where people can see it. The outbox does not dispatch it again by itself.

The ERROR line also says how to get the entry out again. It names where the entry keeps its reason:
the column `LAST_FAILURE`, on MongoDB the field `lastFailure` (decision 118 of the platform). It ends
with the address of the platform's wiki page
[Blocked outbox entries](https://github.com/vanillabp/adapter-platform-integration/wiki/Blocked-outbox-entries).
That page shows for each store how to find a blocked entry and open it again or delete it. The address
comes from `PhaseTwoOutboxProperties.BLOCKED_ENTRIES_GUIDE`, the constant the platform's own ERROR
lines use (decision 115 of the platform). So both lines always name the same page. The outbox writes
its own ERROR about the entry next to ours, with the row and the stack trace. Both lines stay. There
is still no command or user interface for the repair.

#### What it costs

A report built at the dispatch carries the timestamp of the change and the state at the dispatch. If
an event with a later timestamp reached the cockpit in between, the cockpit keeps the later one
(decision 18), which is right. Otherwise the report shows details a little newer than its timestamp.
A task completed between the change and the dispatch is read with its end, and the report goes out
as an update with the older timestamp. The cockpit keeps the end, because an older report changes
nothing and nothing undoes an end (decision 18).

A task which has no entry in the delivery log and is not named is not reported if the log knows other
open tasks of the aggregate. Only an empty log makes the dispatch search for every open task.

An entry without an adapter has "null" in its key in place of the adapter. It never replaces an entry
which names its adapter, and the other way round. Then two reports may reach the cockpit for one
change, and the timestamp holds back the older one (decision 18).

The registration of a workflow module is no longer the only entry whose report is built at its
dispatch. An entry which lost its report to a write which never committed is still sent with its
identifiers alone. The argument tells the two apart.

During a rolling deploy, a node of an older version does not know the argument. It sends such an
entry with its identifiers alone. If the entry names its workflow or its task, the cockpit gets an
update without details and keeps what it showed. If not, the REST transport sends a path without a
workflow or a task, the server refuses it with a client error, and the entry is blocked. The Kafka
transport fails before it sends, and the entry comes back until a newer node takes it. An older node
finds no half for the adapter "null" either. That dispatch fails, and the outbox repeats it with its
own backoff until a newer node takes it or the entry is blocked. All of this was read from the code,
not tried.

Note (2026-11-22): Since decision 120 the constant is `PhaseTwoOutbox.BLOCKED_ENTRIES_GUIDE` of the
integration SPI. It is still the same address.

### 44. A key with a dot in the business data is stored once a replacement is configured

Decided on 2026-10-04 for story 1442. Before, a report whose business data had a key with a dot in
it was always given up.

Related entries: 38 (a report the cockpit could not store comes again, unless MongoDB refuses it
every time). This entry narrows 38. Its list of failures which come back every time names a key with a dot, and says that the cockpit
configures no replacement for the dot. That stays true by default. It stops being true once the new
property is set.

A dot in a key is allowed. The business data, `details`, is a map the workflow module fills, and a
key like `order.id` is a normal thing to put there. MongoDB reads a dot in a path as a step into a
nested document. So Spring Data refuses such a key unless it is told what to write instead.

Now the cockpit offers this as a property, `business-cockpit.mongodb.map-key-dot-replacement`. It is
not set by default, so nothing changes for an installation which does not set it. If it is set,
`MongoDbConfiguration` hands it to the converter of the cockpit's `MongoTemplate`, and Spring Data
writes the replacement instead of each dot. When it reads the record, it turns the replacement back
into a dot. Nested maps are handled the same way.

#### What it costs

Two things, and every text which offers the property names both:

- Search and sorting see what is stored. A column or a filter has to name the key in its stored
  form, like `details.order~id` for the replacement `~`. The path with the dot finds nothing.
- The way back is not exact. A key which holds the replacement already comes back with a dot in its
  place.

The full-text search is not affected, because the workflow module fills `detailsFulltextSearch`
itself. The changesets do not read `details`.

#### Where the property is named

If the property is not set, a report with such a key is still given up, as 38 says: with `422` over
REST, and skipped on Kafka. The reason in the body and in the error in the log now names the key,
the property, an example value and both costs. It stays one line, so the sender's log shows it.

The description of `details` in both specifications of the BPMS API says the same, and so does
`apis/bpms-api/README.md`. That changes nothing in the generated code but its Javadoc and its
`@Schema` annotations.

#### What a value has to be

A value which cannot work stops the start. Somebody set it so that such reports get stored, and a
cockpit which ignored it would give them up without saying so at the start.
`StartupConfigurationCheck` checks it before the first bean is built, and a failure analyzer shows
the reason, the property and a value to copy. These values are refused:

- an empty value, or one of nothing but spaces. Every dot would be dropped or become a space.
- a value with a dot. The stored key would have a dot again.
- a value with a `$`. MongoDB reads a field name which starts with `$` as an operator.
- a value with the character NUL, which MongoDB does not take in a field name.

#### Why not keep the dot

Spring Data can also write the key as it is (`preserveMapKeys`), and MongoDB accepts that since
version 5. But every path in the cockpit is a chain of dots: the search, the word suggestions, the
sorting with its index, the user interface, and the columns a workflow module declares. None of them
would reach such a key. Only `$getField` in an expression does, and the cockpit never builds one.
`AKeyWithADotInTheDetailsTest` measures both settings.

### 45. An end which arrives alone gives the record a start, and says which start where it can - a late creation of any record changed by decision 50, and who sees a user task changed by decision 54

*Merged into decision 18 on 2026-10-12, before the 1.0 release.* Decision 18 now says which start an
end gives a record it creates, and how `knownFromItsEndAlone` marks a record which waits for its
creation.

### 46. A changed user task the BPMS half cannot report right away is built when its entry is dispatched - the election moved to the dispatch by decision 47

*Merged into decision 43 on 2026-10-12, before the 1.0 release.* Decision 43 now says how a changed
user task is reported when its BPMS half cannot build the report in the application's transaction.

### 47. A report whose adapter nothing names is elected when its entry is dispatched

*Merged into decision 43 on 2026-10-12, before the 1.0 release.* Decision 43 now says that a report
never waits in the application's transaction, and that the election of an adapter nothing names
happens at the dispatch.

### 48. An update stream asks the visibility of the lists, and remembers what its browser shows

Decided on 2026-10-06, while story 1251 was built.

An event in the update stream is a wake-up call. It names the kind of entity, its id and what
happened to it. It does not say who it concerns. Each open stream decides that for itself, and it
decides with the visibility the lists use: `UserTaskVisibility` and `WorkflowVisibility`. There is
no second rule beside them. `GuiEvent.targetGroups` and `GuiEvent.matchesTargetGroups` are gone.

There is one stream per browser tab. Each subscription gets its own `SseEmitter`.

#### Who gets a change

A stream gets a change in two cases:

- One of its views lets the change through. The views are the widest view of its person
  (`everythingTheUserMayWorkOn`, `workflowsAddressedTo`), what each list of the application may show
  that person when the stream opens, and every view a list of that person was answered with. The
  second part matters for a list which shows more than the widest view, for example a support team's
  list of every workflow.
- Its browser shows the entity. This is how a browser learns that it has to drop something its
  person may no longer see. The id is already in the browser, so the wake-up call reveals nothing
  new.

The decision is made once per filtering tick, for all changes collected since the last tick. If
nothing changed, nothing is asked. If something changed, the database is asked once per kind of
entity, however many streams are open. That one query reads the changed entities, with only the
fields the visibility looks at: `UserTaskVisibility.TaskFacts` and
`WorkflowVisibility.WorkflowFacts`. Then every stream decides in memory, with
`UserTaskVisibility.letsThrough` and `WorkflowVisibility.letsThrough`. All this sits behind the
interface `UpdateStreamAudience`.

So the rule of a visibility exists twice: as the query of the lists, and in Java. That is the price
for a load which does not grow with the number of open tabs. We first built a version which asked
the database once per stream, and measured it. 450 streams cost 450 queries and about 100 ms per
tick on one machine. With a network between the cockpit and MongoDB it would be about half a
second. `TheVisibilityInMemoryAgreesWithTheQueryTest` keeps the two versions in line. It compares
them for every combination of the fields they read, and for a fixed sample of views built from the
record components. It also fails if the query reads a field the facts records do not carry. Whoever
changes one version of the rule changes the other one in the same commit.

By default the filtering tick runs every 250 milliseconds,
`business-cockpit.gui-sse.filtering-interval`. With one query per tick, that is less than four
queries a second even under heavy load. And a change reaches the browser as fast as it did before
the filter existed.

#### What a stream remembers

A stream remembers the ids which `getUserTasks`, `getUserTasksUpdate` and their workflow
counterparts answered to its person. A list request does not say which tab it comes from, so every
stream of the person remembers the answer. The ids the browser sends in an update request are not
remembered. The browser could name any id, and would then hear about changes of tasks it may not
see.

The memory is limited by `business-cockpit.gui-sse.max-known-ids-per-stream`, 2,000 by default, for
user tasks and workflows together. Above that limit, the stream keeps the ids of the answer which
went over it and forgets the rest. It then sends a reload event for every kind which lost an id. A
reload event is a wake-up call for the kind, with the type `RELOAD` and an empty id. The user
interface already loads its whole list on every wake-up call.

A new stream starts with a reload event for every kind. Its memory is empty, but the page may have
loaded a list before the stream opened. And after a reconnect, the browser still shows the lists of
the old stream.

#### When a stream ends

A stream ends when the sign-in it was opened with expires. The browser connects again and gets a
stream with the rights of its new sign-in. That is how a change of rights reaches the stream, for
example a new substitute, without a separate mechanism for substitutes. A sign-in without an end
keeps its stream until the tab is closed, the user logs out, or the user opens more streams than
`max-streams-per-user`.

### 49. 'npm update' lifts our own packages only - superseded by decision 62

#### What was wrong

The build step 'npm install' of the root POM, of `development/simulator` and of
`development/dev-shell-angular` ran `npm update --scope @vanillabp/**`. The idea was to fetch the
newest builds of our own packages. But `npm update` has no filter. Only `init`, `publish`, `search`
and `login` read `--scope`. So the step raised every npm dependency of the module to the newest
version its range allows, and wrote that into the checked-in `package-lock.json`. A build of
`apis/official-gui-api/client`, which needs none of our packages, changed 103 lines of `@rollup/*`
entries there. The release commits what its build changes. So every release also shipped whatever
npm had published that day.

#### What is decided

The step names the packages it may raise: the ones this repository publishes itself. The list is
the property `npm.own-packages` in the root POM. All three POMs call
`npm update ${npm.own-packages}`. npm skips a name the module does not use, still fills
`node_modules` from `package-lock.json`, and leaves the file alone. So one list serves every module.
Whoever adds a package to the repository adds its name to the list.

Updates of every other npm dependency come from Renovate, as they do for Maven, Docker and the
GitHub actions. A release no longer lifts them.

Today Renovate does not look at npm in this repository. `renovate.json` switches the npm manager
off until there is a reference interface to keep current. Until then the versions of other npm
packages stay as `package-lock.json` has them. This is wanted: the code which uses them will be
rewritten or dropped.

### 50. A creation which arrives late corrects the start, if its start is earlier

*Merged into decision 18 on 2026-10-12, before the 1.0 release.* Decision 18 now says that a
creation of a record the cockpit holds corrects its start where the creation is earlier.

### 51. A login is renewed while it is used, up to a maximum counted from the login

The cockpit's own token lived twelve hours and was never renewed. Since the update stream ends with
the token (decision 48), the whole user interface logged out after twelve hours, even in the middle
of work.

#### What is decided

- A request whose token has less than half of `business-cockpit.jwt.cookie.expires-duration` left
  gets a new cookie. The new token lives `expires-duration` again. `JwtRenewalFilter` does this. It
  runs right after `PassiveJwtSecurityFilter` and reads the authentication that filter restored.
- A login never lasts longer than `business-cockpit.jwt.cookie.max-login-duration`, counted from the
  login. The default is seven days. The first token is cut to this limit as well. If the limit
  leaves no more time than the old token has, nothing is renewed.
- The time of the login travels in the claim `auth_time`, the name OpenID Connect uses for it. A
  renewal keeps it. A token without it counts from its `iat`. Such a token was issued before this
  change or by an application itself, and it was never renewed, so `iat` is its login time.
- A renewal copies all claims of the old token. Only `iat`, `exp` and `jti` are new. So the user and
  the groups stay as they were at the login. A group somebody gets or loses reaches the cockpit at
  the next login. The longest this can take is now `max-login-duration`, no longer
  `expires-duration`.
- The update stream does not renew (`WebSecurityConfiguration.updatesRequestMatcher`). It connects
  again by itself, so a tab nobody looks at would otherwise stay logged in for the whole maximum.
  Every other request with a valid token renews, including `current-user` and the proxy to the
  workflow modules.
- Both durations are checked when the application starts. A value which is not an ISO-8601 duration
  greater than zero stops the start (`JwtLifetimeIsNotUsableException`). A maximum shorter than
  `expires-duration` starts with a warning, because it switches renewal off.

#### What it costs

- An open stream still ends when the token it was opened with expires. With renewal that happens
  once per token lifetime while somebody works, and the browser connects again with the new
  cookie.
- Several requests in the second half of a token each get a new cookie. That is harmless: the
  browser keeps the last one.
- A login by standard OAuth would bring its own renewal, with refresh tokens. If the cockpit moves
  to it, this decision goes away together with today's login.

### 52. Main is built once a night against fresh snapshots, with a tool of our own

Decided on 2026-10-07 by the maintainer, story 1418. This answers the open question of decision 35.

#### The open question of decision 35

Decision 35 asked whether the chain check should become one tool together with the platform
strand. The answer is no. The cockpit repositories keep their own tool, and we do not wait for a
shared one. `bin/check-the-chain.sh` stays as it is.

#### What the chain check cannot see

The chain check asks whether the newest run on main was green. It builds nothing. So a main
which a new snapshot breaks, while nobody pushes, still looks green to it. That happened at the
end of September 2026. A commit of the platform broke a test here, and main stayed red for five
days. Only the release-line matrix of `businesscockpit-camunda8-adapter` built anything at night.

#### What runs now

`business-cockpit`, `businesscockpit-camunda7-adapter` and
`businesscockpit-process-engine-api-adapter` each have a workflow `.github/workflows/nightly-build.yaml`.
Once a night it calls the repository's `build.yaml` on main. That is the pull-request build, which
passes `--update-snapshots`. Without that flag Maven checks a snapshot once a day, and the runner
restores its local repository from a cache.

- It calls the pull-request build and does not copy it. So the night proves what a pull request
  proves, and a change to the build reaches the night without a second edit.
- It publishes nothing and pushes nothing. It has no push trigger, so a push to a branch costs no
  CI time.
- It runs in the concurrency group of the publish of main, so a build and a publish of the same
  repository never run at the same time. GitHub keeps one waiting run per group, and a new one
  takes the waiting place. So before the build joins the group, a first job waits until no
  publish of main runs or waits. Otherwise the night could cancel a waiting publish and leave
  the head of main unpublished. It waits one hour at most. After that the night is red and says
  why.
- The three runs ask at 00:29, 00:53 and 01:17 UTC. That is after the matrix of the Camunda 8
  adapter and before the chain check, which counts the nightly build as one more run on main.

The Camunda 8 cockpit adapter gets no nightly build. Its release-line matrix already builds every
night with `--update-snapshots`.

#### How a red night is reported

The same way as the release-line matrix of the Camunda 8 adapter. A red night opens an issue with
the label `nightly-build` in the repository that broke. A night which is still red is a comment on
that issue, never a second issue. A green night after a red one is a comment as well, and the
issue stays open until somebody closes it. The comment names the failed jobs and the `[ERROR]`
lines of their logs. A cancelled night says nothing.

#### What it costs

One full build per repository and night, frontend checks of this repository included. A flaky
test can now make a night red. That is a price we accept: one issue with a comment per night is
easy to read, and a real break looks the same on the second night.

Note (2026-10-11): This entry was decided on 2026-10-07, but the commit which gave it its number
removed the waiting file and did not add the entry here. It was put back from the history of
`DECISIONS.pending/1418.md`. Since decision 63 this repository has no user interface, so the night
runs no frontend checks.

### 53. The SPI only promises what reaches the cockpit

A method of the SPI for Java has to change what the cockpit shows or does. A method which gets lost
on the way to the cockpit does not belong in the SPI.

#### What was removed

`WorkflowDetails#getDetailsCharacteristics()` and the interface `DetailCharacteristics` it returned.
For each key of `details`, it said whether the value was sortable and whether it was filterable.

The one implementation, `WorkflowEvent` in `extensions-commons/core`, always returned an empty map.
The BPMS API of the cockpit has no field for it, so no value could ever reach the server. No adapter
and no API description used the name. Somebody who set it would see no effect and still believe
the cockpit followed it.

#### Removed, not deprecated

Version 1.0 is the first version on VanillaBP 2. A method which never did anything needs no time
to phase out. After 1.0 the same change would break the SPI.

#### If it comes back

Sorting and filtering by a detail needs a field in the BPMS API and a viewer which reads it. Once
both exist, the SPI can get a method for it again.

### 54. The report which creates a user task says who sees it

Related entries: 18 (the timestamp of the event decides which report the cockpit stores, and every
report creates a record the cockpit does not hold) and 19 (an end overwrites what it reports). For
who sees a user task, this entry changes what decision 18 says a later change writes, and what a
creation fills in for a record known only from its end.

#### What was wrong

A change of a user task replaced its candidate groups and its excluded candidate users. It also
replaced the assignee, if it named one. So a workflow module could give an open task to other people
by reporting it again. That undid a takeover in the cockpit without anybody noticing. It also made
it hard to find out later why a person worked on a task.

#### What the cockpit does now

Four fields say who sees a user task: `assignee`, `candidateUsers`, `candidateGroups` and
`excludedCandidateUsers`. The report which creates the task in the cockpit sets them. After that no
report changes them: no change, no end, and no creation which arrives late. Only the cockpit itself
still changes the assignee and the candidate users, when somebody claims the task or assigns it to
somebody.

`admittedUsers` is not part of this. Every report may set it, because it only adds readers. An end
which admits nobody leaves the stored list alone, as decision 19 says for every list of an end.

The report which creates the task is usually the creation. But a change or an end can arrive first
and create the task (decision 18). Then that report says who sees the task, and the creation
which arrives later changes nothing about it. So a change and an end carry the four fields as well,
and the server decides. If it does not hold the task yet, it uses them. If it does, it ignores them.

One case is different: a dangling task. A task which names no assignee, no candidate user and no
candidate group is dangling, and the cockpit shows it to everybody. `UserTask.isDangling()` is the
existing definition, and the cockpit stores the flag from the fields every time it saves the task.
A dangling task takes who sees it from the first later report which names somebody: a change, an
end, or a late creation. After that it is no longer dangling, and the rule above holds.

Version 1 of the API is deprecated. In version 1.1 every report carries all values, so a task which
a report of version 1.1 created is dangling only if it really names nobody. The exception covers
what is left: ends of version 1, which carry none of the four fields, and ends of a BPMS which could
no longer describe the task when the end was reported.

The rule holds on every way in: REST version 1, REST version 1.1 and Kafka. It lives in one class,
`io.vanillabp.cockpit.bpms.WhoSeesAUserTask`, next to `OrderOfReports`. `UserTaskService` calls it
for every change, end and creation of a task it already holds. The mappers map the four fields like
any other field. The old special case, where an update kept the assignee if it named none, is gone,
because the rule covers it.

A report which names other people than the cockpit holds is not a mistake. The workflow module
cannot know whether the cockpit already holds the task. So the cockpit writes a DEBUG line about it,
not a warning.

Cases are not part of this. `accessibleToUsers` and `accessibleToGroups` of a workflow stay
changeable, because the group of people who may read a case can grow for a business reason.

#### How a workflow module hands work to other people

It ends the task and enters it again, for example with a boundary event which leads back into the
same user task. The new task is a new record in the cockpit, and its creation says who sees it.

#### What was rejected

- A provider type per point in the life of a task. It would be clean, but it breaks the SPI and
  puts the topic in front of every developer.
- Setters which do nothing once the task exists. The extension cannot know for sure whether the
  cockpit holds the task, because the reports arrive in no fixed order.

#### What it costs

A module which used to reassign tasks by reporting them again has to model that in BPMN. A late
creation after an end which named people cannot correct them, even if the end was reported from an
older state.

### 55. A list request without paging values gets defaults

#### What was wrong

The OpenAPI document of the GUI API calls `pageNumber`, `pageSize` and `sortAscending` optional.
The controllers of the task list and the case list passed them on as `int` and `boolean`. So a
request which left one of them out ended in a `NullPointerException` and HTTP 500, for
`POST /usertask`, `POST /workflow` and both updates with `PUT`. The answer even carried the text of
the exception. A client which kept to the document got a server error for nothing.

#### What the cockpit does now

- `pageNumber` defaults to 0, the first page.
- `sortAscending` defaults to `true`, in the list requests and in the update requests.
- `pageSize` has no default. A missing page size is answered with 400 and the body
  `The request is not valid: 'pageSize' is missing.` The user interface decides how many rows a
  page holds. A value picked by the server would only hide that the client forgot it.
- The schema itself refuses with 400 a page size below 1, an update size below 1 and a page number
  below 0. It now has a `minimum` for each of them.

The defaults are written into the OpenAPI document, and the class
`io.vanillabp.cockpit.util.ListPaging` applies them. The generated model sets the same defaults if
a field is left out. But a client can still send `null`, so the controllers do not rely on that.

`POST /workflow/{workflowId}/usertasks` keeps its own default of 100 for `pageSize`. It shares the
request type with the task list, which is why `pageSize` is not `required` in the schema.

#### How the 400 is built

A controller which finds a mistake throws `BcInvalidRequestException` from `commons`.
`RestfulExceptionHandler` answers it in the same words as a request which breaks its schema. So a
client reads one kind of answer, whichever check found the mistake.

#### Tests

`AListWithoutPagingValuesTest` in `business-cockpit` sends the requests through Spring MVC, with
the real bean validation and the real exception handler.
`RestfulExceptionHandlerTest#aMistakeAControllerFoundIsAnsweredLikeABrokenSchema` holds the wording.

### 56. The unused field `query` leaves the GUI API

#### What was wrong

`UserTasksRequest` and `UserTasksUpdateRequest` of the GUI API had a field `query`. No code read
it. The task list searches by `searchQueries` only, and a `SearchQuery` without a `path` is the
full-text search. A client which set `query` got every row and no error. `WorkflowsRequest` and
`WorkflowsUpdateRequest` never had the field.

#### What the cockpit does now

The field is gone from the OpenAPI document, and so from the generated Java model and the
generated TypeScript client. No caller in this repository set it: not the user interface in `ui`,
not the development shells and simulators in `development`, not the tests.

The other choice was to implement it. That was rejected for two reasons. `searchQueries` already
does the job. And removing the field before version 1.0 breaks nobody, because it never did
anything.

#### What it does not change

The server still ignores fields it does not know, as Spring Boot's JSON reader does by default. So
an old client which still sends `query` gets the same answer as before: every row and no error.
Only the API document no longer promises it. Refusing unknown fields would change every endpoint,
and that is not part of this decision.

### 57. A sort path cannot create indexes without limit

#### What was wrong

The lists of user tasks and of workflows are sorted by the paths in the field `sort` of a request.
The server created a MongoDB index for every combination of paths it had not seen before. It did
not check the paths, and it had no limit. So every logged-in user could create indexes. We measured
it on 2026-10-07 against the cockpit of this repository. A hundred requests with a hundred unknown
paths all got 200, and the collection `usertask` went from 0 to 61 sort indexes. Together with the
cockpit's own indexes that makes 64, which is the most MongoDB allows. After that nobody could
create a new index, and every index makes each write a little slower.

Every application can build its own user interface. So it no longer protects the server that the
shipped user interface only sends column paths.

#### What the cockpit does now

A path in `sort` names one of two things:

- a field of the list: a field of `UserTask` or `Workflow` in the GUI API which the server stores
  under the same name, like `dueDate`, `title.de` or `assignee.sort`;
- a key of the business data below `details.`, like `details.customer.name`.

Each part of a path holds letters, digits and `_` only, and below `details.` the `-` as well. A
workflow module may report a key like `order-id`, and its column stays sortable (the maintainer,
2026-10-07). Where `business-cockpit.mongodb.map-key-dot-replacement` is set, the replacement may
appear below `details.` too, because a column names such a key in its stored form. Any other path
is answered with 400, for the list and for its update, and no index is created.

Each collection has at most `business-cockpit.mongodb.sort-indexes-per-collection` sort indexes, 30
by default. A sort index is an index whose name starts with `_sort_`. The cockpit counts them in the
database, so several instances share the limit. Once the limit is reached, a new combination is
sorted without an index of its own, and the server warns once per combination. The warning names
the key and says how to free a place. The value is checked at startup: a whole number from 0 to 60.
60 leaves room for the cockpit's own indexes below MongoDB's limit of 64.

Both lists use one class, `io.vanillabp.cockpit.util.SortIndexes`. It replaces two copies of the
same code, which kept their state in static fields.

#### What was rejected

- An allowed list of paths per workflow module, taken from the columns a module declares. The
  columns live in the user interface of the module, and the server never sees them.
- Refusing a new combination once the limit is reached. The list would break for a user who only
  clicked a column, while sorting without an index still gives the right answer.

#### What it costs

A key of the business data with a space or another character outside the rule, like `order id`, can
be shown in a column but no longer sorted by. Before, it was sorted and got an index. The module can
report it as `order_id`, or mark the column as not sortable.

#### Tests

`SortIndexesTest` in `business-cockpit` holds the rules against a real MongoDB.
`StartupConfigurationCheckTest` holds the startup check of the limit. `SortPathsTest` in `container`
holds both lists through HTTP, including a hundred new paths which leave 30 sort indexes per
collection.

#### Filters follow the same rule

The path of a filter (`SearchQuery.path`) and the parameter `path` of the suggestions for a search
field also went into the database query unchecked. They create no index. But a client could filter
on a field the GUI API never shows, and guess its values from what the list answers. Since
2026-10-07 (story 1463) both follow the rule above, for both lists. Anything else is answered with
400, which names `searchQueries.path` or `path`. A filter without a path is the full-text search and
stays allowed. The rule lives in one class, `io.vanillabp.cockpit.util.ListPaths`, which
`SortIndexes` uses as well. `ListPathsTest` and `FilterPathsTest` in `container` hold it.

### 58. `OpenTasksWithFollowUp` is another name for `OpenTasks` - superseded by decision 70

#### What was found

A list of user tasks has six modes. `UserTaskService.buildUserTasksCriteria` treats four of them as
open tasks: no `endedAt`, or one after the time the list was first read. Two of them then add a
condition on `followUpDate`:

- `OpenTasksWithoutFollowUp` keeps tasks without a follow-up date or with one which is due.
- `OpenTaskOnlyFollowUp` keeps tasks with a follow-up date in the future.

`OpenTasks` and `OpenTasksWithFollowUp` add nothing. So both show every open task, with or without
a follow-up date. The name `OpenTasksWithFollowUp` sounds like a filter, but no code ever had one,
and no comment said what it was meant to be.

#### What the cockpit does now

Nothing changes in what a list shows. `OpenTasksWithFollowUp` stays in the GUI API as another name
for `OpenTasks`. The OpenAPI document describes all six modes, and so do the comments of the enum
`UserTaskService.RetrieveItemsMode`.

The other choice was to change `OpenTasks` so that it hides tasks with a follow-up date in the
future. That was rejected for two reasons. `OpenTasks` is the default of `PUT /usertask` and of the
suggestions of a search field. And `OpenTasksWithoutFollowUp` already shows exactly that list.

The dev-shell simulator in `development/dev-shell-simulator` answered `OpenTasksWithFollowUp` with
every task, ended ones included. It now answers it like `OpenTasks`, the same as the cockpit.

### 59. The extension knows which variables its details providers read - replaced by decision 60

A `@UserTaskDetailsProvider` method may take a process variable with `@TaskParam`. Camunda 7 hands a
BPMS half every variable of a task, so the value is there. A Camunda 8 job carries only the
variables its worker asked for, so the Camunda 8 half has to know the names before the first task
arrives. Stephan decided on 2026-10-09 that `@TaskParam` stays and gets its value on Camunda 8 as
well.

The extension now notes the names. `DetailsProviderTaskParams` reads the `@TaskParam` parameters of
each provider in the annotation check of the `@UserTaskDetailsProvider` contract. VanillaBP runs
that check for every method it scans and binds. So the extension reads the same methods and does not
scan any class a second time. The names are kept by lookup key: the element id, the task definition,
the method's name if the annotation names neither, and `*` for a provider of every task.

A BPMS half asks with
`BusinessCockpitEventPublisher.variablesTheDetailsProvidersRead(taskDefinition, bpmnTaskId)`. It is
a default method which answers an empty list, so a half which does not ask is not affected. The
answer is also empty if the application reports no user tasks.

The names are not kept per workflow module or per BPMN process. The annotation check shows a method
and its annotation, but not the process the method was registered for. So the answer for a task
combines the names of every provider of the application which serves a key with the same spelling.
A half may therefore fetch a variable which a provider of another process reads. It never misses
one.

The platform would be the better place for the question. It knows each method together with its
module and process, and it answers the same question for `@WorkflowTask` methods with
`WorkflowTaskWiring.taskParameterNames`. `ExtensionHandlers` has no such method yet. Once it has
one, `DetailsProviderTaskParams` can ask it and drop its own list, and the answer gets as narrow as
the one for workflow tasks.

Since 2026-10-09 the platform has that method. Decision 60 says what the extension does now.

### 60. VanillaBP says which variables the details providers of a task read

Decision 59 kept its own list of the names, and the list knew nothing of workflow modules or BPMN
processes. VanillaBP now answers the question itself, with
`ExtensionHandlers#taskParameterNames(annotationType, workflowModuleId, bpmnProcessId, lookupKeys)`.
It resolves the keys the same way it binds a provider for that place, per workflow module and BPMN
process. It returns only the `@TaskParam` names it binds, sorted and without duplicates.

So the extension keeps no list any more. `DetailsProviderTaskParams` is gone, and so is the
annotation check which filled it. `BusinessCockpitHandlers.userTaskContract()` takes no parameter
again.

`BusinessCockpitEventPublisher.variablesTheDetailsProvidersRead` now takes four values:
`workflowModuleId`, `bpmnProcessId`, `taskDefinition` and `bpmnTaskId`. The extension builds the
keys with `BusinessCockpitHandlers.lookupKeysOf`, element id first, and passes the question on with
`UserTaskDetailsProvider` as the annotation. If the application reports no user tasks, the answer is
still empty and VanillaBP is not asked.

The old method with two values is removed, not kept next to the new one. Only the Camunda 8 half
called it, and it moves to the new method in the same change. A half which never asked is not
affected, because the method is still a default method which answers an empty list.

The answer can still name one variable too many, but now for a different reason. Several providers
of one key may split the versions of a process between them. Then VanillaBP also counts the provider
for every task (`*`), although it may never run in this process. A provider of another process no
longer counts. A worker which serves a task in several BPMN processes asks once for each process and
fetches all the names it gets.

`VariablesTheDetailsProvidersReadTest` holds what the extension passes on.

### 61. Notifications form one group per business case

A user sets notifications for all workflows and, as an exception, for single workflows. Until now a
workflow here meant the workflow module and the BPMN process of the user task. So a task of a
process which the case started by a call activity formed a group of its own, named after the called
process. To the user this is one process, only split into several models to keep them readable. So
the group is now the process of the case. A called process with a workflow aggregate of its own is a
case of its own and keeps its own group. This holds for every BPMS.

The server cannot tell the two kinds of called process apart. It follows the case the workflow
module names: the `workflowId` of the task. So a called process with an aggregate of its own gets
its own group wherever its module files its tasks under a workflow of its own.

The cockpit learns the case of a task from the task's `workflowId`. The workflow module files the
task under that case. So the process of the case is the process of the workflow stored under that
id. If the cockpit holds no such workflow, the task counts for its own process. That happens while
the report of the workflow has not arrived yet, and for a module which reports no workflows. The
rule is applied when it is needed, and not stored on the task:

- `CaseProcess.of` reads the workflows of all tasks of one poll cycle with one query. The
  notification poller passes the result to `NotificationScanner`, which uses it to look up the
  user's setting.
- `UserTaskService#getVisibleWorkflows` lists the groups for the settings page. It joins the
  workflows in the same query (`$lookup`) and groups by the case's process. The title of a group is
  the `workflowTitle` of a task of the case's own process. Only if the user sees no such task, it is
  the title of a task of a called process.

So nothing stored has to change. A task stored before this change counts for its case as soon as
the case is stored as well.

A setting a user made for a called process before this change is no longer read. Its key stays in
the user's configuration, and the settings page offers the case's process instead. We did not copy
the setting over. One called process may belong to several cases, and its setting may contradict
the one the user made for the case.

`getVisibleWorkflows` now runs as a typed aggregation. Without types, its criteria were not mapped.
`candidateGroups.id` and the other nested ids are stored as `_id`. So a user who reached tasks
through a group or as a candidate saw no workflow on the settings page.

`NotificationScannerTest` and `ATaskOfACalledProcessCountsForItsCaseTest` hold the rule, the second
one against a real MongoDB.

### 62. The Maven build builds no user interface

Decided on 2026-10-09.

No module of this repository runs npm any more. The `frontend-maven-plugin` is gone from every POM,
and so are the `skip.npm*` properties, `npm.registry`, `npm.own-packages` and the profiles
`java-install`, `local-install`, `unpublish-npm`, `prerelease-npm`, `release-npm` and
`skip-release-npm`. The workflows run no npm step either. This replaces decision 33, which switched
the npm side off, and decision 49, which said what the npm step 'npm install' may update.

#### Why

The user interfaces are moving to repositories of their own. Until then, keeping their build alive
here costs work and gains nothing. The pull request build left the npm side out anyway, with
`-Pjava-install`, and so did the publish of main. Only the job `frontend` still checked the
packages, and it failed on the pull request which moved the snapshots to Maven Central. This also
removes the duplicate `frontend-maven-plugin` entries, which Maven 3.10 refuses.

#### What changes

The npm sources stay where they are: `ui`, `development/dev-shell-react`, `-angular` and `-vue`,
`apis/official-gui-api/client`, `business-cockpit/src/main/webapp` and the two web applications of
`development/simulator`. Their `package.json` files and their sources are untouched. Decision 63
removed them a day later.

The modules which did nothing but run npm are no longer part of the reactor, and their POMs are
deleted: `ui`, `ui/bc-types`, `ui/bc-shared`, `ui/bc-ui`, `apis/official-gui-api/client` and the
three dev shells for React, Angular and Vue. Without npm they would build empty artifacts, and
`bc-types` and `bc-ui` would publish an empty jar.

`business-cockpit` no longer generates the TypeScript client of its web application. It still
generates the Spring server of the GUI API from the same specification. The Renovate rule which
held the OpenAPI generator below 7.0 for the TypeScript clients is gone as well.

So the jar of `business-cockpit` carries no user interface, and neither does the runnable jar of
`container` or of `development/simulator`. Nothing in `target/classes/static` comes from a build any
more. A path which no controller answers used to get the shell of the single-page application. Now
`SpaNoHandlerFoundExceptionHandler` answers it with 404 if the application has no shell. An
application which brings its own shell at `application.spa-default-file` still gets it.

A release publishes no npm package, to npmjs.com or anywhere else. The release workflow has no
input `npm-bypass-2fa-token` any more, and it leaves the versions in the `package.json` files as
they are. The npm packages published so far stay where they are. The publish of main no longer
deletes old npm snapshots on GitHub Packages.

#### What points at this

|                                  place                                  |                 what it says                 |
|-------------------------------------------------------------------------|----------------------------------------------|
| `pom.xml`, above the modules                                            | no module runs npm                           |
| `business-cockpit/pom.xml`, the OpenAPI generator                       | the TypeScript client is no longer generated |
| `SpaNoHandlerFoundExceptionHandler`                                     | 404 when the application has no shell        |
| `.github/workflows/build.yaml`, `publish-snapshots.yaml`, `release.yml` | no npm step                                  |
| `renovate.json`                                                         | no pin of the OpenAPI generator              |
| `README.md`, `AGENTS.md`, `development/README.md`                       | building without npm                         |

### 63. The repository holds no user interface and no npm package

Decided on 2026-10-10.

Everything with a `package.json` is gone from this repository:

- the React application in `business-cockpit/src/main/webapp`
- the packages `ui/bc-ui`, `ui/bc-shared` and `ui/bc-types`
- the TypeScript client in `apis/official-gui-api/client`
- the dev shells `development/dev-shell-react`, `-angular` and `-vue`
- the two web applications of the simulator, `development/simulator/src/main/webapp-react` and
  `webapp-angular`

With them went what only served them: `openapi-generator-fixes`, whose templates were for the
TypeScript client alone, the local npm registry in `development/verdaccio` and its service in
`docker-compose.yaml`, the npm scripts in `.github/scripts`, and the Renovate rule which switched
npm updates off. Decision 62 had left the sources in place. This one removes them.

#### Why

Stephan decided on 2026-10-10: no more npm builds in this repository, and the dev shell user
interfaces leave as well. A dev shell has to fit the user interface it stands in for, so it belongs
in that interface's repository. No new repository is made now. The Git history keeps the sources,
and Stephan picks later what he keeps.

#### What stays

`simulator` and `dev-shell-simulator` stay as Java modules. Both answer the server side and need no
user interface for that. The simulator reports user tasks and workflows to a cockpit and has its
test data form as a server page. The dev shell simulator answers what a dev shell asks, and the
local user directory of `container` loads its users from it. A task the simulator reports still names
`/remoteEntry.js` as its form, which nothing serves now.

`container` builds a jar without a user interface. `SpaNoHandlerFoundExceptionHandler` stays. An
application which puts a shell at `application.spa-default-file` still gets it for every unknown
path, and one without a shell answers 404. The container tests used a stand-in `index.html` to
show the shell. That stand-in is gone, and the tests now check the 404.

The npm packages published so far stay on npmjs.com and on GitHub Packages. No new version comes
from here.

#### What points at this

|                                 place                                 |               what it says                |
|-----------------------------------------------------------------------|-------------------------------------------|
| `pom.xml`, above the modules                                          | no user interface and no npm package here |
| `business-cockpit/pom.xml`, the OpenAPI generator                     | the TypeScript client is gone             |
| `.github/workflows/publish-snapshots.yaml`, `release.yml`             | Java artifacts only                       |
| `UnknownPathsTest`, `ApplicationWithoutTheBaseClassTest`              | 404 for an unknown path                   |
| `README.md`, `AGENTS.md`, `UPGRADE.md`, the module READMEs, the skill | no user interface here                    |

### 64. The version a start deployed needs a details provider which covers it

Built by story 1476 on 2026-10-11. Stephan: "Das Verhalten sollte bei Platform und Extension
gleich sein". It uses platform story 954, which opened the check of platform decision 126 to
extensions.

A user task of the model a start deploys may have `@UserTaskDetailsProvider` methods. If none of
them covers the version the BPMS gave that model, the start fails. The same holds for a process and
its `@WorkflowDetailsProvider` methods. Before, such a provider passed the start, and the task was
reported without its details at every event. The core stops the start for a `@WorkflowTask` method
in the same case, so the extension now does what the core does (decision 16).

**The same code.** This repository builds none of the check. Both contracts say
`theDeployedVersionNeedsAMethod(...)`, with one sentence about what a missing provider costs:
"Every report about such a user task (workflow) then goes out without the details of its
provider." The platform checks the methods against the version and writes the message, the same
message a `@WorkflowTask` method gets.

**Who names the elements.** The platform knows the methods, but not the user tasks of a model. A
BPMS half names them while it wires the model, through `BusinessCockpitEventPublisher#userTaskWired`.
It passes the same values it later passes with the events of the task. So the check picks the
providers an event would pick. The platform-neutral half names the process itself for
`@WorkflowDetailsProvider`. The contracts are registered at the first wiring at the latest, because
the platform reads them when it checks.

**What is not asked.**

- A user task or a process with no provider at all. Providers are optional.
- A process the application declares only as a secondary process (`secondaryBpmnProcesses`) is not
  checked for its `@WorkflowDetailsProvider`. It runs on the aggregate of its class. So it is a step
  of the caller's case and never gets a workflow report of its own. A called process with an
  aggregate of its own is the primary process of its own class and is checked there. The scan hook
  of the contract reads which process is a secondary one from the `@WorkflowService` annotation of
  the class VanillaBP scanned.
- A BPMS which reports no deployed version. The Process-Engine-API is such a BPMS today, so the
  check never runs there and its half names nothing.
- A user task the application switched off (`user-tasks-enabled`) or workflows it switched off
  (`workflow-list-enabled`). No provider is called there.

**A task of a called process counts in the version of the called process.** The version of a task
provider always refers to the BPMN model the task belongs to. For a task of a called process, that
is the called process, both at the start and at an event. Platform decision 123 says the same. At
the start, a half names the task under the called process, and the platform checks its providers
against the version the BPMS gave the called process. At an event, every half reports the called
process and its version with the task. Camunda 7 takes the process definition of the task's
execution, Camunda 8 the version of the job, and the Process-Engine-API the version tag of the
delivery. A test in each of the three repositories holds this.

**What stays a warning.** A provider which serves no version the BPMS holds is still named, and the
start goes on (decision 24, platform decision 60). That finding is about a method without a task.
This one is about a task without a method.

`TheDeployedVersionNeedsACoveringProviderTest` on Spring Boot and the `DeployedVersion…Test`
classes on Quarkus hold the cases: a covering provider, a user task and a workflow without one, a
process without any provider, a provider of a version nobody holds, and a called process whose
task provider is held against its own version.

### 65. `ui-uri-type` is a convention, and VanillaBP knows no names for it

The value of `ui-uri-type` is agreed between a workflow module and the user interface which loads
it. VanillaBP passes it on and never reads it, so VanillaBP has no names for it either.
`io.vanillabp.cockpit.extension.config.UiUriType` is gone, with its two constants and its list of
names. No Java code and no message of VanillaBP names a value any more.

This changes decision 32 in two places. That entry kept the class "as two string constants and the
list of names for that one message", and the message offered `EXTERNAL` and `WEBPACK_MF_REACT`.
Both made sense while the cockpit shipped a user interface. Since decision 63 it does not, and a
user interface built today picks its own names. A hint with the old names then sends the developer
the wrong way. What decision 32 says about the server still holds: the field is a string, the server
stores it and hands it out unchanged, and the address is built in the user interface.

#### The value stays required

The start of an application still refuses a workflow module without `ui-uri-type`, and it still
accepts any string. A user interface needs the value to know how to load the module, and a missing
value shows up at the start and not later in a browser. The message now says that the value belongs
to the cockpit user interface and that the names are written down there.

#### Whether a path is an address

`EXTERNAL` was the one value with a meaning for addresses: its path was the whole address. That
meaning moves from the type to the path. A cockpit user interface follows one rule. A `uiUriPath`
which starts with `http://` or `https://` is opened as it is. Every other path gets
`/wm/<workflowModuleId>/` in front of it. VanillaBP needs no constant for that.

#### Where the names come from instead

A user interface which wants its workflow modules to use constants ships them itself, as a small
jar next to the user interface. That jar lists the names this user interface understands. VanillaBP
does not provide such a jar.

#### Where this decision is referred to

Each of these says it in its own words, so none of them has to cite a number:

- `extensions-commons/core/src/main/java/io/vanillabp/cockpit/extension/config/BusinessCockpitConfiguration.java`,
  the comment above the `ui-uri-type` check
- `extensions-commons/core/src/main/java/io/vanillabp/cockpit/extension/config/ConfigurationKeys.java`,
  the Javadoc of `UI_URI_TYPE`
- `spi-for-java/src/main/java/io/vanillabp/spi/cockpit/usertask/PrefilledUserTaskDetails.java` and
  `spi-for-java/src/main/java/io/vanillabp/spi/cockpit/workflow/PrefilledWorkflowDetails.java`,
  the Javadoc of `setUiUriPath`
- the four OpenAPI files under `apis`, the schema `UiUriType` and the descriptions of `uiUri` and
  `uiUriPath`
- `UPGRADE.md`, the section about `uiUriType`
- the wiki pages `Configuration`, `Connecting-a-workflow-module` and
  `User-task-forms-and-status-sites`

### 66. The IDE learns the cockpit's keys from the Spring Boot jar, and a test keeps them complete

Built by story 994 on 2026-10-28.

An IDE offers the keys of `application.yaml` and marks a key it does not know. It reads them from
`META-INF/spring-configuration-metadata.json` in the jars of the application. Until this story
`extensions-commons-spring-boot` shipped no such file, so every key of the cockpit looked unknown.
Each Business Cockpit adapter brings that jar along, so an application gets the file with the
adapter it adds.

The file has two parts:

- The configuration processor writes an entry for every key below `vanillabp.cockpit`, with the
  Javadoc of its field in `CockpitOverlayProperties` as the description. It also writes one entry
  for `vanillabp.workflow-modules`, with the type of the map's values. The processor never
  describes the keys below a map key, because the application chooses that key. An IDE which
  follows the value type finds the keys of a workflow module, a workflow and a user task there. We
  expect IntelliJ IDEA to do this, but nobody tried it in an IDE yet.
- `additional-spring-configuration-metadata.json` is written by hand. It adds the defaults, and
  better words where a field's Javadoc is too short for somebody who reads it in an IDE. The
  metadata format has no name for "any workflow module", so the levels below a workflow module
  cannot get entries of their own. The description of `vanillabp.workflow-modules` names every key
  of each of these levels instead. `initiator-source`, which a workflow module and a workflow may
  answer for themselves, names those places in its description.
- The keys of version 1 which this version does not read are described as deprecated with level
  `error` and a reason, so an IDE marks them. They are the keys of
  `ConfigurationKeyCheck.keysOfVersionOne()`. `group-hierarchy-bean-name` stood below a workflow
  module and cannot get an entry. The description of `vanillabp.workflow-modules` names it.

Every value below `vanillabp.cockpit` is bound as text, and the core parses it. So the type in the
file is `java.lang.String` for a flag and a span of time as well. The description says what the
core accepts.

`EveryKeyIsKnownToTheIdeTest` holds two sides against each other and against the file. One side is
what Spring Boot binds: it walks `CockpitOverlayProperties` like the binder does. The other is what
the cockpit lets pass: the lists of `ConfigurationKeys` per level, and the keys of version 1. The
test fails when the two sides differ, when a key has no entry, when an entry describes a key nobody
reads, and when a default in the file differs from what the cockpit starts with. It checks a default
by binding the key with that value, and the configuration the core reads must stay the same as
without the key.

`vanillabp.cockpit.process-engine-api.remembered-user-tasks` is described here and in no other jar.
Only the Process-Engine-API half reads it, but this module binds it, and the processor writes an
entry for every field it binds. Keeping it out here would need a way around the processor. The
default `1000` lives in the Process-Engine-API half, so this test leaves that one default alone. The
test of that repository reads this jar's file and holds the default against its own constant.

The platform also writes an entry `vanillabp.workflow-modules`, with a type of its own, and so do the
BPMS adapters. Which entry an IDE uses when several jars describe the same name was not tried in an
IDE. The Quarkus modules are not part of this decision.

### 67. A wrong rollback of a changeset is repaired by a new changeset

Decided on 2026-10-29, by story 1513.

The rollback commands of a changeset of the cockpit are never fixed in the changeset itself. A new
changeset in a new class next to it, `V000002`, `V000003` and so on, rewrites the stored record.

#### Why

The changeset library (`com.phactum.mongodb:mongodb-changesets`) stores a record per changeset with
the id, the order, the time and the rollback commands. It writes the rollback commands when the
changeset runs. A database which ran the changeset keeps the commands of that time, whatever the
code says later. Only a new changeset, which runs on every database once, reaches those records.

#### What was measured

`ARollbackDropsWhatItsChangesetCreatedTest` runs against a real MongoDB. It runs each of the five
changesets which create a collection, with the other four collections in place, stores its rollback
commands the way the library does, and rolls back. Before the repair, four of five were right. The
changeset of the workflow modules (`workflowmodules` `V000001#createWorkflowModuleCollection`,
order 2000) dropped `workflow` and left `modules`: the collections left over were `users`,
`modules`, `usertask` and `notification_outbox`.

#### The repair

`workflowmodules` `V000002#correctTheRollbackOfTheWorkflowModuleCollection`, order 2001, rewrites
the stored record of order 2000 from `{ drop: 'workflow' }` to `{ drop: 'modules' }`. It does so on
old and new databases alike, because a new database gets the wrong command from order 2000 too. A
record with any other command is left alone, and a database without the record gets none.

### 68. Changeset 1008 is fixed in place

Decided on 2026-10-29 by the maintainer, story 1514.

Changeset 1008 (`workflowlist` `V000001#introducePersonAndGroupForWorkflows`) is fixed in its own
code. No new changeset repairs it. This is an exception: as a rule, a changeset which was part of a
release is not changed again.

#### What was wrong

Release 0.0.3 stored the users and groups a workflow is accessible to as plain ids. Changeset 1008
turns them into persons and groups. For the groups it asked whether the new, still empty list holds
a string, so it never filled that list. `AMigrationKeepsTheGroupsOfAWorkflowTest` measured it
against a real MongoDB: `["accounting", "sales"]` became `[]`, and so did `["accounting"]`. Users
and initiator came through. The changeset for user tasks does not have this check and is right.

The check is gone now, and 1008 turns the group ids into groups the same way it does the users.

#### Why the exception is safe

- The changeset library stores no hash of the code of a changeset. It does not notice the change.
- A database which ran 1008 has its record and never runs it again. Its state stays as it is.
- A database which has not run 1008 yet, one which still comes from 0.0.3, runs the fixed code and
  keeps its groups.

The rule is still needed where a changeset stores something that later code cannot reach, like the
rollback commands of story 1513.

#### What it costs

- Groups which 1008 already emptied cannot be brought back. The database no longer holds them. This
  hits a database which went from 0.0.3 to any later release up to 0.4.3. A running workflow gets
  its groups back with its next report, since a report sets `accessibleToGroups`. An ended workflow
  stays without groups, and only users named in `accessibleToUsers` see it.
- Two databases which both ran 1008 may differ, depending on the release they ran it with. Only
  databases from 0.0.3 are affected.

### 69. The cookie which logs out carries the attributes of the login cookie

Decided on 2026-10-29, by story 1517.

`JwtSecurityContextRepository.clearCookie` builds its cookie with the same method as the login
cookie, with an empty value and a lifetime of zero. Both carry the same name, path, domain,
`Secure`, `HttpOnly` and `SameSite`.

#### Why

The method built its cookie by hand and left out `SameSite`. A browser drops a cookie only when
name, path and domain match, and a strict browser may refuse a cookie without `SameSite` next to one
with it. Then the login stays.

The fixed password `test` of the chain `guiHttpSecurity` stays as it is. Story 1517 looked at it
too, and the maintainer decided to keep it.

### 70. A list of user tasks has five modes, and a list without a mode shows the open entries

This decision replaces decision 58.

#### What was found

The GUI API had two names for one list. `OpenTasks` and `OpenTasksWithFollowUp` both showed every
open task, with or without a follow-up date. Somebody who builds a user interface sees two modes and
looks for the difference. There is none.

The lists also had different defaults. Without `mode`, `POST /usertask` showed all tasks and
`PUT /usertask` showed the open ones. `POST /workflow` showed all workflows and `PUT /workflow` the
active ones. So the update of a list could contradict its first page. And
`POST /workflow/{workflowId}/usertasks` only checked whether `mode` was `OpenTasks`. Every other
value gave all tasks of the workflow, `ClosedTasksOnly` and `OpenTasksWithoutFollowUp` included.

#### What the cockpit does now

`OpenTasks` is gone from `UserTaskRetrieveMode`. Five modes are left: `All`,
`OpenTasksWithFollowUp`, `OpenTasksWithoutFollowUp`, `OpenTaskOnlyFollowUp` and `ClosedTasksOnly`.
`OpenTasksWithFollowUp` and `OpenTasksWithoutFollowUp` are a pair which explains itself: with or
without the tasks which wait for their follow-up date.

A request which sends `OpenTasks` gets 400. The answer names the field and the modes there are. It
does not take `OpenTasks` as another name for a while. Before 1.0 the break is cheap, and a server
which renames the value quietly would keep a second name after all.

Without `mode` the cockpit shows:

- `OpenTasksWithFollowUp` for every list of user tasks: `POST /usertask`, `PUT /usertask`, the
  suggestions of a search field, and `POST /workflow/{workflowId}/usertasks`.
- `Active` for every list of workflows: `POST /workflow`, `PUT /workflow` and the suggestions.

So the first page and its update show the same list. `POST /workflow/{workflowId}/usertasks` reads
the whole mode, the same way as `POST /usertask`.

The dev-shell simulator and every dev shell take `All` without `mode`, for tasks and for workflows.
That is different from the cockpit on purpose. The simulator only fills the list a developer picks a
task from in the dev shell, and its data comes from the developer's own test runs, so it is small.
A dev shell keeps its switch "all, only open, only ended", and the switch starts on `All`.

Note (2026-11-05): Since decision 79 the list of workflows without `mode` is called `InProgress`. It
is the same list as `Active`. This decision stays as it is: `Active` and `Inactive` are deprecated
names which go with the next major version, not a second name kept for good.

### 71. An ended user task refuses every change but the read marker

#### What was found

Only the follow-up date checked whether a user task had ended, and answered 409. Claiming, giving
back, assigning, unassigning and marking as read took an ended task the user could see and answered
200. The list forms did the same without a word. The OpenAPI file promised a 404 for the list forms
which the code never sent.

#### What the cockpit does now

An ended task is documentation. It shows with which input it was completed. So these actions refuse
an ended task with 409 and write nothing:

- claiming and giving back (`PATCH /usertask/{id}/claim`, with and without `unclaim=true`),
- assigning and unassigning (`PATCH /usertask/{id}/assign`, with and without `unassign=true`),
- setting the follow-up date, as before.

Giving back is refused as well. The assignee of an ended task is the person who completed it, and
that stays as it was. The write of a give back also checks that the task has not ended, so a task
which ends between the read and the write is not changed either.

One rule in `UserTaskService` decides this for every action, so the actions cannot drift apart.

The order of the answers is the same as for the follow-up date. A task the user may not see, or one
which does not exist, gets 404. Only a task the user may see and which has ended gets 409.

Marking as read and as unread still work for an ended task, as one task, as a list, and when
`GET /usertask/{id}` is asked with `markAsRead=true`. "Read" only switches off the bold row in the
list. It changes nothing a user entered and nothing about who worked on the task. And an ended task
must stay readable, so opening it may not fail.

A list form is all or nothing. If one of the tasks the user may see has ended, the request changes
none of them and answers 409. Ids the user may not see are still left out without a word, because an
answer about them would tell that they exist. The other choice was to change the open tasks and name
the ended ones in the answer. That needs a body on endpoints which answer nothing today, so it is more
interface for little gain. The 404 of the list forms is gone from the OpenAPI file, because no code
sends it.

### 72. A count has an endpoint of its own, and indexes of the visibility carry it

#### What was found

A user interface shows a count next to every primary filter of a list and next to every part of the
switch "My tasks", "All tasks", "Cases" in its header. It asks for them again when it opens, when a
list opens, on an event of the update stream and when the user comes back to the tab. The only way to
count was a list request with `pageSize` 1. Such a request still sorts, by `dueDate` when it names no
`sort`, makes sure the index of that sort exists, counts, and then reads one row nobody looks at.
Five primary filters and three parts of the header are eight such requests for every refresh.

#### What the cockpit does now

`POST /usertask/count` and `POST /workflow/count` count. They exist on every base path of the list,
so the count of "My tasks" uses the base path of that list. They mix nothing: tasks are counted on
one endpoint and workflows on the other.

The body is a list of filters, between 1 and 20 of them. Each filter carries what its list takes:
`mode` and `searchQueries`, for workflows also `businessIds`, plus a `key` the client chooses. Which
primary filters a user interface shows is up to the user interface, so it names its own. The answer
has one entry per filter, `{ key, count }`, in the order of the request. So a client can read the
answer by position or by key, whichever it likes better. An array was chosen over an object with the
keys as field names, because an array keeps its order in every JSON library. A key used twice is
answered with 400, which names the position of the second one and not the key.

A filter without `mode` counts what its list shows without `mode`: `OpenTasksWithFollowUp` for tasks,
`Active` for workflows. `initialTimestamp` is a query parameter, the same as for the lists.

The count uses the conditions of its list: `UserTaskService.buildUserTasksCriteria` plus the
filters, or `WorkflowlistService.buildWorkflowlistCriteria` plus the filters. So the count and the
`page.totalElements` of the list cannot drift apart. It runs one `count` per filter, one after the
other, and nothing else: no sort, no sort index, no `find`. `page.totalElements` stays on the list.

#### Which index carries the count

The query of a list reads "assignee, or candidate user, or candidate group, or admitted, or addressed
to nobody, and not excluded", plus a condition on `endedAt` for the mode. Until now only `endedAt`
had an index. MongoDB can answer an "or" from indexes only if every part of it has one. So two new
changesets add one index per part, each followed by `endedAt`:

- user tasks, `tasklist` `V000002`, order 16: `assignee._id`, `candidateUsers._id`,
  `candidateGroups._id`, `admittedUsers._id` and `dangling`;
- workflows, `workflowlist` `V000002`, order 1015: `accessibleToUsers._id`, `accessibleToGroups._id`
  and `dangling`.

`CountingMeasurement` in `business-cockpit` measured this on MongoDB 8.2 (`ContainerImages.MONGODB`)
with 30,000 user tasks, 4,000 of them open, 30,000 workflows, 300 users and 30 groups. Some rows of
it, for the main list of one user:

|          mode           |          before: plan           |  keys / docs  | ms |      after: plan       | keys / docs | ms |
|-------------------------|---------------------------------|---------------|----|------------------------|-------------|----|
| `All`                   | `COLLSCAN`                      | 0 / 30,000    | 14 | `OR` of five `IXSCAN`  | 3339 / 3322 | 2  |
| `OpenTasksWithFollowUp` | `IXSCAN` on `endedAt`           | 4000 / 4000   | 4  | `OR` of five `IXSCAN`  | 456 / 904   | 1  |
| `ClosedTasksOnly`       | `IXSCAN` on `endedAt`, all keys | 30000 / 30000 | 21 | `OR` of five `IXSCAN`  | 3339 / 6208 | 3  |
| workflows, `Active`     | `IXSCAN` on `endedAt`           | 4001 / 8000   | 3  | `OR` of three `IXSCAN` | 4043 / 4041 | 2  |
| workflows, `Inactive`   | `IXSCAN` on `endedAt`, all keys | 30000 / 56000 | 20 | `OR` of three `IXSCAN` | 4043 / 4041 | 2  |

With the new indexes no count reads the whole collection, and the cost follows what the user sees,
not the size of the collection. Before, `All` read every document, and `ClosedTasksOnly` read every
key of `endedAt`, which grows with every task that ends.

A count of tasks without `initialTimestamp` asks only for the tasks which have not ended, and MongoDB
then narrows down with `endedAt` inside each index: 456 keys above. With `initialTimestamp` the query
has one "or" more ("not ended, or ended after the timestamp"), and MongoDB reads the index entries of
every task the user may see: 3339 keys, still 3 to 4 ms. So the endpoint does not put in "now" when
the client sends no timestamp, unlike the list. The number is the same, because no task ends in the
future.

`$facet` was not measured. One `count` per filter takes 1 to 4 ms here, and the parts of a `$facet`
use no index, so it could not beat that.

### 73. The end of a task and of a case is a stored reason, and the old rule lives only in a changeset

A user task and a case store why they ended, in `endReason`: `COMPLETED` or `CANCELLED`, and
nothing while they are open. The GUI API shows it with the shared schema `EndReason`. A workflow
module already reports a completion and a cancellation as two different reports, in version 1,
in version 1.1 and over Kafka. The cockpit used to keep the difference for a user task only, for
the notification poller, and it dropped it for a case.

The field is filled by the report of the end and by nothing else. A change never touches it, and a
late creation keeps it the way it keeps `endedAt`. The task and the case have one enum each,
`UserTaskEndReason` and `WorkflowEndReason`, because `tasklist` and `workflowlist` share no types.

#### Why a field and not a rule

The difference could also be read from the other fields: an ended entry with a `comment` counts as
cancelled. That rule is not reliable. In version 1.1 a completion and every change can carry a
`comment` too, and the mapper stores it for both ends. A completed case with a comment would show
as cancelled. A field set by the report of the end has no such gap.

#### Where the old rule still counts

Entries which ended before the field existed have no reason. Two changesets give them one, and
this is the only place where the rule still lives:

- user tasks, `tasklist` `V000003`, order 17. Tasks have had `endReason` since 0.4.0, so only
  tasks which ended before are concerned. A task which has a reason keeps it.
- workflows, `workflowlist` `V000003`, order 1016.

The rule: an entry with `endedAt` and without `endReason` is `CANCELLED` if its `comment` has at
least one character which is not a space, and `COMPLETED` otherwise. A comment of spaces counts as
empty. The changesets leave `updatedAt` alone. The notification poller reads the tasks changed
since its last run by `updatedAt`, so an old task does not look like a task which has just ended,
and nobody gets a notification for it.

#### What the old code base shows

The rule is the one trace the old code left. Every release from 0.0.3 to 0.4.3 stored a
cancellation the same way: `cancelWorkflow` and `cancelUserTask` set `endedAt` and wrote the reason
of the cancellation into `comment`, in
`container/src/main/java/io/vanillabp/cockpit/workflowlist/WorkflowlistService.java` and
`.../tasklist/UserTaskService.java`. A completion set `endedAt` only. From 0.4.0 the task
additionally got `endReason`. So a cancelled entry has a comment if the workflow module sent a
reason. A completed one has a comment only if an earlier report or, over Kafka in version 1.1, the
completion itself carried one.

No user interface ever told the two apart. The React user interface of those releases
(`ui/bc-ui`, `container/src/main/webapp`) and the Angular user interface mark an entry as ended by
`endedAt` alone, and neither reads `comment` or `endReason`.

So the rule can be wrong in two ways: a cancellation without a reason becomes `COMPLETED`, and a
completion with a comment becomes `CANCELLED`. Nothing in the stored data tells those cases apart.
Whoever knows better corrects the data by hand after the first start, as `UPGRADE.md` says.

### 74. The settings of a user live at the cockpit, one key at a time

A user interface keeps settings for the user: the filter picked last, the columns and the order of
a list, the language, a "don't ask again". They live in the field `customSettings` of the user's
document in the collection `users`, and never in the browser. The user interface reads and writes
them through the cockpit's own GUI API:

- `GET /gui/api/v1/app/current-user/settings/{key}` reads one setting. It answers 404 if there is
  none.
- `PUT` on the same path writes one. The body is the value.
- `DELETE` on the same path removes one. Removing a setting which is not there answers 204 as
  well.

#### Why at the cockpit

A setting in the browser stays in that browser. The user who opens the cockpit on a second
computer starts again from nothing. In the user's document, a setting follows the user everywhere.

The paths are in the cockpit's own OpenAPI file, `business-cockpit/src/main/resources/api/gui/v1.yaml`,
under the tag `userSettings`. They are not in `apis/official-gui-api`. That file holds what the
dev-shell simulator plays to fake a cockpit, and the simulator knows no user signed in and no
settings. A user interface in the dev shell keeps its settings in memory.

#### A value is any JSON

`customSettings` is a `Map<String, Object>`. A value is a number, a text, a boolean, an object or a
list. A list of columns is a list, so the user interface does not have to pack it into a text. The
cockpit does not look into the value.

`PUT` with `null`, or without a body, answers 400. `DELETE` removes a setting. A stored `null` would
be a third state next to "set" and "not there", and the user interface would have to tell the two
apart.

#### One key at a time

Each write is one atomic update of `customSettings.<key>`: `$set` for `PUT`, `$unset` for `DELETE`.
It creates the document if the user has none yet. Reading the whole document, changing it and
saving it again would let two tabs overwrite each other, and the notification configuration with
them.

The update also raises `version`, the way a note does it. A save of the whole document which read
it before a setting was written then fails the version check, so it cannot wipe out the new
setting. The notification configuration and the recipient configuration are written by an update of
their own field as well.

#### Which keys

A key becomes the name of a field in MongoDB. MongoDB reads a dot as a step into a nested document
and a leading `$` as an operator. So a key holds letters, digits, `-`, `_` and `:`, at most 200 of
them. Anything else answers 400.

An object inside a value has the same problem. MongoDB stores a key with a dot when it comes in by
an update. But Spring Data refuses such a key when it writes a map, unless
`business-cockpit.mongodb.map-key-dot-replacement` is set (decision 44). One such key in a setting
would break every later save of the user's whole document. A key with a dot or a leading `$`
anywhere inside the value answers 400 as well.

#### Which limits

The cockpit has no limit of its own. All settings of a user share one document with the
notification configuration, and MongoDB takes 16 MB per document. A write which would make the
document larger answers 413 with a text which names the limit.

#### What other tabs see

Nothing at once. A second open tab reads the setting again the next time it starts or asks for it.
The update stream has no event for settings. Settings change rarely, and an event
would make the stream larger for little gain.

#### Addendum: the reason for the key rule moved

The rule about keys inside a value still holds, but the reason given above is gone: no code saves
the whole notification configuration any more. Decision 77 gives the reason the rule is kept.

### 75. A note belongs to the cockpit, is one text per entry, and everybody who sees the entry may change it

A user task and a case each carry one note, the field `note`: a text the users keep about the
entry, for what is not in the business data. "Customer calls back on Monday" is the kind of thing
it holds. It is one text, not a list. Whoever writes it overwrites what was there. Who changed it
and when is a question for a history of changes, which would be a collection of its own and is not
part of this.

#### Where it lives and whom it belongs to

The note is a field of the document, next to the business data, so a list shows it without a
second request. The note belongs to the cockpit. No report of a workflow module carries it, and
every mapper of the BPMS API leaves it out. A late creation, which replaces the stored document,
copies it from the stored one, the same way as `readBy`.

A report is stored by reading the document, laying the report onto it and saving it whole. A note
written the same way would get lost when a report arrives in between. So the note is written by an
update of its own, which sets or removes `note` and raises `version` (`NotesOfTheCockpit`). A report
which read the document before then fails the version check, and the workflow module sends it again
later. The update also sets `updatedAt` and `updatedBy`, so the change stream reports it, and the
other tabs load the entry again.

#### Who may change it

Everybody who sees the entry may set, change and clear its note. There is nobody who owns it. An
entry the user may not see answers 404, as everywhere in the GUI API.

An ended entry is documentation, like an ended task in decision 71. Its note can still be read, and
writing it answers 409. For a case the same rule is new: `WorkflowAlreadyEndedException` is the
counterpart of `UserTaskAlreadyCompletedException`. The update itself also requires that the entry
has not ended, so an end which arrives between the check and the write does not let the note
through. The form for several entries changes none of them if one of them has ended, as the other
forms for several tasks do.

#### The full-text search

A filter without a path searched the words the workflow module reported, `detailsFulltextSearch`.
It now asks for those words or the note (`SearchCriteriaHelper`). The query is still a regular
expression, as before. The suggestions of KWIC (keyword in context) still come from the reported
words only.

MongoDB answers an "or" from indexes only if every part has one. The cases have had an index on
`detailsFulltextSearch` since changeset 1004, so a new changeset, `workflowlist` `V000003`, order
1017, adds one on `note`. The user tasks have no index on the reported words, so their note gets
none either.

A later change of how the cockpit searches in MongoDB, an anchored prefix search on a normalised
field for example, has to treat the note like the reported words: either both go into the field
it searches, or the "or" stays.

### 76. The library brings no login, and the module `container` is the reference for one

The library `business-cockpit` protects neither the GUI API nor the BPMS API. It has no security
chain, no users and no bean `userDetailsProvider`. The module `container` has all of them:
`GuiSecurityConfiguration` with the chain `guiHttpSecurity`, its users and `userDetailsProvider`,
and `BpmsApiSecurityConfiguration` with the chain `bpmsApiHttpSecurity` and its user. Bean names
and orders stayed the same, so the runnable jar behaves as before. Two values without a sensible
default for every cockpit moved as well, see the section near the end.

#### Why

A login belongs to the example. The library brought HTTP basic with the password `test` for
every user. Every application built on the library had that login, and nothing told it so. Which
login fits is the application's choice: basic, an identity provider, or something else. The
library cannot know, so it does not guess.

#### What the library does without a chain

It starts, and it does not add a chain of its own. A chain which answers 401 to everything was
considered and rejected. It would be a second login nobody asked for.

- Without any chain in the application, Spring Boot adds its default chain. It asks for a login on
  every path, with a password it generates. So an application which forgot its chains stays closed.
  `AnApplicationWithoutChainsTest` shows it.
- `StartupConfigurationCheck` warns on every start about each of the two bean names it does not
  find, and names the wiki page `Security`. For `bpmsApiHttpSecurity` it lists the missing
  `bpms-api.*` values, because `container` builds its chain from them.
- Without `userDetailsProvider` the start stops with a failure report which shows the bean. The
  start would fail anyway, but with a message about a parameter of a library bean.

#### What stays in the library

|                                                                           What                                                                            |                                                Why it stays                                                |
|-----------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------|
| The open paths `app/info`, `app/current-user`, `/assets/**`, `/static/**`, `/wm/**` and the matcher `updates`, as constants of `WebSecurityConfiguration` | Every chain needs them. The chain decides to open them.                                                    |
| `jwtMapper` and `jwtSecurityContextRepository`                                                                                                            | The JWT cookie is how the library knows a user. Every chain stores its login there.                        |
| `BpmsApiAuthority.BPMS_API_AUTHORITY` on the BPMS API controllers                                                                                         | It says who may report. How a caller gets it is the chain's business.                                      |
| `bpms-api.realm-name`, `bpms-api.username`, `bpms-api.password` in `BpmsApiProperties`                                                                    | They share the prefix with the Kafka keys, and no key changes. The library reads none of them for a login. |
| `BpmsApiIsConfigured`, `BpmsApiIsNotConfigured`                                                                                                           | `container` puts them on its chain. Another application can do the same.                                   |
| `@EnableWebSecurity`, method security, `@Async`, `@Scheduled`, the login upsert, e-mail notification, the timings of the update streams and pollers       | They are functions of the cockpit, with values for running it, not values of an example.                   |

#### Two values without a default

Two more values leave the library. The library has no value for them, and `container` sets them in
its `application.yaml`.

- `application.spa-default-file` was `classpath:/static/index.html`. Without a value every path
  which no API knows gets 404, and the startup check warns on every start. The start does not
  stop: an application without a user interface of its own wants exactly the 404.
- `business-cockpit.default-locale` was German, and `container` sets English now. Only the e-mail
  notification reads it, for a user who has no locale of their own. Without a value it takes
  `Locale.ROOT`, so the template without a language in its name is used. FreeMarker would otherwise
  take the locale of the machine, and the same mail would read differently on another server. The
  start does not stop, because nothing fails without the value. The startup check warns while
  e-mail notifications are switched on.

#### The passwords

Every person logs in with `test`, in `container` and in the dev-shell simulator. Before, the
simulator used `Secure_123`. The technical user of the BPMS API stays at `123` in the profile
`local`, because no person logs in with it. Decision 69 already keeps the fixed password `test`.

**Addendum:** `/wm/**` is no longer an open path. It needs the login of the cockpit and
answers 401 without one, see decision 132.

### 77. A change of the GUI API is never lost to a report or to another write at the same time

The cockpit writes a user task, a case and a user's document from two sides. A report of a
workflow module reads the document, lays the report onto it and saves it whole. The GUI API
changes the same document for a user. Neither side may lose what the other one wrote, and the user
gets no error for a change nobody else made.

#### A change which is one update

Giving a task back, writing a note and marking a task as read or unread are one atomic update each.
The update raises `version` itself (`inc("version", 1)`). A report which read the document before
the update then fails the version check, and the workflow module sends it again later.
`MongoTemplate` raises the version of an update it is given with the entity class as well. The
update says it anyway, so it stays raised however the update is sent.

#### A change which reads the task and saves it whole

Taking a task, adding or removing a candidate and setting a follow-up date read the task, change it
and save it whole. The save raises `version` by itself. A report stored between the read and the
save makes the save fail the version check. The change is then read and made again, up to two more
times (`OptimisticLockingUtils`). Before, the user got an error 500.

#### The user's document

The notification configuration and the recipient configuration of a medium are written the way
the settings are: one atomic update of their own field, `notificationConfiguration` and
`recipientConfigurations.<medium>`, which raises `version` and creates the document if the user has
none yet (`UserDocumentWrites`). Before, both read the whole document and saved it, and a setting
written in between made the save answer 500. No code saves a user's document whole any more.

#### The rule about keys inside a setting

A setting may hold no key with a dot or a leading `$` anywhere inside its value. The reason was the
whole save of the notification configuration, which Spring Data refuses for a map key with a dot.
That save is gone. Measured against MongoDB: a setting with such a key is stored and read back
through the update, and the notification configuration and the recipient configuration are written
next to it.

The rule stays. One such key would make any later save of a whole user document fail for that
user, and such a save is easy to add again without noticing. A rule which costs an application
some freedom in naming its keys is cheaper than a user whose settings can no longer be saved.

**Addendum:** decision 102 moves marking a task as read or unread from the changes which read the
task and save it whole to the changes which are one update.

### 78. A suspended user task or case stays in every list, and the cockpit orders the reports of a suspension by their time

This decision replaces the part of decision 42 about the two operations `suspended` and
`activated`. The rest of decision 42 stays: `RestTransport` still gives up a report answered with
501.

A BPMS can now suspend a process instance on all the engines the cockpit supports, and users want
to see that in the cockpit.

#### What was found

The BPMS API of version 1 and 1.1 had `usertask/{userTaskId}/suspended` and
`usertask/{userTaskId}/activated`, and Kafka had the messages `userTaskSuspended` (4) and
`userTaskActivated` (5). The cockpit answered both with 501 and threw on Kafka. There was nothing
for a workflow.

A BPMS suspends a process instance, never a single task. Every task of the instance is suspended
with it. A called process instance is not suspended together with its caller. Camunda 8 tells no
client about a suspension, so its adapter has to find it out by asking. Camunda 7 and its forks
write a history event for it.

#### What the cockpit does now

Both operations answer 200 in both versions, and Kafka handles messages 4 and 5. Version 1.1 adds
`workflow/{workflowId}/suspended` and `workflow/{workflowId}/activated` with a
`WorkflowLifecycleEvent`, and Kafka adds `workflowSuspended` (18) and `workflowActivated` (19). Each
report carries an id, the id of the record, a timestamp, and optionally an initiator, a source and a
comment. The initiator of these reports is the person who suspended or activated the instance.
Version 1 gets nothing for workflows.

A suspended record stays in every list. A user who saw the entry before would take an entry which
is suddenly gone for an error. The GUI API carries `suspendedAt` on `UserTask` and on `Workflow`,
the moment of the suspension. It is there while the record is suspended and missing otherwise.
Both also carry `suspendedBy`, the person who suspended or activated the instance the last time, or
nothing where the BPMS does not say. `suspendedBy` is the `initiator` of the last suspension or
activation the cockpit applied. A list can be sorted and filtered by it like by any other field. There
is no list mode of its own.

The reports overtake each other like all reports (decision 18). So the cockpit orders them by the
timestamp of their event:

- A suspension sets `suspendedAt` and `suspendedBy` (its `initiator`). A record which is suspended already keeps the
  moment and the person of its first suspension, so a repeat from a second node of the application
  writes nothing.
- An activation removes `suspendedAt` and sets `suspendedBy` to its `initiator`, the person who
  activated.
- The record keeps `suspensionChangedAt`, the moment of the last report which changed the
  suspension. A suspension or an activation which is older changes nothing.
- No other report touches the suspension: not a creation, not a change, not a change the
  application reports through `BusinessCockpitService.aggregateChanged`, not an end. See
  the section "Only the two reports change the state" below.
- Neither report changes `latestEventAt`, so they never make a change look old.

A report about a record the cockpit does not hold is answered with 200, logged and dropped. It says
nothing besides the moment, so it cannot create the record. The creation brings the record, and the
next report about the suspension marks it.

The cockpit's own actions on a suspended task stay allowed: claiming, assigning, the note, the
follow-up date, the read marker. They change cockpit data and ask no BPMS. Notifications go out as
before. The form of a task belongs to the workflow module. The cockpit cannot make it read only by
itself, so it hands `suspendedAt` to the user interface, and the BPMS refuses to complete a task of
a suspended instance.

In `extensions-commons`, `UserTaskEventKind` and `WorkflowEventKind` have `SUSPENDED` and
`ACTIVATED`. A BPMS half reports them with `publishUserTaskSuspension` and
`publishWorkflowSuspension`, which take the person. Such a report is built from the identifiers and
the person alone. Neither the BPMS half nor a details provider is asked. Both transports send it.
`PrefilledUserTaskDetails` and `PrefilledWorkflowDetails` offer `getSuspendedAt()` and
`getSuspendedBy()` to read, filled by the BPMS half where it knows them. A details provider has no
way to change them, and the cockpit would not read them from its reports anyway.

No changeset: a missing field means "not suspended".

#### Why the order is the cockpit's job

The outbox key of a report names the kind of event, so a waiting suspension and a waiting
activation of one task are two entries and do not replace each other. But two suspensions with an
activation between them do collapse into one entry, and the outbox dispatches its entries in no
order. Only the timestamps can say which report is the younger one.

#### Only the two reports change the state

A change the application reports through `BusinessCockpitService.aggregateChanged` does not remove
the mark of a suspension. Only the BPMS's reports of a suspension and an activation set or clear
the state. A user task is
opened by a running process instance and completed at a running process instance. Every report in
between, and the creation and the end, leaves the state as it is. So neither a younger change nor
an end removes the mark, and an activation the workflow module never reported is not made up by the
cockpit. The adapters have to report every activation.

An entry whose process instance was cancelled while it was suspended keeps `suspendedAt` after its
end. `endedAt` says first whether the entry is over.

Because only these two reports change the state, no change report needs a field which says who
started it. Instead the two reports name the person, and the record shows it as `suspendedBy`,
nullable, because not every BPMS says who it was. Camunda 7 and its forks know the signed-in user
of the command, and Camunda 8.10 has it in its audit log for authenticated requests only. The field
is in the GUI API anyway, because its surface cannot change after the release.

The reports carry no field of their own for the person. They
already have `initiator`, "the user who triggered the event", and that is the person. So
`suspendedBy` is the `initiator` of the last suspension or activation the cockpit applied. This
holds for version 1 of the REST API as well.

### 79. A list of workflows has the modes `InProgress` and `Done`, and keeps `Active` and `Inactive` only as deprecated names

This decision adds to decision 70, which stays in force. Decision 70 names `Active` as the mode a
list of workflows gets without `mode`. That list is now called `InProgress`. It is the same list.

Decided on 2026-11-05 by the maintainer.

#### What was found

`WorkflowRetrieveMode` had `All`, `Active` and `Inactive`. `Active` meant "has not ended", so a
suspended workflow was in it. Since the cockpit knows "suspend" and "activate", a reader takes
`Active` for "not suspended" and `Inactive` for "suspended". Both are wrong.

#### What the cockpit does now

`WorkflowRetrieveMode` has `All`, `InProgress` and `Done`. `InProgress` shows the workflows which
have not ended, suspended ones included. `Done` shows the ended ones. Without `mode` a list gets
`InProgress`.

`Active` and `Inactive` stay in the OpenAPI file, marked as deprecated. `Active` gives the same list
as `InProgress`, and `Inactive` the same as `Done`. They go with the next major version at the
earliest. The cockpit and the dev-shell simulator map them onto the new names, so nothing behind the
API knows them. `WorkflowlistService.RetrieveItemsMode` has only `All`, `InProgress` and `Done`.

#### Why this does not go against decision 70

Decision 70 removed `OpenTasks` without keeping it as a second name, because a server which renames
a value quietly keeps two names for good. `Active` and `Inactive` are not kept for good. They are
deprecated, the description of the schema says which name replaces them, and they go with the next
major version. Until then every user interface which sends them today keeps working while it moves
to the new names. `UPGRADE.md` says what a user interface and a Java caller have to change.

#### Where this is relied on

- `apis/official-gui-api/openapi/v1.yaml`, the schema `WorkflowRetrieveMode` and
  `WorkflowCountFilter`
- `business-cockpit/src/main/java/io/vanillabp/cockpit/workflowlist/api/v1/GuiApiMapper.java`
- `business-cockpit/src/main/java/io/vanillabp/cockpit/workflowlist/WorkflowlistService.java`
- `development/dev-shell-simulator/src/main/java/io/vanillabp/cockpit/devshell/simulator/businesscockpit/OfficialApiMapper.java`
- `container/src/test/java/io/vanillabp/cockpit/itest/WhatAListShowsForItsModeTest.java`
- `development/dev-shell-simulator/src/test/java/io/vanillabp/cockpit/devshell/simulator/businesscockpit/TheSimulatorReadsTheOldNamesOfTheWorkflowModesTest.java`
- `UPGRADE.md`, the section about `InProgress` and `Done`

### 80. A list of user tasks without a timestamp asks for the open tasks, as the count does

This entry adds to decision 72. Decision 72 says that the count puts in no "now" when the client
sends no `initialTimestamp`, "unlike the list". Now the list does the same. Whoever merges this
entry adds a note to decision 72 which points here, the way decision 70 carries a note about
decision 79, and leaves the rest of decision 72 as it is.

Decided on 2026-11-07 for story 1533, on the default of its prompt.

#### What was found

Without `initialTimestamp`, `POST /usertask` and `PUT /usertask` put in "now". The query then reads
"not ended, or ended after now", and MongoDB reads the index entries of every task the user may see,
the ended ones included. The count asks for "not ended" only and lets MongoDB narrow down with
`endedAt` inside each index of the visibility.

`CountingMeasurement` measured the first page of the list as well, on 2026-11-07, MongoDB 8.2, with
the data of decision 72 and the indexes of the visibility. For the main list of one user, mode
`OpenTasksWithFollowUp`, page size 10:

|      query of the list      |        without a timestamp         |      with a timestamp      |
|-----------------------------|------------------------------------|----------------------------|
| count, keys / docs examined | 456 / 904                          | 3339 / 6649                |
| find, keys / docs examined  | 456 / 904                          | 948 / 948                  |
| find, plan                  | `OR` of five `IXSCAN`, then `SORT` | `IXSCAN` of the sort index |

A list runs both, so a first page read 912 keys instead of 4287. Time was 1 ms against 3 to 4 ms.
The other open modes looked the same. `All` puts no condition of the timestamp into the query, so
it did not change. Neither did `ClosedTasksOnly` in this measurement. It now takes the tasks which
ended before the timestamp, which is one condition and no "or".

#### The decision

`POST /usertask` and `PUT /usertask` pass a missing `initialTimestamp` on to the service as missing.
The service then asks for the tasks which have not ended, for the open modes, and for every ended
task, for `ClosedTasksOnly`. The answer still carries the time of the server in `serverTimestamp`,
as before. A client which sends it back with the next page or the update gets the same tasks.

The one difference is a task which ends in the instant between taking the time and reading the
tasks. The first page leaves it out, and a request with the timestamp shows it as open. That window
is a few milliseconds, and the count has the same window since decision 72.

#### Where it lives

- `AbstractUserTaskListGuiApiController.getUserTasks` and `getUserTasksUpdate`, which pass the
  timestamp on unchanged and answer with "now".
- `UserTaskService.buildUserTasksCriteria`, which reads a missing timestamp.
- `AListWithoutATimestampTest`, which holds the controller to it.
- `WhatAListShowsForItsModeTest#theUpdateWithTheTimestampOfTheFirstPageKeepsATaskWhichEndedInBetween`,
  which holds the first page and its update together.
- `CountingMeasurement`, which measures the plans of the count and of the first page.

### 81. The names released changesets read are held by a test

#### The decision

A released changeset reads some names which are declared outside of it. They keep the values the
changesets were released with. A comment where each name is declared says so, and
`NamesTheReleasedChangesetsReadTest` writes the values down as text and fails when one changes. The
changesets themselves stay as they are.

#### Why

The code of a released changeset uses constants and classes from the rest of the cockpit. Renaming
one of them changes what the changeset does on a new database, and not a line of the changeset
changes. Nothing noticed that before.

Writing the values into the changesets as literals would have frozen them in place. That would have
been a change to released changesets, and those are not changed.

#### Where it applies

- `UserTask.COLLECTION_NAME`, `Workflow.COLLECTION_NAME`, `WorkflowModule.COLLECTION_NAME`,
  `NotificationOutboxEntry.COLLECTION_NAME`, `User.COLLECTION_NAME`
- `SortIndexes.INDEX_PREFIX`, `UserTaskService.INDEX_CUSTOM_SORT_PREFIX`,
  `WorkflowlistService.INDEX_CUSTOM_SORT_PREFIX`
- `UserTaskEndReason` and `WorkflowEndReason`, the names `COMPLETED` and `CANCELLED`
- `UserTask`: its collection and the fields of `readBy`, `dangling` and `assignee`, because changesets
  update by this class
- `Workflow`: its collection and the field `workflowId`, for the same reason
- `PersonAndGroupMapper.toModelPerson(String)` and `toModelGroup(String)`, which the changesets for
  old records call. The test cannot hold what an application's mapper answers, so only the comment
  does.
- `AGENTS.md`, section "A released changeset never changes"

The new changesets which correct the stored rollbacks of the first changesets write every name out
as text, so they read nothing from outside.

### 82. The chain check reads every snapshot from Maven Central, and needs no token for it

This entry replaces one part of decision 35: where the check reads the published snapshots. The
rest of decision 35 stays as it is.

#### What was found

Decision 35 says that the chain check reads everything from the GitHub API, Maven Central and
GitHub Packages. GitHub Packages was there for one library only, `phactum/mongodb-changesets`. Its
snapshots were published to the GitHub Packages registry of its repository. That registry asks for
a login even for a public package. So the nightly workflow needed a token with the scope
`read:packages`, and without it question 4 was answered for the library from its publish runs
alone.

The library now publishes its snapshots to the snapshot repository of Maven Central, like the
VanillaBP repositories. Reading them there needs no login.

#### The decision

`bin/check-the-chain.sh` reads the snapshot of every repository it watches from the snapshot
repository of Maven Central. That includes the MongoDB changeset library. Everything else comes from
the GitHub API, as before.

The check needs no token for the snapshots. The variables `PACKAGES_TOKEN` and `PACKAGES_USER` are
gone, and so is the case in question 4 which answered from the publish runs alone. A snapshot which
cannot be read counts as not answered, like every other question which could not be answered.

#### What it costs

Nothing which the check did before is lost. Central removes a snapshot about 90 days after it was
published. So a repository which has not published for that long has no snapshot to read, and
question 4 is not answered for it. The report is then not green, which is right: such a repository
needs somebody to look at it.

### 83. What a workflow module shares with the cockpit is the module `support`, and nothing else - the SPI and `UserDetailsImpl` added by decision 84

#### What was found

`commons` held two kinds of classes. Some are tools of the cockpit server alone: the MongoDB
helpers for change streams, converters and update information, the Kafka settings, the MapStruct
qualifier and the exceptions with the handler which turns them into HTTP answers. Others are
needed by a workflow module behind the cockpit's proxy as well: the check of the cockpit's login
token, the user and the groups of a request, and a REST client for the API of a BPMS or of the
cockpit. A workflow module which needed only the second kind got the first kind, too, with Spring
Data MongoDB and two auto-configurations which bound the cockpit's MongoDB settings.

After 1.0 such a cut breaks every application which depends on it. So it is made before.

#### The decision

The module `commons` is gone, and there is no artifact under the old name which points at the new
ones.

The module `support`, artifact `io.vanillabp.businesscockpit:support`, packages below
`io.vanillabp.cockpit.support`, takes only what the cockpit and a workflow module both need or
can use: the packages `security` (the login token and the user context) and `rest`. Spring Web,
Spring Security and Spring's JWT classes are optional dependencies, and nothing in `support`
needs MongoDB or Kafka.

Everything else moves into the library module `business-cockpit`, below `io.vanillabp.cockpit`:
`exceptions`, `kafka`, `mapstruct`, `mongo`, and `DateTimeUtil`, which only the MongoDB converters
use. The bean which injected an SLF4J logger is gone, and the cockpit's classes use Lombok's
`@Slf4j`.

A class which turns up later is placed by the same rule: into `support` only when a workflow
module needs it or can use it as well.

`support` checks the login token through a small interface, `JwtKeySource`. Today its only
implementation uses the shared HMAC secret. A later switch to the public keys of an identity
provider adds an implementation and does not change the API of `support`.

#### Where the table had to give way

`BcUnauthorizedException` is in `support`, in `io.vanillabp.cockpit.support.security`, and not
next to the other exceptions. `UserContext` throws it, and `support` cannot see the library
module.

The two simulators stand in for a workflow module, so they depend on `support` and not on the
library module. They had used `NoMappingMethod` and `RestfulExceptionHandler`. The dev shell
simulator now carries its own copy of `NoMappingMethod`, and the simulator no longer registers the
exception handler. It throws none of the exceptions the handler knows.

#### What it costs

Every application changes imports, one line per package in `UPGRADE.md`. A workflow module which
used `RestfulExceptionHandler` or `NoMappingMethod` from `commons` no longer finds them in
`support`, and has to write its own or depend on the library module.

**Addendum:** decision 92 moves `support` into the artifact `business-cockpit-spring-boot-support`.

### 84. `support` brings the cockpit's SPI, so a workflow module compiles with `support` alone

This entry adds to decision 83.

#### What was found

A workflow module behind the cockpit needs two things to compile: the cockpit's SPI, with the
annotations and types for the details of user tasks and workflows, and the user of a request, which
is in `support`. It had to name both artifacts. For `UserDetails`, `support` had only the interface.
The one implementation, `UserDetailsImpl`, was in the library module `business-cockpit`, which
brings MongoDB and Kafka. A team which needed it in the cockpit and in a workflow module had to
build a shared library of its own. `support` exists so that nobody has to do that.

#### The decision

`support` depends on `io.vanillabp.businesscockpit:spi-for-java` in compile scope, and not as an
optional dependency. Through it, `support` brings the SPI of VanillaBP, `io.vanillabp:spi-for-java`.
With `support` as its only dependency, a workflow module compiles. To run, it needs the cockpit's
adapter for its BPMS. A workflow module takes the adapter in test scope for its tests, and the
application which runs the workflow module brings it.

`spi-for-java` never depends on `support`.

`UserDetailsImpl` moves to `support`, into `io.vanillabp.cockpit.support.security.usercontext`. The
cockpit and a workflow module both need an implementation of `UserDetails`, so the rule of decision
83 puts it there. No other class of `io.vanillabp.cockpit.users` moves, because a workflow module
does not need them.

The module `development/workflow-module-on-support-only` proves it in every build. It depends on
`support` and on nothing else, and it compiles a workflow service with the annotations of both SPIs
and a class of its own which implements `UserDetails`. It is neither installed nor published.

`WorkflowModuleGroupHierarchy` moved from `support` to `spi-for-java`, see decision 88.

#### What it costs

`support` is no longer free of the SPI. A change to `spi-for-java` is now a change to what `support`
brings, too. An application which names `spi-for-java` itself keeps working, and Maven picks one
version of it.

`UserDetailsImpl` has a new package, one line in `UPGRADE.md`.

#### Where it applies

- `support/pom.xml`, the dependency on `spi-for-java` and the description of the module
- `support/src/main/java/io/vanillabp/cockpit/support/security/usercontext/UserDetailsImpl.java`
- `development/workflow-module-on-support-only`, its `pom.xml`, its `README.md` and its classes
- `pom.xml`, the list of modules, where `spi-for-java` now comes before `support`
- `support/README.md`, `spi-for-java/README.md` and `README.md`, section "The modules"
- `UPGRADE.md`, section "`commons` is gone: `support` and the library module take its classes"
- `container`: `LocalUserDirectoryServiceImpl` and the test application `DerivedCockpitApplication`,
  which import `UserDetailsImpl` from its new package
- The wiki pages "Building a custom Business Cockpit" and "Connecting a workflow module"

**Addendum:** decision 92 moves `support` into the artifact `business-cockpit-spring-boot-support`.

### 85. A snapshot carries no sources, javadoc only where somebody builds against it, and waits when Central asks

#### What was found

The publish of `main` sends every snapshot to the snapshot repository of Maven Central in one go,
at the end of the reactor. Central answered some of those requests with `429 Too Many Requests`,
and the publish failed five times in a row. The monthly limit of the Central Portal counts releases
only, so this is a limit of requests per time. Starting the publish again by hand sends every file
again, which is the most expensive way to repeat it.

A snapshot sent more than it needed. The root POM attached a sources jar in every build, so every
module went out with one, and the simulator went out although nothing builds against it.

#### The decision

A snapshot carries no sources jar. The sources jar belongs to a release, where Maven Central asks
for it and where the line numbers of a stack trace have to match the code.

A snapshot carries a javadoc jar only for the modules which an application or an adapter builds
against. These modules set the property `skip.javadoc.jar` to false:

- `spi-for-java` and `support`, which a workflow module names
- `business-cockpit`, the library a custom cockpit is built from
- the four modules of the extension, `extensions-commons`, `extensions-commons-spring-boot`,
  `extensions-commons-quarkus` and `extensions-commons-quarkus-deployment`, which the five adapters
  build on
- the generated client `bpms-api-client`

Every other published module goes out as a snapshot with its jar and its POM only: `container` and
`dev-shell-simulator` (an application, read as a runnable jar), the generated servers
`bpms-api-server` and `official-gui-api-server`,
`bpms-protobuf-api`, and `extensions-commons-test-support`, which the adapters use in their tests
only.

A release still carries a sources jar and a javadoc jar for every module it publishes. The profile
`release` of `io.vanillabp:release-parent` binds both, and the profile `release` of the root POM
sets `skip.javadoc.jar` to false. A module which has no code to document, like
`test-coverage-report` and `development/workflow-module-on-support-only`, sets the property to true
itself, because the profile cannot overrule a value a module sets.

The javadoc check stays in every build and every module. It is the execution `check-javadoc` of
the parent, and it does not depend on the jar. So a javadoc error still fails the pull request, and
not only the release.

The modules `workflow-provider-api-client` and `workflow-provider-api-server` are gone. They held
no code, so they had no javadoc jar either, and Central refuses a release in which a jar has none.
The API itself, the OpenAPI file in `apis/workflow-provider-api`, stays.

What nothing builds against is not published. Before a module is taken off Maven Central, the five
adapter repositories and the blueprints are searched for its coordinates, and what anybody uses
stays published. Today that takes off `development/simulator` only. Its runnable jar is still
attached to every GitHub release.

A request which Central refuses with 429 or 503 is repeated on its own, after a pause, and the build
goes on. `.mvn/maven.config` sets this for the HTTP transport of Maven Resolver 1.9, which is the
one in Maven 3.9:

|                        property                         |   value   |                             what it means                             |
|---------------------------------------------------------|-----------|-----------------------------------------------------------------------|
| `aether.connector.http.retryHandler.count`              | `2`       | how often one request is repeated                                     |
| `aether.connector.http.retryHandler.interval`           | `15000`   | the pause before repeat n is n times this, in milliseconds            |
| `aether.connector.http.retryHandler.intervalMax`        | `2100000` | a longer pause, also one asked for by `Retry-After`, ends the repeats |
| `aether.connector.http.retryHandler.serviceUnavailable` | `429,503` | the answers which are repeated                                        |
| `aether.connector.basic.parallelPut`                    | `false`   | one upload after the other instead of five at once                    |

The resolver reads the header `Retry-After`, as seconds or as a date, and waits that long instead
of its own pause. Maven Central answers a GitHub runner with 429 and a `Retry-After` of about half
an hour. Its limit counts the requests of the runner's address, which other users share, and a
request during the block makes the block longer. So the resolver waits out the whole pause once,
up to 35 minutes, and repeats a request at most twice. A publish which runs into the block takes
half an hour longer instead of failing. The first values, eight repeats and at most two and then
ten minutes, never waited at all: the pause Central asked for was longer than the maximum, and the
resolver gives up at once in that case. Without a `Retry-After`, the pause before repeat n is n
times 15 seconds. Without the
file, the resolver repeats three times within 30 seconds. The file applies to every build, on a
laptop and in a pull request as well, and that is meant. Uploading one file after the other makes a
publish slower by seconds, and it sends Central one request at a time instead of five.

#### What it costs

A developer who opens a class of a snapshot in the IDE sees decompiled code and no sources. The
IDE still shows the javadoc of the modules listed above. A released version has both.

A pull request builds the javadoc jar of the modules listed above in every build, a few seconds
each.

A new module goes out as a snapshot without a javadoc jar until it sets the property. A module
which an application or an adapter builds against has to set it.

#### Where it applies

- `pom.xml`: the property `skip.javadoc.jar`, the execution `attach-javadocs` of
  `maven-javadoc-plugin` and the profile `release`. The binding of `maven-source-plugin` is gone.
- the property `skip.javadoc.jar` set to false in `spi-for-java/pom.xml`, `support/pom.xml`,
  `business-cockpit/pom.xml`, `extensions-commons/core/pom.xml`,
  `extensions-commons/spring-boot/pom.xml`, `extensions-commons/quarkus/runtime/pom.xml`,
  `extensions-commons/quarkus/deployment/pom.xml` and `apis/bpms-api/client/pom.xml`
- `pom.xml`, the list of modules, which no longer names `apis/workflow-provider-api/client` and
  `apis/workflow-provider-api/server`
- the property set to true in `test-coverage-report/pom.xml` and
  `development/workflow-module-on-support-only/pom.xml`
- `development/simulator/pom.xml`, `skip.central.release`, and `development/simulator/README.md`
- `.mvn/maven.config`
- `README.md`, the paragraph on what a snapshot of `main` carries

### 86. A derived cockpit imports `business-cockpit-bom`, which holds what the application needs and nothing of the build

#### What was found

A derived cockpit application had to copy the versions of the Spring Boot and Spring Cloud BOMs out
of the root `pom.xml` of this repository. It fell behind with every release of the cockpit. Worse,
the two Spring BOMs alone are not enough. Spring Cloud names OpenFeign 13.6.1 and OkHttp 4. With
them, the REST client of `support` compiles and then fails at runtime with
`NoClassDefFoundError: feign/codec/JsonDecoder`. The root `pom.xml` imports the BOMs of OpenFeign
and OkHttp before the Spring BOMs for this reason, and an application has to do the same.

#### The decision

The module `bom` publishes `io.vanillabp.businesscockpit:business-cockpit-bom`, with the same
version as the rest of this repository. An application imports it in its `dependencyManagement`
and names no other version of the cockpit or of Spring.

It is a BOM and not a parent, because an application often has a parent of its own already.

It holds:

- the BOMs of OpenFeign and OkHttp, before the Spring BOMs, because the first import of a
  coordinate wins
- `spring-boot-dependencies` and `spring-cloud-dependencies`
- `vanillabp-bom`, in the version the library imports
- `mongodb-changesets`, in the version the root `pom.xml` pins
- `business-cockpit` and `bpms-protobuf-api`, which the application names, and `support`,
  `spi-for-java`, `bpms-api-server` and `official-gui-api-server`, which the library brings with
  it. All of them with the version of the BOM.

It does not hold:

- what a workflow module uses: `bpms-api-client`, the `extensions-commons` modules and the test
  support. A workflow module gets the cockpit through the cockpit's adapter for its BPMS, which is
  released in a repository of its own, and it may run on Quarkus, where the Spring BOMs are wrong.
- the tools `container`, `simulator` and `dev-shell-simulator`. Nobody builds against them.
- JUnit, Lombok, MapStruct and the other versions only this repository's build needs. An application
  chooses its own.
- protobuf. Protobuf 4 generated code calls `RuntimeVersion.validateProtobufGencodeVersion()` in
  every static initializer, and the class fails to load when the runtime is older than the gencode.
  `bpms-protobuf-api` is older than the runtime Spring Boot names, so it needs no pin. The Camunda 8
  client brings gencode which can be newer than that runtime. That pin belongs to the Camunda 8
  cockpit adapter, whose README says per release line what an application pins.

#### Why the parent is the release parent

An import hands on the whole effective `dependencyManagement` of a BOM, the inherited part
included. With `business-cockpit-parent` as its parent, the BOM would pin JUnit, Lombok and
MapStruct in every application. `io.vanillabp:release-parent` has no `dependencyManagement`, so
the BOM inherits only how it is published. `vanillabp-bom` does the same.

#### What it costs

The versions of the root `pom.xml` are written a second time in `bom/pom.xml`. Renovate changes
both in one pull request. A change by hand has to change both.

The release workflow runs `versions:set` with `-DprocessAllModules=true`. Without it, the BOM keeps
its SNAPSHOT version, because its parent is not the root `pom.xml`, and the release stops at the
check for SNAPSHOTs.

#### Where this is relied on

- `bom/pom.xml`
- `bom/README.md`
- `pom.xml`, the list of modules
- `.github/workflows/release.yml`, the two steps which run `versions:set`
- `README.md`, the list of modules
- the skill `business-cockpit-creator`, `references/backend.md`, the section about the parent pom

**Addendum:** decision 92 moves `support` into the artifact `business-cockpit-spring-boot-support`.

**Addendum:** decision 131 takes the imports of `spring-boot-dependencies` and
`spring-cloud-dependencies` out of `business-cockpit-bom`. The application chooses the BOM of its
framework itself. What this entry says about the BOM, its parent and what it costs stays.

**Addendum:** neither the root `pom.xml` nor `business-cockpit-bom` imports the BOMs of OpenFeign
and OkHttp any more. The REST clients of `support` are no longer built with OpenFeign, so no module
of this repository uses it, and the reason for the import order above is gone. OkHttp is left only
in tests, as the stub server `mockwebserver3` and its certificates `okhttp-tls`. The root `pom.xml`
names their version in its `dependencyManagement`, the property `version.okhttp`, and the comment
there says why that version has to win over the one Spring Cloud manages. No artifact this
repository publishes brings OkHttp, so an application needs no import for it.

### 87. The login token carries no groups, the user directory gives them on every request and caches them

#### What was found

A login wrote the groups of the user into the claim `authorities` of the token, and a renewal copied
every claim of the old token into the new one. The cockpit read the groups from that claim. So a
group taken away in the directory stayed with the user until the login ended, by default after
seven days. Every cockpit which followed the templates was affected.

A login by OpenID Connect got no token at all. The mapper cast the principal to a Spring Security
`User`, and the principal of such a login is an `OidcUser`.

#### The decision

1. A token names the user in its subject and the time of the login in `auth_time`. It names no
   groups. The subject is `getName()` of the authentication of the login. For a login by user name
   and password that is the user name. For a login by OpenID Connect it is the claim Spring Security
   is configured to name the user by, `sub` by default. Every later request uses the same id.
2. `JwtAuthenticationTokenMapper` takes the `UserDirectoryService`. For every request it calls
   `getUser(subject)`. The groups are `getAuthorities()` of the answer, passed through the group
   hierarchy, plus the authority `USER_` and the id. The answer is kept in the
   `JwtAuthenticationToken`, so `JwtUserDetails` reads the name and the e-mail address from it and
   needs no directory of its own.
3. A user the directory does not know keeps the login, but has no groups, only the authority
   `USER_` and the id. The mapper warns about such a user once a minute at most, not on every
   request.
4. If the directory throws, the mapper logs an error and the request fails. Going on without
   groups would show the user less than it may see, and nobody would know why.
5. A token of an older version which still carries `authorities` stays valid, and the claim is
   not read. A renewal drops it. Nobody is logged out by the update.
6. The cockpit keeps no cache of its own. The directory caches the users, and the Javadoc of
   `UserDirectoryService#getUser` recommends it, because the method runs on every request. A group
   taken away is then gone on the next request, or once the cache of the directory expires.

#### What follows

- A cockpit or a workflow module which builds a `JwtAuthenticationTokenMapper` itself passes a
  `UserDirectoryService`. The constructors without one are gone.
- The directory has to know the user by the subject of the token.
- The dev-shell simulator offers its configured users as a `UserDirectoryService`, so its own
  mapper and the simulator find the groups.

### 88. The group hierarchy of a workflow module may come from a bean, and the bean's interface is part of the cockpit's SPI

#### What was found

Version 1 had the key `group-hierarchy-bean-name`. It named a bean which gave the hierarchy of a
workflow module, and some applications used it to change the hierarchy while they ran. One team
worked out its roles and rights that way in a test environment. It changed them in a simulator,
and copied the result into its configuration once it was done.

Version 2 refuses the key at startup, because "the hierarchy is configuration" (decision 14). So
an application which upgraded lost that way. The cockpit server already accepts a second
registration of a module and takes the hierarchy of the newest one.

The interface `WorkflowModuleGroupHierarchy` was in `support`, and nothing read it. The extension
cannot read it there either. `extensions-commons` depends on `spi-for-java` and not on `support`,
and `support` brings Spring and OpenFeign, which an extension on Quarkus must not get.

#### The decision

1. A workflow module takes its group hierarchy either from the key
   `vanillabp.workflow-modules.<id>.cockpit.group-hierarchy` or from a bean implementing
   `io.vanillabp.spi.cockpit.workflowmodules.WorkflowModuleGroupHierarchy`. Never from both.
2. The bean names its module through `getWorkflowModuleId()`, the way `WorkflowModuleDetailsProvider`
   does. A bean name which carries the module id was the other choice. It was not taken, because a
   name is easy to get wrong and nothing could tell that it is wrong.
3. The application ends at startup, with a message which says what to change, when
   - a bean answers for a workflow module the application does not have,
   - a bean answers for a module which reports nothing to the cockpit,
   - a module has a bean and the key `group-hierarchy` as well, and the message names both,
   - two beans answer for one module.
4. The extension asks the bean each time it sends the registration of the module, not when it plans
   it. A registration is sent once at startup and again for every
   `WorkflowModuleGroupHierarchyChangedEvent`, which the application publishes with the id of the
   module. On Spring Boot that is an application event, on Quarkus a CDI event. The event is a plain
   record, so the same class serves both platforms. An event for a module which reports nothing
   fails the publisher with a message naming the modules which do.
5. A change which comes before the startup registration needs nothing, because that registration
   is still to come and reads the hierarchy as it is then.
6. The extension keeps no copy of the hierarchy, so there is no cache to clear after a change. The
   workflow module resolves the groups of a request with its own `JwtAuthenticationTokenMapper` and
   group resolver, and the Javadoc of the interface tells it to ask the bean on every request.
7. The interface moves from `support` to `spi-for-java`, into the package
   `io.vanillabp.spi.cockpit.workflowmodules`, next to `WorkflowModuleDetailsProvider`. The event
   lives there as well. A workflow module which depends on `support` still gets both, because
   `support` brings `spi-for-java` (decision 84).
8. `group-hierarchy-bean-name` stays refused. The message now says that a bean of type
   `WorkflowModuleGroupHierarchy` does what the key did.
9. The registration is planned through `PhaseTwoOutbox#scheduleReplacingWhatIsStillWaiting`. A
   waiting registration has not read the hierarchy yet, so the new one takes its place and the
   module still registers once. A registration which a dispatch has taken may have read the old
   hierarchy already. The store never replaces it, so the new one is written beside it and a
   second registration follows. Plain `schedule` would drop the new one against the one on its
   way, and the change would never reach the cockpit.

#### What follows

- The interface changes its package and gains `getWorkflowModuleId()`. Nothing used it in version
  2 so far, and an application which used it in version 1 changes its import and adds the method.
- `CockpitServer` of `extensions-commons-test-support` has a new method `registrations()`, which
  lists every registration it received.
- `BusinessCockpitConfiguration.readAndValidate` has a second form which takes the beans. The form
  without them stays, and reads as if the application had none.

#### Where it applies

- `spi-for-java`: `WorkflowModuleGroupHierarchy` and `WorkflowModuleGroupHierarchyChangedEvent`
- `extensions-commons/core`: `BusinessCockpitConfiguration` (`readAndValidate`, `groupHierarchyOf`),
  `BusinessCockpitExtension` (`registerWorkflowModuleAgain`, `scheduleRegistration`),
  `ConfigurationKeyCheck`
- `extensions-commons/spring-boot`: `BusinessCockpitExtensionAutoConfiguration` and the description
  of `vanillabp.workflow-modules` in `additional-spring-configuration-metadata.json`
- `extensions-commons/quarkus/runtime`: `BusinessCockpitProducer`
- `UPGRADE.md`, `spi-for-java/README.md` and the wiki pages "Configuration" and "Migrating from
  version 1"

### 89. The suggestions of a search field are the 21 words found most often, the most frequent first

#### What was found

A search field asks `OPTIONS /usertask` or `OPTIONS /workflow` for suggestions (KWIC, "keyword in
context"). `KwicService` finds every word which contains the typed text, groups the words and
counts them. It then cut the list to 21 right after the `$group`, without a `$sort`. MongoDB gives
no order after a `$group`, so these were any 21 words, not the 21 most frequent. The service then
sorted them in Java with the rarest word first.

With 33 words to suggest, the most frequent word was missing from the answer, and the answer
started with a word found once.

#### The decision

1. After the `$group` comes a `$sort` on the count, the largest first, and then on the word itself,
   in ascending order. The order of the words is the binary order MongoDB uses without a
   collation, so an upper case letter comes before a lower case letter. The second key makes the
   answer the same every time when two words are found equally often.
2. Then comes `$limit 21`. The answer holds at most 21 words: a user interface shows 20 and takes a
   twenty-first word as the sign that there are more. No key sets the number.
3. The order of the database is the order of the answer. The service sorts nothing in Java.
4. Every row which matches is read. There is no limit on the rows before the `$group`, and
   `allowDiskUse` is not set. A limit on the rows would make the answer "the most frequent among
   the first rows found" again.

#### What it costs

The `$group` was there before and already read every matching row. A `$sort` directly followed by a
`$limit` keeps only the best 21 words in memory, so the sort adds almost nothing. The expensive
part is the `$match` and the `$regexFindAll` on every row it lets through.

Measured on MongoDB 8.2 with 50,000 user tasks, a common part of a word, and 21 of 429 different
words in the answer:

|           Who asks            | Rows read | Time before | Time after |
|-------------------------------|----------:|------------:|-----------:|
| A user with three groups      |     6,672 |       46 ms |      42 ms |
| Every user task, no condition |    43,292 |      282 ms |     260 ms |

The difference between before and after is noise. The conditions of the visibility use the
indexes `_visibility_*`, and "not ended" uses the index on `endedAt`. The condition on the text is a
regular expression without an anchor, so no index helps with it. A limit of 10,000 rows before the
`$group` brought the second case down to about 60 ms. That is not worth giving up the meaning of
"most frequent".

#### What follows

- A user interface shows the answer in the order it comes. It may still show a hint when there are
  21 words.
- If the search for suggestions ever gets too slow, the place to work on is the `$match` and the
  `$regexFindAll`, not the order.

### 90. The cockpit brings a user directory for Keycloak and for LDAP, switched on by a property, with no library nobody asked for

#### What was found

Every cockpit had to write its own `UserDirectoryService`. Most of them read Keycloak or LDAP, and
each one wrote the same code again. Since the login token carries no groups, see decision 87, that
code runs on every request. So each of them also had to get the cache right, and what to do with a
user the directory does not know, and with a directory which does not answer.

#### The decision

1. The library module `business-cockpit` has two directories, `KeycloakUserDirectoryService` and
   `LdapUserDirectoryService`. `business-cockpit.user-directory.type` chooses one of them,
   `keycloak` or `ldap`. Without the property the cockpit brings none, and nothing changes for an
   application with a directory of its own.
2. Nobody gets a library they did not ask for. The Keycloak directory talks to the admin REST API
   of Keycloak with Spring's `RestClient`, which the cockpit has anyway. It needs no Keycloak admin
   client, and so no RESTEasy and no second Jackson. The LDAP directory reads with Spring LDAP,
   which is an optional dependency. An application which chooses `ldap` adds it, and the startup
   check says so if it is missing.
3. The startup check reads every value of the chosen directory before the first bean is built. A
   value which is missing or cannot work stops the start, all of them in one message, each with a
   line to copy. A second `UserDirectoryService` next to the one the cockpit brings stops the start,
   and so does no directory at all.
4. Both directories keep the answer of `getUser` for `business-cockpit.user-directory.cache-duration`,
   five minutes by default. The answer that a user is unknown is kept as well, so an unknown user
   does not send every request to the directory. A failure is not kept. It goes on as
   `UserDirectoryFailedException`, so the request fails, as decision 87 wants it, and the message
   says what to check.
5. Only `getUser` gives the groups. `findUsers` and `getAllUsers` answer users without groups. They
   are for proposing a user, the cockpit reads only the id of each user in them, and a group per
   user would cost one more request to the directory for every user in the list. These lists are not
   cached.
6. A user who is disabled in Keycloak counts as unknown. It keeps its login but has no groups, and
   it is not proposed.
7. The id of a Keycloak user in the cockpit is its user name by default,
   `business-cockpit.user-directory.keycloak.user-id: username`. That is what a workflow module
   names in a BPMN model, and the claim a login by OpenID Connect is usually configured with. `id` chooses the
   internal id of Keycloak, which is the claim `sub`, for a login which keeps Spring Security's
   default.
8. The groups are the names of the groups. For Keycloak these are the names of the groups the user
   is a direct member of. For LDAP they are the value of `group-name-attribute`, `cn` by default, of
   every group below `group-search-base` which names the DN of the user in `group-member-attribute`,
   `member` by default. A group hierarchy is resolved by the cockpit, as before.

#### What follows

- The login and the directory have to agree on the id. For Keycloak, `user-id` has to match the
  claim the login names the user by.
- An LDAP search for users looks at the id, the e-mail address and the full name, `cn` by default.
  Some LDAP servers cannot search every attribute by a part of its value, LLDAP for example, and
  these three are the ones they all can.
- A Keycloak of a newer release accepts a token for its admin REST API only if the token names the
  API as its audience. The client of the directory needs the client scope `kc-admin-api` among its
  default client scopes. The message of a refused request says so.

**Addendum:** point 4 is replaced by decision 91.

### 91. Addendum to decision 90: the directories keep a user until the next night, and operations can empty the cache

This text replaces point 4 of decision 90. The rest of
decision 90 stays as it is.

#### What was found

Point 4 of decision 90 kept the answer of `getUser` for five minutes. So the cockpit asked Keycloak
or LDAP about every active user twelve times an hour, the whole day. The projects which built such a
directory themselves keep a user for 14 hours and empty the whole cache every night at 2 a.m. A
change of the groups then counts the next day at the latest, and nobody there has asked for more. A
locked account ends earlier anyway, because the login is not refreshed any more once the identity
provider refuses it. For the rare change which cannot wait, operations empty the cache by hand.

#### The decision

1. Both directories keep the answer of `getUser` for `business-cockpit.user-directory.cache-duration`,
   14 hours by default. The answer that a user is unknown is kept as well. A failure is not kept.
   This part of point 4 is unchanged, only the default.
2. Both directories forget every user they keep at the time
   `business-cockpit.user-directory.cache-clear-cron` names, a cron expression of Spring with six
   fields. The default is `0 0 2 * * *`, every night at 2 a.m. in the time zone of the server. `-`
   switches the clearing off, as it does for Spring's `@Scheduled`. The startup check stops the
   start on a value which is no cron expression, with a line to copy.
3. The actuator endpoint `userdirectorycache` forgets every user at once, on a `DELETE`. It is an
   actuator endpoint so that it lives on the management side of the application. It exists only if
   the application has Spring Boot Actuator and exposes the endpoint, and it is secured like every
   other actuator endpoint of the application. The cockpit does not bring Actuator along:
   `spring-boot-actuator-autoconfigure` is an optional dependency of the library module.

#### What follows

- A user who was unknown when the cockpit first asked stays unknown until the next night, unless
  operations empty the cache. A user is usually created before the first login, so this is rare.
- The two security chains of the cockpit do not cover `/actuator`. An application which exposes the
  endpoint protects it, with a management port of its own or with a security chain for
  `/actuator/**`. The wiki page Security says so.

### 92. `support` has one module per platform, and the Spring Boot one carries the exceptions of a user task

This entry changes the artifact which decisions 83, 84 and 86 name. What they say about the content
of `support` stays true.

#### What was found

A Quarkus version of `support` will follow. Its classes check a login and answer a request in the
way Quarkus does it, so it cannot be the same artifact as the Spring Boot one. With a single module
named `support`, the second one would have needed a new name next to it, and the old name would
have kept meaning Spring Boot.

Every workflow module with forms of its own also needs to say two things to the form: the task id
does not belong to the workflow, and the task is no longer open. The blueprints wrote the same two
exceptions and the same handler for that in each module.

#### The decision

`support` is a parent POM, artifact `support-parent`, with one module per platform below it. The
names follow `extensions-commons`, where the parent is `<directory>-parent` and a platform module
lives in a directory named after the platform. Today there is `support/spring-boot`, published as
`io.vanillabp.businesscockpit:business-cockpit-spring-boot-support`. A Quarkus module joins later as
`support/quarkus`. The Java packages stay `io.vanillabp.cockpit.support...`, so the move changes no
import.

The artifact `io.vanillabp.businesscockpit:support` is gone, and no artifact under the old name
points at the new one. It was published only as a 0.9.0 snapshot. `business-cockpit-bom` manages
`business-cockpit-spring-boot-support` in its place.

The Spring Boot module gets the package `io.vanillabp.cockpit.support.usertask` with
`BcUnknownTaskException`, `BcTaskNotOpenException` and `BcUserTaskExceptionHandler`. The prefix
`Bc` follows `BcUnauthorizedException`, the exception which was in `support` before. The handler is
a `@RestControllerAdvice` which answers `404 Not Found` and `409 Conflict`, with the message as
plain text so a form can show it.

The handler is a class of its own and not a `@ResponseStatus` on the exceptions. With
`@ResponseStatus`, Spring Boot answers with its error page and leaves out the message, unless the
application sets `server.error.include-message`. `BcUnauthorizedException` carries no annotation
either. The cockpit's `RestfulExceptionHandler` answers it, and a workflow module does not have
that handler, so the new exceptions bring their own.

Nothing in `support` registers the handler, the same as `UserContextConfiguration`. A workflow
module imports it with `@Import(BcUserTaskExceptionHandler.class)`, or its component scan reaches
it. The library imports it in `BusinessCockpitGuiApiAutoConfiguration`, next to
`UserContextConfiguration`, because `EveryCockpitBeanIsRegisteredTest` asks that every component
below `io.vanillabp.cockpit` is reached by an auto-configuration. The cockpit throws neither
exception itself, but a controller of a derived cockpit which throws one answers like a workflow
module does.

#### What it costs

Every build which used the 0.9.0 snapshot of `support` changes one `artifactId`, see `UPGRADE.md`.
The adapter repositories and the blueprints name the old artifact and break when the next snapshot
of this repository is published, until they change it.

#### Where it applies

- `support/pom.xml`, now the parent, and `support/README.md`
- `support/spring-boot`, the former content of `support`, its `pom.xml` and `README.md`
- `support/spring-boot/src/main/java/io/vanillabp/cockpit/support/usertask` and its test
- `BusinessCockpitGuiApiAutoConfiguration`, which imports the handler
- `bom/pom.xml` and `bom/README.md`
- the dependency in `business-cockpit/pom.xml`, `development/dev-shell-simulator/pom.xml`,
  `development/simulator/pom.xml`, `development/workflow-module-on-support-only/pom.xml` and
  `test-coverage-report/application/spring-boot/pom.xml`
- `README.md`, `spi-for-java/README.md`, `development/workflow-module-on-support-only/README.md` and
  `UPGRADE.md`
- the wiki pages which name the artifact

### 93. The defaults of the dev shell simulator are not in an application.yaml

#### What was found

The simulator kept its defaults in `application.yaml`: the port, the H2 data source, the schema
update and the key of the login token. An application which extends `DevShellSimulator` has an
`application.yaml` of its own, and Spring Boot reads only the first file of that name on the class
path. So the application lost the defaults and had to repeat them, and a default changed in the
simulator never reached it.

#### The decision

1. The defaults live in `dev-shell-simulator-defaults.yaml`. The `EnvironmentPostProcessor`
   `DevShellSimulatorDefaults` adds the file as the source with the lowest priority, after Spring
   Boot has read the configuration of the application.
2. It does so only for an application which is `DevShellSimulator` or extends it. Another
   application which has the jar on its class path keeps its configuration as it is.
3. The documentation does not ask the extending application for a `spring.config.import`. With the
   post-processor it has to do nothing.

#### What follows

- The simulator has no `application.yaml` any more. A value which belongs to every run of the
  simulator goes into `dev-shell-simulator-defaults.yaml`.

### 94. The dev shell simulator shows what organizes a user task through an API of its own

#### What was found

A report about a user task carries `excludedCandidateUsers`, `admittedUsers` and
`notificationDelivery`. The simulator dropped all three, because the official API has no field for
them. So a developer could not see what his module reports, and a test of a workflow module which
wanted to check these values had to record the reports itself before they reached the simulator.

#### The decision

1. The simulator keeps the three values with the user task, and it keeps the last report which
   created, updated or ended the task, exactly as it came in. A suspension or an activation does not
   replace that report.
2. `GET /simulator-api/usertask/{userTaskId}/report` answers that report as JSON, or 404 for a user
   task the simulator does not hold. Like the other APIs of the simulator, it needs no login.
3. The official API does not get the three values. A user interface does not need them, and
   `admittedUsers` and `excludedCandidateUsers` do not belong in every list.

#### What follows

- The path `/simulator-api` belongs to the simulator alone. No cockpit answers it, so only a dev
  shell or a test may call it.

### 95. A workflow module finds its templates in a directory of its own, with nothing configured

#### What was found

`vanillabp.cockpit.template-loader-path` existed once per application, and without it no template
was rendered at all. A workflow module is meant to bring everything it needs and to rely on nothing
the application configures. It also keeps all of its resources below a directory of its own name,
`src/main/resources/<workflow-module-id>`. Its templates had to live elsewhere, or the module had to
set the key of the application in its own file. Two modules which set it differently took each
other's templates away.

#### The decision

1. A workflow module keeps its templates in `<workflow-module-id>/business-cockpit-templates` of the
   classpath. Where that directory exists and Freemarker is on the classpath, the module's templates
   are rendered with nothing configured. This holds for every template, also for the ones about no
   single task, like the title of a workflow and the two texts a search matches against. They lie
   right in that directory.
2. `vanillabp.workflow-modules.<workflow-module-id>.cockpit.template-loader-path` names another
   directory for one module. It is checked like the key of the application: it says where it is, and
   it needs Freemarker.
3. `vanillabp.cockpit.template-loader-path` keeps working for every module which names no directory
   of its own, with the module's `template-path` below it, as before. Where it is set, the default
   directory is not looked at. So an application which uses it today renders what it rendered
   before.
4. A module without the default directory and without a key has no templates. That is no defect. It
   has to say `bpmn-description-language`, as before, and the message names the default directory
   and the module's key.
5. The template names Freemarker gets start with the id of the workflow module. One loader sends
   each name to the directory of its module. So the modules share one cache and never see each
   other's templates.

#### What follows

- `template-path` of a module only means something below the directory of the application. Below a
  directory of the module's own, or below the default directory, the workflow and the user task
  still name their segments.
- The default directory is found by asking the class loader for it. A jar which leaves out the
  entries of its directories would hide it. The Maven jar plugin writes them.

### 96. A BPMS may prefill the comment of a task and a workflow, and the details provider's comment wins

#### What was found

A case is cancelled where somebody stops it in the engine. A case which ends on a path of its model is
completed, also where that path means that the customer withdrew, and the aggregate says what the
outcome was. Somebody who stops a process instance in Camunda 7 can give a reason, and the cockpit had
no place to show it.

#### What the cockpit does now

`WorkflowDetailsPrefill` and `UserTaskDetailsPrefill` have a field `comment`. The extension writes it
into the report before the details provider runs. So the provider sees it with `getComment()`, and a
provider which calls `setComment` replaces it. A provider which returns details of its own whose
`getComment()` is `null` says nothing about the comment, and the prefilled one stays. That is the rule
every other value of returned details follows: a value which is not `null` replaces what the adapter
filled in.

The constructors of both records without the comment stay. An adapter built against the records of
before keeps working and prefills no comment.

### 97. The workflow provider API is gone until it is built

#### What was found

`apis/workflow-provider-api` held an OpenAPI file and nothing else. Its generated client and server
had already gone with decision 85, because they held no code. No workflow module implements the API,
and the cockpit never calls it. It is not meant for 1.0 either: the API comes later, and then it is
designed anew.

#### The decision

The directory and the OpenAPI file are gone. Nothing documents the API any more: the READMEs and
`UPGRADE.md` speak of two interfaces, `bpms-api` and `official-gui-api`.

The field `workflowProviderApiUriPath` of the registration of a workflow module stays, in `bpms-api`
v1 and v1_1, in the protobuf schema and in what the cockpit stores. A workflow module of Version 1
sends it, and taking it away would break the registration of every such module. The cockpit stores
the value and does nothing with it. When the API is built, the field is there.

Decisions 32 and 85 mention the API as it was. They stay as they are.

#### Where it applies

- `apis/workflow-provider-api`, removed
- `README.md`, `apis/README.md`: the list of interfaces
- `UPGRADE.md`: "The workflow provider API is gone", and the section on `uiUriType`

### 98. A list can be limited to workflow modules, and each wake-up call of the update stream names the workflow module of its entity

#### What was missing

A user interface may show a list which belongs to one business application, for example on a page
of that application. Such a list should hold the user tasks or the workflows of the application's
workflow modules only. The GUI API had no way to ask for that, and the update stream did not say
which workflow module a change belongs to.

#### The limit of a list

Every request of a list takes the optional field `workflowModuleIds`: `POST` and `PUT` of
`/usertask` and `/workflow` on every base path, `POST /usertask/count`, `POST /workflow/count` and
the suggestions of a search field (`OPTIONS /usertask`, `OPTIONS /workflow`). The list then holds
only the entries whose `workflowModuleId` is one of these ids.

- Without the field, with `null` and with an empty array, the list holds the entries of every
  workflow module. A request which does not know the field gets the answer it always got. An empty
  array does not mean "no module", because a list which can never hold anything is no use, and a
  user interface which builds the array from a setting would turn an empty setting into an empty
  list.
- The limit is a filter like `businessIds` and `searchQueries`. It narrows what the visibility of
  the list lets through and never widens it. It is not a permission: a user who leaves it out sees
  everything the visibility allows.
- `POST /workflow/{workflowId}/usertasks` does not read it. The tasks of one workflow all belong to
  the workflow module of that workflow.

The condition is built in one place, `SearchCriteriaHelper.onlyTheWorkflowModules`, and every list
query adds it next to its other conditions.

Two new changesets, one per collection, add an index on `workflowModuleId` followed by `endedAt`, the
same shape as the indexes of the visibility. A database may already hold an index on the same fields
under another name. MongoDB refuses a second one, so the changeset then keeps the index which is
there and stores no rollback.

#### The workflow module in the update stream

The update stream is not limited to workflow modules. Decision 48 says why it cannot be: a request
of a list does not say which tab it comes from, so a stream cannot know which of its lists is
limited. Instead each element of a `UserTask` or `Workflow` event carries `workflowModuleId` next to
`event`, and a list limited to some workflow modules skips the elements of the others.

The module is read in the filtering tick, by the same query which reads the facts of the visibility.
It is not taken from the change event. Decision 31 says that a change event is built without the
document behind it, and an update, giving a task back for example, arrives without one. So
`UserTaskVisibility.TaskFacts` and `WorkflowVisibility.WorkflowFacts` carry `workflowModuleId` as
well, `UpdateStreamAudience.whatEachStreamMaySee` answers with the module of each changed entity
next to the ids each stream may see, and `UpdateStreams` gives every event of that entity its
module. The database still sees one query per tick and kind of entity.

The field is missing in two cases: in a `RELOAD`, which is about no single entity, and when the
cockpit no longer holds the entity. Such an element may concern any list, so a limited list treats
it as one of its own modules.

#### Where it applies

- `apis/official-gui-api/openapi/v1.yaml`: `workflowModuleIds` in `UserTasksRequest`,
  `UserTasksUpdateRequest`, `WorkflowsRequest`, `WorkflowsUpdateRequest`, `UserTaskCountFilter`,
  `WorkflowCountFilter` and `KwicRequest`
- `business-cockpit/src/main/resources/api/gui/v1.yaml`: `workflowModuleId` in `UserTaskUpdate` and
  `WorkflowUpdate`, and the description of `GET /updates`
- `SearchCriteriaHelper.onlyTheWorkflowModules`, `UserTaskService`, `WorkflowlistService`,
  `AbstractUserTaskListGuiApiController`, `AbstractWorkflowListGuiApiController`
- `GuiEvent.getWorkflowModuleId` and `withWorkflowModuleId`, `UpdateStreams`,
  `UpdateStreamAudience.WhatTheStreamsMaySee`, `UserTaskStreamAudience`, `WorkflowStreamAudience`,
  `UserTaskVisibility.TaskFacts`, `WorkflowVisibility.WorkflowFacts`
- `tasklist/model/changesets/V000005` and `workflowlist/model/changesets/V000005`
- `UPGRADE.md`: "A list can be limited to workflow modules"
- `skills/business-cockpit-creator/references/gui-api.md` and `behaviour.md`
- Tests: `AListLimitedToWorkflowModulesTest`, `TheUpdateStreamAsItsOpenApiFileSaysTest`,
  `SseUpdatesTest`, `AChangeReachesTheStreamsItConcernsTest`, `TheIndexOfTheWorkflowModuleTest`,
  `AnUpgradeRepeatsNoChangesetTest`

No code cites this decision yet. Once it has a number, the Javadoc of `GuiEvent` and of
`SearchCriteriaHelper.onlyTheWorkflowModules` may point at it.

### 99. The cockpit tells the user signed in where each of their groups and rights comes from, in one answer for all workflow modules

Decided on 2026-11-14 by the maintainer, who took the defaults of the questions.

#### What was missing

A workflow module turns the groups the organisation gives a user into more groups and rights,
with its group hierarchy. The cockpit merges the hierarchies of all modules and uses the result
for every permission. `GET /gui/api/v1/app/current-user` returns only that result. A user who
wonders why they may do something, or why not, cannot find out, and a user interface cannot show
it: no endpoint returned the stored hierarchies, and nothing said which groups the organisation
gives and which a hierarchy adds.

An application built before had each workflow module answer the question itself, and its user
interface asked every module at its own address.

#### The decision

The cockpit answers `GET /gui/api/v1/app/current-user/group-hierarchy` with:

- `givenByOrganisation`: every group the user directory gives the user directly, sorted.
- `modules`: one element for each registered workflow module with a group hierarchy, sorted by
  `workflowModuleId`. Each has the `entries` of groups the user has, with `group`,
  `givenByOrganisation` and the sorted `targets`.

Three choices go with it:

1. One endpoint in the cockpit and not one per workflow module. The cockpit stores the hierarchy
   of every module anyway, and the user interface needs one request instead of one per module. A
   module which is not reachable does not leave a gap.
2. Only the user signed in. The path names no user, and there is no right to see the entries of
   groups somebody else has. Such a right can come later as a separate endpoint if it is needed.
3. The module is named by its id. The cockpit knows no other name of a module today. A display
   name can come later with the registration.

"Groups the user has" are the authorities of the request, so the answer agrees with every
permission check of the cockpit. An entry may come into effect through a group which another
module's hierarchy gives, because the hierarchies are merged. "Given by the organisation" are the
groups of the user directory: the cockpit's own sign-in keeps the directory's answer with the
authentication, and any other sign-in asks the `UserDirectoryService` bean. Without a directory
the list is empty.

The path is in the cockpit's own GUI API file, next to `current-user`, and not in the official GUI
API file. The official file holds what the dev-shell simulator plays, and the overview of rights
belongs to the menu of the cockpit, not to a component of a workflow module. So the simulator
does not answer the path.

#### Where it applies

- `business-cockpit/src/main/resources/api/gui/v1.yaml`: the path and the schemas
  `GroupHierarchyOfUser`, `GroupHierarchyOfWorkflowModule` and `GroupHierarchyEntryOfUser`
- `business-cockpit/src/main/java/io/vanillabp/cockpit/gui/api/v1/UserRightsApiController.java`
- `GroupHierarchyService.getGroupHierarchies`
- `BusinessCockpitGuiApiAutoConfiguration`, which imports the controller
- `container/src/test/java/io/vanillabp/cockpit/itest/TheGroupHierarchyOfTheUserTest.java`
- `UPGRADE.md`, "Where the rights of a user come from"
- `development/dev-shell-simulator/README.md`, what the simulator does not answer
- `skills/business-cockpit-creator/references/behaviour.md`, "The rights of the user", and
  `references/gui-api.md`

### 100. A key the cockpit does not read ends the start on Spring Boot as well

Decided on 2026-11-14 by the maintainer, who took the default of the question: a key nobody reads
ends the start, always.

This replaces one paragraph of decision 14, the one which says that on Spring Boot a misspelled key,
or a key of version 1 which is gone, is ignored. The rest of decision 14 stays as it is.

#### What was wrong

Decision 14 said that Spring Boot ignores such a key, and that this difference between the two
platforms was the platform integration's decision. On Quarkus the same key ended the build, with a
message which named the key that was meant or what became of a key of version 1. So the same
application configuration started on one platform and not on the other. On Spring Boot a key like
`group-hierarchy-bean-name` stood in the file, nobody read it, and nobody was told.

#### The decision

A key in one of the cockpit's sections which the cockpit does not read ends the start on both
platforms, with the same message. The sections are `vanillabp.cockpit`, and the `cockpit` section
of a workflow module, of a workflow and of a user task.

On Spring Boot the extension runs `ConfigurationKeyCheck` while it reads the cockpit's settings.
It reads the keys of every property source with names: the configuration files, a workflow
module's own defaults file, the command line and the system properties. Spring Boot binds
`baseUrl`, `base_url` and `base-url` to the same setting, so the key is checked in its dashed form.
Environment variables are left out, because their spelling cannot be taken apart again without
guessing. On Quarkus nothing changes.

#### Where it is referred to

- `ConfigurationKeyCheck` in `extensions-commons/core`, in its class comment.
- `BusinessCockpitExtensionAutoConfiguration.businessCockpitSettings` and
  `KeysOfTheConfigurationFiles` in `extensions-commons/spring-boot`.
- `extensions-commons/README.md`, the paragraph about keys no mapping declares.
- The wiki pages `Configuration` and `Migrating-from-version-1`.

### 101. The place per adapter carries only what a BPMS half reads, and the halves announce their keys

Decided on 2026-11-09 by the maintainer: a cockpit adapter uses the configuration of its BPMS adapter
and defines below `vanillabp.adapters.<adapter-id>.cockpit.<key>` only what the cockpit itself needs.

This replaces two sentences of decision 14. The first says that the cockpit does not use the
position per adapter yet, because nothing binds those keys. The second says that
`process-engine-api.remembered-user-tasks` is a key of the cockpit's own tree. It also replaces the
paragraph of decision 66 about `vanillabp.cockpit.process-engine-api.remembered-user-tasks`. The rest
of both decisions stays as it is.

#### What was wrong

The Camunda 8 half already read `suspension-check-interval` below its adapter ids. So the sentence
"nothing binds those keys" was no longer true. But nothing checked that place either. A typo there,
a neutral key written there, or a key of a BPMS half written one level too deep did nothing. On
Quarkus such a key ended the start only if no mapping declared it, and then the message did not say
which key was meant. On Spring Boot nothing ended the start at all.

`process-engine-api.remembered-user-tasks` stood in the neutral tree, although only one BPMS needs
it. So the neutral half had to know and bind a key of one BPMS. And there was one memory per node,
shared by every adapter id of the Process Engine API.

#### The decision

The neutral keys are not read per adapter. During a migration two BPMS run the same workflow, and
the cockpit shows it the same way for both. So `template-path`, `ui-uri-path` and every other key of
the neutral tree is refused at the place per adapter, and the message names the place where it is
read.

A BPMS half which reads keys below its adapter ids announces them through
`io.vanillabp.cockpit.extension.spi.AdapterCockpitKeys`: its adapter type, and for each key the
levels at which it reads it, an example value and why the other levels are not read. It names its
class in a file below `META-INF/services`. The service loader works the same on both platforms, and
Quarkus can read it while it builds the application, before any bean exists. The half still binds
its keys itself.

`ConfigurationKeyCheck` looks at `vanillabp.adapters.<adapter-id>.cockpit.<key>` and at the same
position below a workflow module, a workflow and a task, on both platforms. The task level is
checked in both spellings, `tasks.<task>` (the platform's) and `user-tasks.<task>` (the one of
version 1). A key nobody announced for the adapter's type ends the start. A key announced for
another level ends the start with the words of the VanillaBP core for a misplaced key
(`MisplacedSettings` of `vanillabp-extension-spi`). The type of an adapter id is the one VanillaBP
resolves: its `type`, or the id itself.

`process-engine-api.remembered-user-tasks` leaves the neutral tree. The Process-Engine-API half reads
it below its adapter ids, one memory per adapter id. The old key ends the start with a message
which names the new place. It is not a key of version 1, so no upgrade guide names it.

#### Where it is referred to

- `ConfigurationKeyCheck`, `ConfigurationKeys` and `CockpitSettingsLevels` in
  `extensions-commons/core`, in their class comments.
- `AdapterCockpitKeys` and `AdapterCockpitKey` in `extensions-commons/core`.
- `BusinessCockpitExtensionAutoConfiguration.businessCockpitSettings` in
  `extensions-commons/spring-boot`, and `BusinessCockpitExtensionProcessor.refuseAKeyNobodyReads` in
  `extensions-commons/quarkus/deployment`.
- `extensions-commons/README.md`, the section "The place per adapter".
- The wiki page `Configuration`, sections "The place per adapter" and "A key nobody reads ends the
  start".

### 102. An event of the update stream names who made the change, carried by the change event of MongoDB

Decided on 2026-11-16 by the maintainer.

#### What was missing

A page which shows one user task or case tells the user when somebody else changed it. The
events of the update stream named the entity and what happened, but not who did it. So the page
had to load the entity and compare its `initiator`. By then a second change could have replaced
the initiator of the first one. And `initiator` is a string at a user task and a `Person` at a
case, and at a case it is what the latest report said, not who wrote a note in the cockpit.

#### The decision

`UserTaskEvent` and `WorkflowEvent` in `business-cockpit/src/main/resources/api/gui/v1.yaml` have
the same two optional fields:

- `initiatorKind`: `USER`, `SYSTEM` for the workflow system, or `COCKPIT` for the cockpit itself.
- `initiator`: the id of the user. It is there only for `USER`. The names the cockpit stores for
  the system and for itself, `system` and `cockpit`, never reach the browser.

Both are missing in a `RELOAD` and when the cockpit no longer holds the entity. A page shows
"somebody else changed it" only for `USER` with an id which is not the user signed in. A list
loads again for every change, whoever made it.

##### Where the initiator comes from

Each event names who made its own change. Several changes of one entity in one tick are several
events, and each of them names its own initiator. A page then tells the user about each change
by somebody else, also when the user's own change came right after it in the same tick.

The initiator comes from the change event of MongoDB. The cockpit does not read the document
again to find it, see decision 31: a lookup would cost a read per change, and it would only
return the state after all changes, which is the answer this decision replaces.

- An `insert` and a `replace` carry the whole document. Every report and every change in the
  cockpit which saves the whole entity is one of them. The event names the field the entity keeps
  who made its latest change in: `initiator` at a user task, `initiatorOfLatestChange` at a case.
- An `update` carries only the fields it changed. So every update of a user task or a case also
  sets the field `latestChange`, with `LatestChange.recordIn`: who made the change and a
  `changeId` which is new for every write. MongoDB leaves a field which keeps its value out of the
  change event. Without the new id, the second of two changes by the same user would arrive
  without the initiator. The notes and giving a task back are such updates.
  `EveryUpdateOfATaskOrACaseSaysWhoMadeItTest` fails for an update of the two collections which
  does not call `LatestChange.recordIn`.

`LatestChange.initiatorCarriedBy` reads it, `UserTaskChangedNotification` and
`WorkflowChangedNotification` carry it, and the GUI notification services put it into the event.
`InitiatorOfAChange.fromStored` turns the stored string into the two fields: `system` and nothing
stored become `SYSTEM`, `cockpit` becomes `COCKPIT`, anything else is the id of a user.

Where the change event does not say who made the change, the filtering tick reads it from the
entity, by the one query which reads the facts of the visibility, the same way it reads the
workflow module. `UserTaskVisibility.TaskFacts` carries `initiator`, and
`WorkflowVisibility.WorkflowFacts` carries `initiatorOfLatestChange`. Several such events of one
entity in one tick all name the initiator of the latest change. This happens on Azure Cosmos DB
for MongoDB, see below, and for an update which does not set `latestChange`.

An event whose producer knows better keeps what it names. A follow-up date which is reached is no
change anybody made, so its event names `COCKPIT`, and not the initiator of the last change stored
in the task.

No changeset fills `latestChange`. The field is written with the next update, and only a change
produces an event. The entity classes do not map it: nothing but the change stream reads it, and
a save of the whole entity drops it, which does no harm because the event of a save carries the
whole document.

##### What is stored

A user task already keeps who made its latest change in `initiator`: the report's initiator, the
user who made a change in the cockpit, or `cockpit` where no user is known. A note was the one
change in the cockpit which did not set it. It does now.

A case could not use its `initiator`. That field is what the latest report said, and a note in the
cockpit does not change it. So a case has the new field `initiatorOfLatestChange`, the same kind
of string as the `initiator` of a user task. Every report sets it to the report's initiator, or to
`system` where the report names nobody. A note sets it to the user who wrote it. It has no setter,
so the mappers of the reports, which fail on a field they do not fill, do not see it. No changeset
fills it for the cases which exist: a case gets a value with its next change, and only a change
produces an event.

##### Reading a task is no change of the task

Opening a task marks it as read for the person who opened it, and a user can mark a task as read
or unread by hand. The read state belongs to that user alone and says nothing about the task to
anybody else. Before, it was saved with the whole task through the same path as a claim, so the
reader became the `initiator`, and the event told every other open page that the reader had
changed the task.

Now the read state is one atomic update of `readBy`, which also raises `version`. It leaves
`initiator`, `updatedAt` and `updatedBy` as they are. The change stream tells which fields an
update changed, and an update of nothing but `readBy`, `version` and the cleared mark `lostSight`
produces no event at all (`UserTaskChangedNotification.changesOnlyWhoReadTheTask`). No list of anybody else changes through
it, so no list has to load again. The reader's own page already has the answer of its request.

This changes one line of decision 77, that a change of the GUI API is never lost to a report:
marking a task as read or unread moves from the changes which read the task and save it whole to
the changes which are one update. A report which read the task before fails the version check, as
it does after a note.

On Azure Cosmos DB for MongoDB a change event says neither its operation nor what an update
changed. So there a read still produces an event, and every event names the initiator of the
latest real change, read in the filtering tick.

#### Where it applies

- `business-cockpit/src/main/resources/api/gui/v1.yaml`: `InitiatorKind`, `initiator` and
  `initiatorKind` in `UserTaskEvent` and `WorkflowEvent`, and the description of `GET /updates`
- `LatestChange`, `UserTaskChangedNotification.build`, `WorkflowChangedNotification.build` and the
  two GUI notification services
- `InitiatorOfAChange`, `UpdateStreamAudience.namingItsInitiator`,
  `UpdateStreamAudience.WhatTheStreamsMaySee`, `UpdateStreams`, `GuiEvent.withEvent`,
  `UserTaskStreamAudience`, `WorkflowStreamAudience`, `UserTaskVisibility.TaskFacts`,
  `WorkflowVisibility.WorkflowFacts`
- `tasklist.api.GuiNotificationService` for the follow-up
- `UserTaskService.markAsRead`, `UserTaskService.markAsUnread`,
  `UserTaskChangedNotification.changesOnlyWhoReadTheTask`
- `UserTaskService.setNote`, `UserTaskService.unclaimTask`, `WorkflowlistService.setNote` and the
  saves of reports in `WorkflowlistService`, `Workflow.initiatorOfLatestChange`
- `UPGRADE.md`: "An event of the update stream names who made the change"
- `skills/business-cockpit-creator/references/gui-api.md`
- Tests: `AnUpdateEventNamesItsInitiatorTest`, `EveryUpdateOfATaskOrACaseSaysWhoMadeItTest`,
  `ChangeStreamNotificationsTest`,
  `AChangeInTheGuiAndAReportAtTheSameTimeTest`, `TheUpdateStreamAsItsOpenApiFileSaysTest` in
  `container`

### 103. `support` has a core which knows no platform, and the Quarkus module registers its answers on its own

This entry adds to decision 92, which says that `support` has one module per platform. What it says
about the Spring Boot module stays true.

#### What was found

A workflow module on Quarkus needs most of what a Spring Boot workflow module gets from `support`:
the user and the groups, the exceptions of a user task, the TLS helpers of a REST client. Those
classes use nothing but the JDK. Copying them into a Quarkus module would give two classes with the
same name and package in two artifacts, and they would drift apart. What differs is how a status
code is sent, how a login is checked and how a client is built.

On Spring Boot nothing in `support` registers the handler of the user task exceptions. A workflow
module imports it, or its component scan reaches it. Quarkus has no component scan which an
application aims at a library. It reads the classes of every jar which carries a Jandex index.

#### The decision

`support` gets a third module, `support/core`, published as
`io.vanillabp.businesscockpit:business-cockpit-support-core`. It holds the classes which know no
platform and has no dependency in compile scope. Both platform modules depend on it, so nobody
names it. The classes keep their packages, `io.vanillabp.cockpit.support...`. So one package can
have classes in `core` and in a platform module, and no import changes.

A class goes into `core` only if it knows neither Spring nor Quarkus. A class which knows no
platform but describes what a platform class reads, like the properties of a REST client, stays
next to that class until its counterpart on the other platform exists.

`support/quarkus`, published as `io.vanillabp.businesscockpit:business-cockpit-quarkus-support`,
is a plain library and not a Quarkus extension. It has no deployment module, because nothing in it
needs a build step. Its jar carries a Jandex index, so Quarkus finds its classes. Quarkus itself is
an optional dependency, so the application decides which extensions it runs.

The Quarkus module answers the exceptions on its own, with methods annotated with
`@ServerExceptionMapper`: `404` for `BcUnknownTaskException`, `409` for `BcTaskNotOpenException`
and `401` for `BcUnauthorizedException`, each with the message as plain text. An application which
has the module and Quarkus REST gets them without a line of its own. On Spring Boot the import
stays, as decision 92 says.

The Quarkus module brings `spi-for-java` in compile scope, as decision 84 asks of `support`. The
module `development/workflow-module-on-quarkus-support-only` proves it in every build.

Coverage is measured per platform. `core` counts in the report of the container, which carries the
Spring Boot module, and in the report `test-coverage-report/support/quarkus`, which carries the
Quarkus module and no Spring Boot test.

#### What it costs

For a Spring Boot user nothing changes: the Spring Boot module brings `core`, and no signature and
no package changed. One more artifact is published.

The two platforms register the answers differently. A Spring Boot workflow module which forgets the
import gets Spring's error page. A Quarkus workflow module which wants other answers writes a
mapper of its own with a higher priority.

#### Where it applies

- `support/pom.xml`, `support/core`, `support/quarkus` and the `pom.xml` of `support/spring-boot`
- `support/README.md`, `support/core/README.md`, `support/quarkus/README.md` and
  `support/spring-boot/README.md`
- the javadoc of `BcUnknownTaskException`, `BcTaskNotOpenException` and `BcUnauthorizedException`,
  which name the answers on both platforms
- `BcUserTaskExceptionMapper` and `BcUnauthorizedExceptionMapper` in `support/quarkus`, and their
  test `BcUserTaskExceptionMapperTest`
- `development/workflow-module-on-quarkus-support-only`, its `pom.xml`, its `README.md` and its
  classes, and the list of modules in the root `pom.xml`
- `test-coverage-report/support/quarkus`, `test-coverage-report/application/spring-boot/pom.xml`,
  `CoverageGateTest`, the property `coverage.threshold.support-quarkus` in the root `pom.xml` and
  `test-coverage-report/README.md`
- `bom/pom.xml` and `bom/README.md`
- `README.md`, sections "Test coverage" and "The modules"
- the property `version.quarkus`, which moved to the root `pom.xml` so that both Quarkus modules
  use one version, and `bin/check-the-chain.sh`, which reads it there
- the wiki page "Connecting a workflow module"

**Addendum:** decision 104 gives `support/core` its first compile dependencies, Nimbus JOSE + JWT and SLF4J, to check the login token on both platforms.

### 104. A Quarkus workflow module checks the cockpit's login token with a mechanism of its own, passive and with the cockpit's keys

This entry adds to decision 103, which gave `support` a core and a Quarkus module, and to decision
87, which says that the groups of a login come from the user directory on every request.

#### What was found

A workflow module checks only half of what the cockpit does with the login token: it reads and
checks it, but it never writes, renews or ends it. The check itself knows no platform. It is the
signature with HMAC SHA-256, the time of the token, and the question to the directory which
decision 87 describes.

Quarkus has an extension for tokens, `quarkus-smallrye-jwt`. It reads keys of its own
(`mp.jwt.*`), answers `401` on every endpoint where a token is missing or wrong, and takes the
groups from the token. The cockpit's token carries no groups.

A `@ConfigMapping` makes Quarkus refuse every key below its prefix which the mapping does not
declare. It does that while it reads the configuration, before any bean starts, with a message
which names the key but not what was meant.

#### The decision

The check moves into `support/core`: `LoginTokenVerifier` checks the token with Nimbus,
`DirectoryUserLookup` asks the directory as decision 87 says, and `TokenUserDetails` reads the
name and the e-mail address. The Spring Boot module uses them behind its own classes, so no public
signature changes. So `core` now has two dependencies in compile scope, Nimbus and the SLF4J API,
which both platforms have anyway. That replaces the sentence of decision 103 that `core` has
none.

The Quarkus module brings its own `HttpAuthenticationMechanism` and `IdentityProvider` instead of
`quarkus-smallrye-jwt`. The mechanism reads the cockpit's cookie and is passive: a request without
a valid token has no user and goes on, and it sends no challenge, because the login happens in the
cockpit. The endpoint's own rules answer `401` and `403`. The groups go through a `GroupResolver`
bean, which the application may replace, and become the roles of the request. A directory which
fails fails the request. `UserContext` has the same name and methods as on Spring Boot.

The keys are the cockpit's own, below the fixed prefix `business-cockpit.jwt`: only
`hmacSHA256-base64` and `cookie.name`. They are read one by one and not by a `@ConfigMapping`, so
the check at `StartupEvent` can refuse an unknown key below `business-cockpit.` with the key that
was meant, and the keys which say how the cookie is written with the reason that only the cockpit
writes it. A missing secret and a missing directory end the start with the words of the Spring
Boot module. The build property `business-cockpit.jwt.enabled=false` leaves the mechanism, the
provider and the check out.

#### What it costs

Two classes of the cockpit's token handling exist per platform, but the check itself exists once.
A Quarkus module cannot use the keys of `quarkus-smallrye-jwt`, and an application which wants the
token in the `Authorization` header waits for the later way of signing in described in the wiki
page Security.

On Quarkus an unknown key below `business-cockpit.` ends the start. On Spring Boot it does not,
because the Spring Boot module reads its settings under the prefix of the application.

#### Where it applies

- `support/core`: `LoginTokenVerifier`, `LoginToken`, `InvalidLoginTokenException`,
  `TokenUserDetails`, `DirectoryUserLookup`, `LoggedInUser`, `UserDirectoryIsMissing`, the
  `pom.xml` with Nimbus, SLF4J and the test jar, and `README.md`
- the property `version.nimbus-jose-jwt` in the root `pom.xml`
- `support/spring-boot`: `HmacJwtKeySource`, `JwtAuthenticationTokenMapper`, `JwtUserDetails`,
  `JwtProperties`, `UserDirectoryIsMissingFailureAnalyzer`, `README.md` and
  `ATokenOfTheCockpitIsAcceptedByTheCoreVerifierTest`
- `support/quarkus`: `CockpitCookieAuthenticationMechanism`, `LoginTokenIdentityProvider`,
  `LoginTokenAuthenticationRequest`, `JwtSettings`, `JwtStartupCheck`, `UserContext`,
  `GroupResolver`, `GroupsAsTheDirectoryGivesThem`, the `pom.xml`, `README.md` and the tests of
  the login token
- `support/quarkus-it`, `support/pom.xml`, `support/README.md`,
  `test-coverage-report/support/quarkus/pom.xml` and `test-coverage-report/README.md`
- the wiki pages Connecting-a-workflow-module, section "On Quarkus", and Security, sections
  "A hierarchy which changes while the application runs" and "Reaching a workflow module"

**Addendum:** the property `version.nimbus-jose-jwt` and its comment moved from the root `pom.xml`
to `parents/shared/pom.xml`. `support/core` runs on both platforms, so as decision 140 asks it no
longer gets the Spring Boot BOM, which the root `pom.xml` imported before. Its parent is now
`parents/shared`, which imports no platform BOM and names Nimbus and the SLF4J API at the older of
the versions the two platforms bring. What this entry says about the check and its keys stays.

### 105. A task which is not open any more answers 404, and 409 means that another user claimed it

#### What was missing

Decisions 92 and 103 let `support` answer `BcUnknownTaskException` with `404 Not Found` and
`BcTaskNotOpenException` with `409 Conflict`. The forms of the blueprints answer differently: `404`
for a task which is unknown or not open any more, and `409` for a task which another user claimed.
Two users may open the same form, and only the one who holds the task may send it. `support` had no
exception for that case, so the blueprints wrote their own answers and did not use the exceptions of
`support`.

#### The decision

The meaning of the blueprints applies on both platforms:

- `404 Not Found`: there is no open user task of that id. `BcUnknownTaskException` and
  `BcTaskNotOpenException` both get it. For the form the two are the same: it cannot take an answer
  for that task, and the user can do nothing about it.
- `409 Conflict`: the task is open, but another user claimed it. The new
  `BcTaskClaimedByAnotherUserException` in `io.vanillabp.cockpit.support.usertask` says so. Like the
  other two it keeps the id of the workflow and the id of the task. It also keeps the user who
  claimed the task, but only if the workflow module knows it. A module which only asks the cockpit
  whether somebody else holds the task does not know who.

`BcUserTaskExceptionHandler` on Spring Boot and `BcUserTaskExceptionMapper` on Quarkus answer the
three exceptions the same way, with the message as plain text. Everything else decisions 92 and 103
say stays.

The change breaks the answer of a form before 1.0, on purpose. After the release an answer of an API
can no longer change without breaking its users.

#### Where it applies

- `BcTaskClaimedByAnotherUserException`, the javadoc of `BcTaskNotOpenException`, and the test
  `TheTaskExceptionsKeepTheIdsTest` in `support/core`
- `BcUserTaskExceptionHandler` and `BcUserTaskExceptionHandlerTest` in `support/spring-boot`
- `BcUserTaskExceptionMapper`, `BcUserTaskExceptionMapperTest` and
  `TheMappersAreInTheJandexIndexTest` in `support/quarkus`
- `AssessRiskForm` and `AFormOfAWorkflowModuleTest` in `support/quarkus-it`
- `AssessRiskForm` in `development/workflow-module-on-quarkus-support-only`
- `support/README.md`, `support/core/README.md`, `support/spring-boot/README.md`,
  `support/quarkus/README.md` and `support/quarkus-it/README.md`
- `UPGRADE.md`: "A task which is not open any more answers 404", and the paragraph about the
  exceptions in "The snapshot artifact `support` is now `business-cockpit-spring-boot-support`"
- Decision 92, which names `404` and `409` for the two exceptions, and decision 103, which names
  `409` for `BcTaskNotOpenException`
- The wiki page `Connecting-a-workflow-module.md`

### 106. # A Quarkus workflow module without quarkus-security builds and starts, and its user context reads any login

This entry changes decision 104, which gave the Quarkus module of `support` its own check of the
cockpit's login token.

#### What was found

`UserContext` injected `SecurityIdentity`. Only the extension `quarkus-security` makes that bean,
and the module names the extension as optional. So a workflow module which had `support` only for
the SPI and the exceptions of a user task, with `quarkus-rest` but without `quarkus-security`, did
not build: ArC refused the injection point. The build property `business-cockpit.jwt.enabled=false`
did not help, because it left out the mechanism, the provider and the start check, but not the user
context.

ArC has no condition on a class or an extension which a library could put on a bean. Only an
extension with a build step could, and `support` is a plain jar on purpose. `quarkus-rest` brings
the HTTP layer and the API classes of Quarkus security, but not the beans of `quarkus-security`.
The mechanism and the identity provider are beans nobody asks for without that extension, so ArC
leaves them out.

#### The decision

`UserContext` and `JwtStartupCheck` look the beans of `quarkus-security` up with `Instance` instead
of injecting them, so nothing in the module needs a bean of an extension the application may leave
out.

- `UserContext` stays in every application and is not tied to the build property. It reads the
  identity of whatever login the request has. With the check switched off it tells the user of the
  application's own login, the way its javadoc already said. Without `quarkus-security` nobody is
  logged in, so it throws `BcUnauthorizedException`.
- Without `quarkus-security` the start check still refuses keys nobody reads, but it does not ask
  for a secret or a directory: there is no token to check. It writes one line to the log. A secret
  set all the same ends the start, with a message which says to add `quarkus-security` or to remove
  the key and set the build property to `false`.

So the Quarkus extensions are: `quarkus-rest` for the answers to the exceptions, and
`quarkus-security` as well for the check of the login token. `business-cockpit.jwt.enabled=false`
stays the way to leave the check out in an application with `quarkus-security`.

#### What it costs

An application which forgot `quarkus-security` and set no secret starts without a check of the
token. The log line says so, and `@RolesAllowed` is not enforced without `quarkus-security` anyway.

#### Where it applies

- `support/quarkus`: `UserContext`, `JwtStartupCheck` and `README.md`
- `support/quarkus-it-without-security`, new, tests only
- `support/quarkus-it`: `AModuleWithoutTheCheckTest`, `TheCheckSwitchedOff`,
  `TaskOfAModuleWithoutTheCheck` and `README.md`
- `support/pom.xml`, `support/README.md`, `test-coverage-report/support/quarkus/pom.xml` and
  `test-coverage-report/README.md`
- the wiki page Connecting-a-workflow-module, section "On Quarkus"

### 107. REST clients are HTTP service clients, with their keys at the group's prefix

#### What was found

`support` built REST clients with `ClientsConfigurationBase`: OpenFeign and OkHttp, configured
from a properties class the client module binds to a prefix of its choice. Two other ways were
tried against every feature of it. Spring Cloud OpenFeign has no release for the Spring Boot
version the cockpit runs, only fixes bugs, sends the form fields of a generated interface as query
parameters and leaves TLS bundles, proxies and a usable OAuth client to the application. The HTTP
interface clients of Spring Framework 7 (`@HttpExchange`, `@ImportHttpServices`) come with Spring
Boot, and the generator `spring` writes their interfaces with the library `spring-http-interface`.
Spring Boot configures most of a client from keys. Missing are a proxy, `verify-ssl: false`,
retries, logging with bodies, an OAuth client fit for a service, and a check of `base-url` at the
start. Spring Boot reads the keys of a group only below `spring.http.serviceclient.<group>`.

#### The decision

REST clients are HTTP service clients. `support` offers them in the package
`io.vanillabp.cockpit.support.rest.httpservice`, and new clients, the client of the official GUI
API among them, are built this way.

- `HttpServiceClientConventions` configures every HTTP service group of the application, not only
  the groups which ask for it.
- The keys of a group live below one prefix. A client module or an application names it with an
  `HttpServiceGroupPrefix` bean, as it named the prefix of its properties class for
  `ClientsConfigurationBase`. A group without one keeps Spring Boot's place. The prefix starts with
  no `vanillabp`, and `support` fixes no prefix of its own.
- The keys Spring Boot lacks are read at the same prefix: `proxy.*`, `verify-ssl`, `log`,
  `retry.*` and `oauth.*`. Spring Security's own registration keys are not read, so the keys of a
  group stay in one place.
- Two workflow modules of one application may call the same service through the same generated
  interface with different keys. Each imports the interface into a group of its own, with a prefix
  of its own. What the two share, they write twice or bring in a library of their own. A client
  module's own group steps back when the application has groups of that API.
- A caller gets Spring's exceptions, `HttpClientErrorException`, `HttpServerErrorException` and
  `ResourceAccessException`, not Feign's.
- The OAuth client renews a token when a tenth of its lifetime is left, at most
  `oauth.renew-before` before it expires. A token without `expires_in` is kept for
  `oauth.lifetime-without-expires-in`. Token requests use the group's proxy and TLS, and a refused
  one names the key to check. These are settled before 1.0, because the keys are fixed after it.
- Every problem of every group, a key nobody reads included, stops the start in one list.

`ClientsConfigurationBase` stays until the clients built with it have moved.

#### What it costs

Callers of a client which moves change the exceptions they catch, and the keys of
`authentication.*` and the truststore file get new names. `support` brings
`spring-boot-starter-restclient`, and every application with HTTP service groups gets them
checked at the start. A proxy works with the JDK's `HttpClient` only. The JDK drops every
`Authorization` header of a client with an `Authenticator`, so the login for the proxy is sent
with every request, and only Basic is supported.

#### Where it applies

- `support/spring-boot/src/main/java/io/vanillabp/cockpit/support/rest/httpservice`, above all
  `HttpServiceClientConventions`, `HttpServiceGroupPrefix` and `ClientCredentials`.
- `apis/official-gui-api/client/spring-boot`, the first client built this way.
- The section "REST clients" of `support/README.md`, and the section about HTTP service clients in
  `UPGRADE.md`.
- The Quarkus module of `support` and the Quarkus client of the official GUI API follow the same
  rule for where keys live and for two modules with different keys.

### 108. REST clients on Quarkus are built from keys at the client's prefix, and the user signed in is part of the official GUI API

This entry carries decision 107 over to Quarkus.

#### What was found

The Quarkus module of `support` had no REST client. A Quarkus workflow module which called the
cockpit or another service wrote the configuration of its client by hand. Quarkus' own way,
`@RegisterRestClient` with `quarkus.rest-client."<config-key>".*`, puts the keys below `quarkus.`
and configures one interface once, so two workflow modules of one application could not call the
same service with different keys. A `@ConfigMapping` at the client's prefix would refuse an unknown
key before any guiding message could say what was meant.

The blueprints compare the assignee of a task with the user signed in, to answer 409 for a task
another user claimed. The user signed in, `GET /gui/api/v1/app/current-user`, was in the cockpit's
own OpenAPI file, so the generated clients of the official GUI API could not ask it.

#### The decision

- `RestClients` in the package `io.vanillabp.cockpit.support.rest.restclient` of the Quarkus module
  builds a client of Quarkus' REST client with `QuarkusRestClientBuilder` from the keys at a prefix
  the caller names. The keys and their defaults are those of the HTTP service clients of the Spring
  Boot module. `tls-configuration-name`, a configuration of the Quarkus TLS registry, takes the
  place of `ssl.bundle`. `cookie-handling` and `apiversion.*` do not exist on Quarkus.
- The prefix is never below `vanillabp`, `quarkus` or `business-cockpit`. `support` fixes no prefix.
- A workflow module produces its clients with `@Startup`, so a missing key stops the start. Two
  modules build the same interface at prefixes of their own and tell the beans apart by qualifiers.
  All clients at one prefix share its settings and its OAuth token.
- The keys are read one by one through `Config`. Every problem of a prefix, a key nobody reads
  included, ends in one `RestClientsMisconfigured` which names each key.
- OAuth behaves as on Spring Boot: renewal when a tenth of the lifetime is left, at most
  `oauth.renew-before` before the end, `oauth.lifetime-without-expires-in` without `expires_in`, a
  `401` drops the token, token requests use the timeouts, TLS and proxy of the client, and a refused
  token request names the keys to check. The token is fetched by a REST client of its own, without
  blocking, and not by `quarkus-oidc-client`, which reads its keys below `quarkus.oidc-client`.
- Retries wrap the client, because Quarkus' REST client has none and MicroProfile Fault Tolerance
  needs annotations on the generated interface. Only methods which wait for their answer retry.
- `support` stays a library. `quarkus-rest-client` is an optional dependency, and the application
  adds `quarkus-rest-client-jackson`.
- `official-gui-api-quarkus-client` holds the interfaces the generator `jaxrs-spec` writes from the
  official OpenAPI file, and `ForwardTheUsersCookie`, a `@Provider` filter which forwards the cookie
  of the request the application answers, to the methods of the official API only. Quarkus users
  name its version themselves.
- `GET /app/current-user` and its model `User` move from the cockpit's own OpenAPI file into the
  official one, under the tag `officialCurrentUser`. The cockpit answers it with a controller of its
  own, `CurrentUserApiController`, and the open security path it had. Both generated clients get `OfficialCurrentUserApi`.
- The exceptions of `support/core` which a form answers name their status as `HTTP_STATUS_CODE`, so
  the handler, the mappers and the tests of a workflow module read the same constant.
- Both clients of the official GUI API are measured: the Spring Boot client in the report
  `test-coverage-report/official-gui-api/spring-boot`, the Quarkus client in the report of
  `support` on Quarkus, each without the generated classes and at a threshold of 85.

#### What it costs

A user interface which generates its client from both OpenAPI files finds `currentUser` under
`OfficialCurrentUserApi` instead of `LoginApi`. A method of a client which returns a `Uni` or a
`CompletionStage` is not retried. A Quarkus workflow module writes one producer per client instead
of a key below `quarkus.rest-client`.

#### Where it applies

- `support/quarkus`: the package `io.vanillabp.cockpit.support.rest.restclient`, its tests, the
  `pom.xml` and `README.md`
- `support/quarkus-it`: `AClientOfAWorkflowModuleTest`, `InventoryClient`, `InventoryClients`,
  `TheInventoryOfTheTests`, the `pom.xml` and `README.md`
- `support/core`: `BcUnknownTaskException`, `BcTaskNotOpenException`,
  `BcTaskClaimedByAnotherUserException` and `BcUnauthorizedException`, and the handler, the mappers
  and their tests on both platforms
- `apis/official-gui-api/client/quarkus`, new, and `apis/official-gui-api/client/README.md`
- `apis/official-gui-api/openapi/v1.yaml`, `business-cockpit/src/main/resources/api/gui/v1.yaml`,
  `CurrentUserApiController` and `TheCurrentUserIsPartOfTheOfficialApiTest`
- `OfficialGuiApiClientAutoConfiguration` and the tests of the Spring Boot client
- `test-coverage-report/official-gui-api/spring-boot`, new, `test-coverage-report/support/quarkus`,
  `CoverageGateTest` and the threshold `coverage.threshold.official-gui-api-spring-boot` of the
  root `pom.xml`
- `support/README.md`, section "REST clients on Quarkus", and `UPGRADE.md`, section "The user signed
  in is part of the official GUI API"
- the wiki page Connecting-a-workflow-module, section "On Quarkus"

### 109. A REST client of `support` needs no code of its own for plain text, many connections or a start without its framework

#### What was found

Client modules which moved to `ClientsConfigurationBase` still wrote configuration of their own for
three things. An API which answers `text/plain` failed in the JSON decoder, so each such client
replaced the decoder. A load driver which sends many requests at once raised the size of OkHttp's
connection pool by hand, because `Client` had no key for it. And a configuration created with
`new`, as a test creates it, failed at its first call, because the `Optional` field for the JSON
mapper was only set by Spring.

The same three cases were checked for the HTTP service clients and for `RestClients` on Quarkus.
Both read a `String` as text out of the box. Neither had a key for the pool. Apache HttpClient 5,
which Spring Boot picks as soon as it is on the class path, opens five connections to a server and
lets every further request wait. The JDK's `HttpClient` has no limit, and Quarkus allows 50. The
conventions of the HTTP service clients take everything in their constructor and work without an
application context. `RestClients` got its `Config` by field injection, so a builder created with
`new` failed like `ClientsConfigurationBase`.

#### The decision

- The key is `connection-pool-size` on all three, at the prefix of the client or the group, like
  every other key. It has no `vanillabp` in it, and two modules with the same client keep different
  values.
- Each HTTP library reads it in its own way, and the documentation says how. OkHttp keeps that many
  idle connections, five by default, as before. Apache HttpClient 5 opens that many at most, to the
  server and in total. Quarkus opens that many at most, 50 without the key. The JDK's `HttpClient`
  has no limit, so the key changes nothing there and is accepted. Any other HTTP library together
  with the key stops the start, so the key never seems to work while it does nothing.
- `ClientsConfigurationBase` reads an answer into a `String` as text unless its `Content-Type` is
  JSON. A JSON string still loses its quotes, as before, so no client which works today changes.
- `ClientsConfigurationBase` starts with an empty `Optional` for the JSON mapper. Spring replaces
  it. Without Spring, OpenFeign's own decoder reads text.
- `RestClients` reads its configuration through `ConfigProvider` in its constructor and not by
  injection, so `new RestClients()` works outside CDI, inside the running application.
- Apache HttpClient 5 is an optional dependency of `support/spring-boot`, only to set the size of
  its pool. The code which names its classes is a class of its own, which the JVM loads only when
  the application sends with that library.

#### What it costs

A key which changes nothing on the JDK's `HttpClient`. The tests of `support/spring-boot` have
Apache HttpClient 5 on their class path, so they name the JDK's client in their
`application.properties`, and a test which needs another library asks for it.

#### Where it applies

- `support/spring-boot`: `Client`, `ClientsConfigurationBase`, `HttpServiceGroupProperties`,
  `HttpServiceClientConventions`, `HttpComponentsConnectionPool` and the `pom.xml`; the tests
  `ClientsConfigurationDecodingTest`, `ClientsConfigurationConnectionPoolTest`,
  `ClientsConfigurationWithoutSpringTest`, `ConnectionPoolTest`, `PlainTextTest`,
  `WithoutSpringTest` and `src/test/resources/application.properties`
- `support/quarkus`: `RestClients`, `RestClientKeys` and `UnreadKeys`; the tests
  `ConnectionPoolTest`, `RequestsTest`, `StartupChecksTest` and `TheRestClientsOnQuarkus`
- `support/README.md`, the sections "HTTP service clients", "REST clients on Quarkus" and "The
  older way: `ClientsConfigurationBase`", and the key table of `UPGRADE.md`
- No Javadoc or code cites this entry yet.

### 110. An HTTP service group of a client module is there only if its address is set, and the address leaves out the path of the API

This entry adds to decisions 107 and 108.

#### What was found

The auto-configuration of `official-gui-api-spring-boot-client` imported its HTTP service group as
soon as the jar was on the class path, in test scope too. The conventions of `support` then
stopped the start without `spring.http.serviceclient.official-gui-api.base-url`. A workflow module
which calls the cockpit only if the application wants it could only exclude the
auto-configuration, and its tests had to set a key for a client they did not use.

A group can be left out only while Spring reads the configuration classes, before any bean exists.
At that point the prefix of an `HttpServiceGroupPrefix` bean is not known, so a condition cannot
look for the address below it. Spring Boot's `@ConditionalOnProperty` reads the value of the key
and stops the start at a placeholder nothing resolves, before the conventions can name the key.

The Quarkus client got a warning from Quarkus' REST client while the application was built: two
operations of the OpenAPI file, the suggestions of words for the task list and the workflow list,
use `OPTIONS` with a body. Neither client had a sources jar in its snapshot.

`base-url` of both clients was the address of the cockpit followed by `/gui/api/v1`, the server
path of the OpenAPI file. A new version of the API means a new dependency and a new path, and
whoever switches the dependency easily forgets the address in every application.

#### The decision

- The group `official-gui-api` is there only if
  `spring.http.serviceclient.official-gui-api.base-url` is set. Without it the application starts
  and has no client of the API. With it, everything works as before.
- The group reads its keys in Spring Boot's place only. An application or a workflow module which
  wants a prefix of its own imports the interfaces into a group of its own, as two modules with
  different keys already do. An `HttpServiceGroupPrefix` for `official-gui-api` stops the start
  with a message which says so.
- A bean which needs a client while the address is missing stops the start, and a failure analyzer
  names the key and the `ObjectProvider` as the way to make the call optional.
- `support` offers `@ConditionalOnHttpServiceGroupAddress(prefix = ...)`. It asks only whether
  `<prefix>.base-url` is set and does not read the value, so the conventions still name a
  placeholder nothing resolves. Client modules and workflow modules put it on the class which
  imports a group they use only if the application wants it. A group which is there still needs a
  valid address, as decision 107 says.
- The Quarkus client leaves out the operations with `OPTIONS`, through the generator's normalizer
  rule `FILTER`. The OpenAPI file and the Spring Boot client keep them.
- Both clients of the official GUI API carry a sources jar in their snapshots, switched on by the
  key `skip.sources.jar` of the root POM, as `skip.javadoc.jar` does for the javadoc jar.
- `base-url` of the official GUI API is the address of the cockpit, with its context path if it
  has one, for example `https://cockpit.example.com`, in the group `official-gui-api` and in every
  group or prefix of a workflow module alike. The client adds the path of the API itself.
- The path comes from the server URL of the OpenAPI file. The generator writes it into the class
  `OfficialGuiApiPath` from a template of our own, `apis/official-gui-api/client/generator`, which
  holds nothing but that constant and is added through the generator's `files` setting. The
  generator's own templates stay untouched, so an upgrade of the generator needs no care here.
  Nobody writes the path a second time by hand. A client of a new version of the API brings its new
  path along.
- `support` adds the path to the address. A client module declares it as a bean:
  `HttpServiceApiPath` on Spring Boot, which `HttpServiceClientConventions` appends to `base-url`
  of every group with an interface of the API, and `RestClientApiPath` on Quarkus, which
  `RestClients` appends for every client of such an interface. Both stop the start if `base-url`
  ends with the path, because each call would hold it twice, and the message shows the address to
  set. Interfaces of two APIs with different paths in one Spring Boot group stop the start too.
- The generator has no setting which writes the server path onto the interfaces of these two
  libraries: `spring-http-interface` has no `@HttpExchange` on the type, and `jaxrs-spec` puts
  only the path all operations share there. Only the library `microprofile` of the generator `java`
  knows `useAnnotatedBasePath`, and moving to it would change the published interfaces and models.

#### What it costs

An application which gave the group `official-gui-api` a prefix of its own writes an
`@ImportHttpServices` with the interfaces it needs. A class which needs a client of the API gets
no client in an application without the address and has to take an `ObjectProvider` if the call
is optional. A Quarkus workflow module which wants the suggestions of words calls them without the
generated client.

Every application and workflow module which set `base-url` with `/gui/api/v1` removes the path,
and the start says so.

#### Where it applies

- `apis/official-gui-api/client/spring-boot`: `OfficialGuiApiClientAutoConfiguration`,
  `TheOfficialGuiApiHasNoAddress`, `META-INF/spring.factories`, the
  tests `WithoutAnAddressThereIsNoClientTest`, `TheApplicationChoosesThePrefixTest` and
  `TheAddressLeavesOutThePathOfTheApiTest`, the `pom.xml` and `README.md`
- `apis/official-gui-api/client/generator`: `ApiPath.mustache` and `config.yaml`
- `apis/official-gui-api/client/quarkus`: `TheOfficialGuiApiPath`, the `pom.xml`, `README.md`, `TheClientsCallTheCockpitTest` and `NoMethodSendsABodyWithOptionsTest`
- `support/spring-boot`: `ConditionalOnHttpServiceGroupAddress`,
  `OnHttpServiceGroupAddressCondition`, `HttpServiceApiPath`, `HttpServiceClientConventions`, the
  tests
  `AnOptionalGroupTest`, `StartupChecksTest` and `InventoryClientAutoConfiguration`
- `support/quarkus`: `RestClientApiPath`, `RestClients` and the test `StartupChecksTest`
- `support/README.md`, the sections "A group which only some applications use", "A client module
  brings its AutoConfiguration" and "What stops the start"
- the root `pom.xml`: `skip.sources.jar` and the execution `attach-sources`

### 111. The BPMS API takes the path of its sender from the server URL of its specification

This entry follows decision 110, which made the same rule for the official GUI API.

#### What was found

The REST transport of the extension added a path written by hand, `/bpms/api/v1_1`, to
`vanillabp.cockpit.rest.base-url`. The server URL of the specification was `/api/v1_1`, and the
`/bpms` in front of it was known only to the cockpit and to that constant. A new version of the API
meant a new dependency and a changed constant, and nothing tied the two together.

#### The decision

- The server URL of both specifications of the BPMS API is the full path below the address of
  the cockpit: `/bpms/api/v1` and `/bpms/api/v1_1`. The generated server interfaces do not carry
  the server URL, so they stay exactly as they were. Only the default `basePath` of the generated
  `ApiClient` changes, which every sender replaces anyway.
- `bpms-api-client` generates `BpmsApiPath.PATH` from the server URL with a template of its own,
  `apis/bpms-api/client/generator/ApiPath.mustache`, registered in `generator/config.yaml`. No
  template of the generator is copied.
- The REST transport adds `BpmsApiPath.PATH` to `base-url`. The constant written by hand is gone.
- A `base-url` which ends with the path stops the start with a message that names the address
  without it. Without the check every report would go to `/bpms/api/v1_1/bpms/api/v1_1/...` and
  the mistake would show only as a 404 at the first report.
- The simulator of `development/simulator` follows the same rule for its own address. Decision 113
  moved its keys to `business-cockpit.*`, where `HttpServiceApiPath` of `support` adds the path.

#### What stays compatible

`vanillabp.cockpit.rest.base-url` keeps its meaning of version 1: the address of the cockpit, to
which the transport adds the path. Version 1 added `/bpms/api/v1_1` the same way, so a value of
version 1 works unchanged. The new check refuses only a value which never worked, because it holds
the path twice once the path is added.

#### Where it applies

- `apis/bpms-api/README.md`, the paragraph about the server URL
- `apis/bpms-api/client/pom.xml`, the comment on `configurationFile`
- `extensions-commons/core/.../config/BusinessCockpitConfiguration.java`,
  `refuseABaseUrlWithThePathOfTheApi`
- `extensions-commons/core/.../transport/RestTransport.java`, the constructor
- `development/simulator/README.md`
- the tests `BusinessCockpitConfigurationTest#anAddressWithThePathOfTheApiIsRefused`,
  `#anAddressWithAPathOfItsOwnIsRead` and `RestTransportTest#thePathOfTheApiFollowsThePathOfTheAddress`

### 112. The dev shell simulator describes what only it answers in an OpenAPI file of its own, and answers the user signed in like the cockpit - the path of the official GUI API changed by decision 114

#### What was found

The simulator answered `/simulator-api/usertask/{userTaskId}/report` and `/dev-shell/user/**`, but
no OpenAPI file described them. So a test of a workflow module read the report with a call written
by hand, and a dev shell did the same for the users. It also did not answer
`GET /official-api/v1/app/current-user` and the notification settings of the official GUI API. A
workflow module which asks the cockpit who is signed in, for example to answer 409 for a task
another user claimed, got 404 from the simulator.

#### The decision

1. `apis/dev-shell-simulator-api/openapi/dev-shell-simulator-api.yaml` describes every path only the
   simulator answers, each written in full, so a client takes the address of the simulator as its
   base address. The file also names the parts of the BPMS API and the official GUI API the
   simulator answers.
2. `dev-shell-simulator-api-server` holds the generated Spring interfaces, and the controllers of the
   simulator implement them. `dev-shell-simulator-api-client` holds generated Spring HTTP interfaces
   without an auto-configuration. Both jars carry the OpenAPI file at their root, so a Quarkus test
   or a TypeScript dev shell generates a client of its own from the published artifact.
3. The simulator answers `GET /official-api/v1/app/current-user` as the cockpit answers
   `/gui/api/v1/app/current-user`: the user with all groups, completed by the group hierarchies of
   all registered workflow modules, and 200 without a body if nobody is signed in. A group is shown
   by its id, as in the module `container`.
4. The simulator answers `/official-api/v1/notifications/**`. It offers no medium, because it sends
   nothing. A recipient setting for any medium gets 404. It keeps the notification configuration of
   each user in memory, and every path needs a user signed in, otherwise 401.
5. `POST /dev-shell/user/{userId}` for an unknown user answers 404 instead of failing with 500.

Decision 94 still holds. The path `/simulator-api` stays the simulator's alone.

#### What it costs

The simulator's own paths are a published contract now. A change to them is a change to the
OpenAPI file and reaches every test which uses the generated client.

#### Where it applies

- `apis/dev-shell-simulator-api`: the OpenAPI file, `server/pom.xml`, `client/pom.xml`, `README.md`
- `development/dev-shell-simulator`: `SimulatorApiController`, `UserController`, `SignedInUser`,
  `OfficialApiCurrentUserController`, `OfficialApiNotificationController`,
  `WorkflowModuleService#getGroupHierarchies`, `SecurityConfig`, `pom.xml`, `README.md`, and the
  tests `TheSimulatorKeepsWhatOrganizesAUserTaskTest`, `TheDevShellSwitchesUsersAsTheFileDescribesTest`,
  `TheSimulatorAnswersTheUserSignedInLikeTheCockpitTest`, `TheSimulatorAnswersTheNotificationSettingsTest`
- `apis/README.md`, `bom/pom.xml`, the root `pom.xml`, `UPGRADE.md`
- `skills/business-cockpit-creator/references/dev-shell.md`

The README of `apis/dev-shell-simulator-api` cites decision 94.

### 113. The cockpit and its clients need no OpenFeign and no OkHttp

This entry completes decision 107, which kept `ClientsConfigurationBase` until the clients built
with it had moved. It changes decision 1: the client of the BPMS API is generated with the library
`native`, no longer with `feign`. It changes decision 86: the BOM imports no OpenFeign and no
OkHttp. It changes the reason decision 14 gives for the gone key `rest.log`: the logger is now
`io.vanillabp.cockpit.extension.transport.RestTransport`, not `...bpms.api.v1_1.BpmsApi`. Decision
109 describes `ClientsConfigurationBase`, which is gone. The move to clients generated from the
specifications is done before 1.0 with all its consequences, so no derived cockpit has to make it
a second time.

#### What was found

The cockpit application itself used neither OpenFeign nor OkHttp. They were there for three things:
the generated client of the BPMS API and the REST transport of the extensions built on it, the
older REST client of `support` (`ClientsConfigurationBase` and its package), and the simulator,
which used that older client. Because of them the root POM and `business-cockpit-bom` imported the
BOMs of OpenFeign and OkHttp before the Spring BOMs, and every derived cockpit had to take the same
order.

#### The decision

- `bpms-api-client` is generated by the generator `java` with the library `native`. It sends with
  the JDK's own `java.net.http.HttpClient` and brings no HTTP library. The messages keep their
  package and names.
- The REST transport of `extensions-commons/core` builds that client. `RestClientSetup` builds the
  JDK's client: HTTP/1.1 like version 1, the timeouts of version 1 where nothing is set, the proxy,
  the truststore, and for `verify-ssl: false` a trust manager which trusts everything, the host
  name included. It is an `X509ExtendedTrustManager`, because the JDK checks the host name behind a
  plain `X509TrustManager` and its `HttpClient` has no other switch. The login for the proxy and
  the basic authentication or the bearer token go into the headers of each request. `OAuthTokens`
  fetches its token with the same client. The keys, the messages and what an answer means for the
  outbox entry stay as they were. An answer which never came is repeated with a message which says
  so.
- The package `io.vanillabp.cockpit.support.rest.adapter` is removed, in `support/core`
  (`TlsTruststoreUtil`, `ApiVersionAware`) as well as in `support/spring-boot`. REST clients of
  modules are HTTP service clients (decision 107).
- The simulator generates an HTTP service client of the BPMS API: the interface only, with the
  messages of `bpms-api-server`, because `bpms-api-client` carries classes of the same names and
  the simulator already has the server classes through the dev-shell simulator. Its keys are an
  HTTP service group below `business-cockpit`, and `HttpServiceApiPath` adds the path of the API
  from the server URL of the OpenAPI file. `application.business-cockpit.*` is gone.
- The root POM and `bom/pom.xml` import neither `feign-bom` nor `okhttp-bom`. Only tests use
  OkHttp, as `mockwebserver3` and `okhttp-tls`. The root POM names their version, which wins over
  the OkHttp 4 another imported BOM still names. `business-cockpit-bom` does not name them.

#### What it costs

A workflow module which wants OpenFeign or OkHttp for clients of its own names them in its own POM.
The adapter repositories `business-cockpit-*` name neither and import no BOM of the cockpit, so
they need no change. They got OpenFeign and OkHttp only through `extensions-commons` and
`bpms-api-client`, and lose them with this change.

#### Where it applies

- `UPGRADE.md`, the sections "`ClientsConfigurationBase` is gone: REST clients are HTTP service
  clients" and "The client of the BPMS API sends with the JDK's `HttpClient`"
- `support/README.md` (section REST clients), `support/core/README.md`,
  `support/spring-boot/README.md`, `bom/README.md`, `apis/bpms-api/README.md`,
  `development/simulator/README.md`
- `pom.xml`, the comment on `mockwebserver3`; `apis/bpms-api/client/pom.xml`, the comment on the
  dependencies
- `extensions-commons/core/.../transport/RestClientSetup.java`, `RestTransport.java`,
  `OAuthTokens.java`; `.../config/ConfigurationKeyCheck.java`, the gone key `rest.log`
- `development/simulator/.../config/ClientsConfiguration.java`
- the wiki pages `Building-a-custom-Business-Cockpit` (the BOMs) and `Connecting-a-workflow-module`
  (the older package)
- the tests `RestClientSetupTest`, `RestTransportTest#anUnreachableServerHasTheReportRepeated`,
  `ConfigurationKeyCheckTest#aKeyOfVersionOneSaysWhatBecameOfIt` and
  `TheClientReportsToTheCockpitTest` in the simulator

### 114. Each system a simulator plays gets a prefix of its own, and the path of the original goes below it

This entry changes decision 112, which put the official GUI API of the dev shell simulator at
`/official-api/v1`.

#### What was found

The cockpit answers the official GUI API at `/gui/api/v1`, the server URL of its OpenAPI file. The
dev shell simulator and the simulator of `development/simulator` answered it at `/official-api/v1`.
Since decision 110 the generated client adds `/gui/api/v1` to its `base-url` itself. A workflow
module whose client points at a simulator asked for `/official-api/v1/gui/api/v1/...` and got 404.
Its tests built the client by hand instead of setting one key, and so got a different result than
against the real cockpit.

Answering at `/gui/api/v1`, exactly as the cockpit does, would have fixed the path but not the
next case: a simulator may play other systems too, and the paths of two originals can collide.

#### The decision

- Each system a simulator plays gets a path prefix of its own, and below it the path the original
  answers. The prefix of the cockpit's official GUI API is `/official-api`. So both simulators
  answer it at `/official-api/gui/api/v1`.
- A workflow module points its client at a simulator by its address only:
  `spring.http.serviceclient.official-gui-api.base-url=http://localhost:8079/official-api`, or the
  same value in a group or prefix of its own. The client adds `/gui/api/v1`, as it does for the
  cockpit.
- `/official-api/v1` is gone, without an alias. One path, as in the cockpit.
- The BPMS API keeps `/bpms/api/v1_1` without a prefix. A workflow module reports to a simulator
  as it reports to the cockpit, so `vanillabp.cockpit.rest.base-url` stays the bare address of the
  simulator. The simulator's own paths, `/simulator-api` and `/dev-shell`, are no system it plays
  and keep their paths.

#### What it costs

The paths of a simulator are not exactly those of the original, because each has the prefix in
front. A dev shell and the proxy of its dev server name `/official-api/gui/api/v1` instead of
`/official-api/v1`, and a test or a page which wrote the old path by hand changes it.

#### Where it applies

- `development/dev-shell-simulator`: `OfficialApiTaskController`, `OfficialApiWorkflowController`,
  `OfficialApiCurrentUserController`, `OfficialApiNotificationController`, `SecurityConfig`,
  `README.md`, `pom.xml`, and the test `AGeneratedClientReachesTheSimulatorByItsAddressTest`
- `development/simulator`: `OfficialTasklistApiController`, `OfficialWorkflowlistApiController`,
  `README.md`
- `apis/dev-shell-simulator-api`: the description of the OpenAPI file and `README.md`
- `skills/business-cockpit-creator/references/dev-shell.md`
- `UPGRADE.md`

### 115. Giving back a task which another user claimed answers 400, and the refusals of claim and unclaim say why

#### What was missing

`PATCH /usertask/{id}/claim?unclaim=true` and its list form give a task back only if the user who
asks is its assignee. For a task another user had claimed, nothing changed, and the answer was still
`200 OK`. A user interface could not tell whether its action worked.

#### The decision

Giving back a task which another user claimed is refused with `400 Bad Request`, and nothing is
written. The list form is all or nothing, like for an ended task: if another user claimed one of the
tasks the user may see, none of them is given back. A task without an assignee still answers `200`,
because the caller gets what they asked for.

The answers come in this order:

- `404 Not Found`: the user may not see the task, or it does not exist. A list leaves such ids out.
- `409 Conflict`: the task has ended.
- `400 Bad Request`: another user claimed the task.

The `400` and the `409` of claim and unclaim carry a plain text body which says why. By convention
the status alone would be enough, but the user interface can show the text. The text names no other
user.

The forms of a workflow module answer a task another user claimed with `409`, see decision 105. That
stays. The two APIs answer different questions, and the documentation names the difference: a form
refuses an answer for a task the user does not hold, which is a conflict of two users; giving back a
task the user does not hold is a request which cannot work.

#### Where it applies

- `UserTaskClaimedByAnotherUserException` and both `unclaimTask` methods of `UserTaskService` in
  `business-cockpit`
- `claimTask`, `claimTasks` and the class javadoc of `AbstractUserTaskListGuiApiController`
- the responses of both claim paths in `apis/official-gui-api/openapi/v1.yaml`
- the test `GivingBackSomebodyElsesTaskIsRefusedTest` in `container`
- `UPGRADE.md`: "Giving back somebody else's task answers 400"
- the wiki page `GUI-API.md` (or the page which describes claim and unclaim), see the wiki branch
- the skill `business-cockpit-creator`: `references/rough-edges.md`, `references/gui-api.md` and
  `references/reference-1.0.0.md` (the ACT item on unclaim), applied on the branch of that skill

The javadoc of `UserTaskClaimedByAnotherUserException` cites this decision.

### 116. Nobody can claim, give back, assign or unassign a suspended task, and the GUI API answers 409 with a reason

#### What was missing

A user task is suspended while its process instance is suspended: `suspendedAt` is set and
`endedAt` is not. The GUI API refused changes only for an ended task. Claim, unclaim, assign and
unassign went through for a suspended task, and only the BPMS refused to complete it later. A user
interface had to lock the actions itself, and a script or another user interface could still change
who works on the task.

#### The decision

Claim, unclaim, assign (which proposes a person as candidate) and unassign (which takes a candidate
off) answer `409 Conflict` for a suspended task, and nothing is written. The list forms are all or
nothing, like for an ended task: if one of the tasks the user may see is suspended, none of them is
changed. The cockpit uses the same mechanism as for an ended task: `UserTaskService` checks the task
it read, and `UserTaskSuspendedException` becomes the answer in `AbstractUserTaskListGuiApiController`.

The answers come in this order:

- `404 Not Found`: the user may not see the task, or it does not exist. A list leaves such ids out.
- `409 Conflict`: the task has ended.
- `409 Conflict`: the task is suspended.
- `400 Bad Request`: another user claimed the task, for unclaim only.

Every `409` of claim, unclaim, assign and unassign carries a plain text body which says why, like
the refusals of claim and unclaim already do. The body names no user. The `409` of assign and
unassign for an ended task had no body before and gets one as well, so all four actions answer the
same way.

Setting the follow-up date, writing the note and marking as read or unread stay allowed for a
suspended task. They help the users to organize their work and do not move the task on.

A change which reads the task and saves it whole is made again if a report came in between, so it
sees a suspension stored in the meantime and is refused. Giving back is one update which writes only
a task that is not suspended and has not ended. If it matches nothing, the task is read again and
checked again, so the user learns why nothing changed.

#### Where it applies

- `UserTaskSuspendedException`, `refuseIfSuspended` and the claim, unclaim, assign and unassign
  methods of `UserTaskService` in `business-cockpit`
- `claimTask`, `claimTasks`, `assignTask`, `assignTasks`, `refused` and the class javadoc of
  `AbstractUserTaskListGuiApiController`
- the responses of `/usertask/claim`, `/usertask/{userTaskId}/claim`, `/usertask/assign` and
  `/usertask/{userTaskId}/assign` in `apis/official-gui-api/openapi/v1.yaml`
- the tests `ASuspendedTaskRefusesWorkOnItTest` in `container` and
  `AChangeInTheGuiAndAReportAtTheSameTimeTest` in `business-cockpit`
- `UPGRADE.md`: "Nobody can work on a suspended task through the GUI API"
- the wiki page `Security.md` (the section about claiming, giving back and the order of the
  answers), see the wiki branch
- the skill `business-cockpit-creator`: the sentence "the server would accept them" in
  `references/gui-api.md` and `references/behaviour.md`, and `references/rough-edges.md`, changed
  on the branch of that skill

The javadoc of `UserTaskSuspendedException` cites this decision.

### 117. The module `container` logs a person in by OpenID Connect at the simulator, and the login still ends in the JWT cookie

Decided on 2026-11-11 by the maintainer: OpenID Connect comes into `container` before 1.0, and the
token stays the cockpit's own JWT in a cookie. Moving to the mechanisms of Spring Boot, with a
resource server and the token in a header, changes what an upgrade costs, so it comes after 1.0.
The questions below took their defaults.

#### What was there

Decision 76 moved the login out of the library into `container`. There it asked for HTTP basic,
and every user had the password `test`. That is a login nobody runs in production. A real cockpit
logs in at an identity provider, and `container` did not show how. The wiki showed an
`oauth2Login` chain, and no test proved it. It did not work: the line which should write the
login into the JWT cookie had no effect, see below.

#### The decision

1. The simulator of `development/simulator` plays the OpenID Connect provider. It is Spring
   Authorization Server, which is a module of Spring Security since version 7. Its persons are the
   users of `dev-shell-simulator.users`, and each logs in with `test` at a login form. The
   provider lives in the simulator and not in the dev-shell simulator, because every workflow
   module needs the dev-shell simulator but not every project has OpenID Connect (decision of the
   maintainer on 2026-10-29). The cockpit already loads its users from the simulator, so a
   developer starts no process more than before.
2. The profile `local` of `container` logs in with `oauth2Login` at the simulator. The endpoints
   of the provider are named one by one, without `issuer-uri`. With an issuer, Spring Boot asks the
   provider while the application starts, and the cockpit would depend on the start order.
3. HTTP basic stays, as the profile `basic-auth`. The integration tests use it, a script can use
   it, and a developer who runs only the dev-shell simulator needs it. The two chains are nested
   configurations of `GuiSecurityConfiguration`, each with the bean name `guiHttpSecurity`, and the
   profile decides which one exists.
4. The login ends in the JWT cookie `bc`, through `JwtSecurityContextRepository`. The token is the
   same as with HTTP basic. Its subject is the claim `sub` of the provider, which is the id of the
   user in `dev-shell-simulator.users`, so the user directory knows the user by it (decision 87).

#### What the reference project taught

An application built on an older cockpit logged in the same way: a simulator derived from the
dev-shell simulator played the provider, and the cockpit logged in with `oauth2Login` and kept the
login in its own cookie. Four details come from there or turned up while building this:

- The simulator ends its session once it has issued the code. So the next login asks for a user
  name and a password again. A developer can switch to another user, and a logout at the cockpit is
  not undone by a session still open at the provider.
- The simulator names its session cookie `SIMULATOR_SESSION`. A browser sends a cookie to every
  port of a host. With the default `JSESSIONID`, the login at port 8079 replaced the session cookie
  in which the cockpit at port 8080 keeps the login it started, and the cockpit could not finish
  it.
- A request to the GUI API or the BPMS API without a login gets 401, and only a page gets the
  redirect to the provider. A `fetch` of a user interface or a BPMS adapter would follow the
  redirect and fail at the provider.
- The cockpit sends PKCE (proof key for code exchange), although it has a client secret. Spring
  Security adds PKCE on its own only for a client without a secret, and Spring Authorization Server
  asks for it from every client by default. The current advice for OAuth is PKCE for every client.

The overview of rights of the reference project is decision 99 and needs nothing here.

#### `securityContextRepository` of `oauth2Login` has no effect

`oauth2Login(login -> login.securityContextRepository(repository))` looks like the way to write the
login into the cookie. Spring Security 7.1 sets that repository on the login filter, and then,
while it builds the chain, replaces it with the repository of the whole chain. That one keeps the
login in the HTTP session. The browser notices nothing. But no cookie `bc` is written, so a
workflow module behind the proxy gets no user, and `JwtRenewalFilter` has nothing to renew.

`GuiSecurityConfiguration` sets the repository with an `ObjectPostProcessor` of the
`OAuth2LoginAuthenticationFilter`. Spring Security runs it after the replacement. Setting the
repository of the whole chain with `securityContext(..)` would work as well, but then every request
decodes the cookie twice, once there and once in `PassiveJwtSecurityFilter`.

#### Where it applies

- `container/src/main/java/io/vanillabp/cockpit/security/GuiSecurityConfiguration.java`
- `container/src/main/resources/config/application-local.yaml`
- `development/simulator/src/main/java/io/vanillabp/cockpit/simulator/config/AuthorizationServerConfiguration.java`
  and the client in `development/simulator/src/main/resources/config/application.yaml`
- `container/src/test/java/io/vanillabp/cockpit/itest/ALoginAtAnOpenIdConnectProviderTest.java`,
  `container/src/test/java/io/vanillabp/cockpit/security/SecurityChainsTest.java` and
  `development/simulator/src/test/java/io/vanillabp/cockpit/simulator/config/TheSimulatorIsTheLoginProviderOfTheCockpitTest.java`
- `UPGRADE.md`, "The runnable jar logs a person in at the simulator"
- the wiki pages `Security`, `Running-the-Business-Cockpit` and `Building-a-custom-Business-Cockpit`

### 118. `support` brings the route to the nginx of a user interface on both platforms, found by the module's own file and switched on by the address

This entry adds to decisions 92 and 103, which give `support` a core and one module per platform.
The question of the story took its default: the route is not needed for 1.0, it came now so that
the Quarkus blueprints can have it.

#### What was found

A workflow module whose user interface runs in an nginx of its own needs a route in the
application which passes the files below `/<id>/` on to the nginx. The blueprints wrote that route
in the workflow module, `UserInterfaceRouteAutoConfiguration` with Spring Cloud Gateway, and said
that `support` is the place for it. Nothing in it is specific to a module but its id. Quarkus had
no such route, so there was no nginx variant of a Quarkus application.

#### The decision

- `support/core` gets `UserInterfaceRoutes` and `UserInterfaceRoute` in the package
  `io.vanillabp.cockpit.support.userinterface`. They find the workflow modules by their file
  `META-INF/workflow-module`, the one VanillaBP reads, read the key `<id>.user-interface.address`
  of each, and say which paths the route takes. So both platforms read the same key, take the same
  requests and say the same words.
- The key is the one the blueprints had. A workflow module needs no class and no key for its route:
  the application sets the address, and only then is there a route. Only the scheme, the host and
  the port count.
- The route takes every GET below `/<id>/`, but not the API below `/<id>/api/` and not a path with
  a dot segment or an encoded dot, slash or backslash, which could leave `/<id>/` on the nginx. The
  path and the query stay as they are. It runs behind the security of the application.
- On Spring Boot, `UserInterfaceRouteAutoConfiguration` of `support/spring-boot` registers one
  route of Spring Cloud Gateway per module, as the bean `<id>-user-interface`. The gateway is an
  optional dependency: the application adds `spring-cloud-starter-gateway-server-webmvc`. A bean of
  that name which the module still brings wins, and the log says so, so a module can move at its
  own pace.
- On Quarkus, `UserInterfaceRoutesOnQuarkus` of `support/quarkus` adds a route of Vert.x when
  Quarkus hands out its router, a plain bean found in the Jandex index, no extension. It passes the
  request on with `vertx-http-proxy`, an optional dependency the application adds, whose version
  the Quarkus BOM names. The route comes after the security of Quarkus and before Quarkus REST and
  the files of the jars. The nginx gets the `Host` of the address, as Spring Cloud Gateway sends it.
- The start ends, with every problem in one `UserInterfaceRoutesMisconfigured`, for an address
  which is no address or has a user, a path, a query or a fragment, for a key which names a
  workflow module the application does not have, and for an address without the library.

#### What it costs

An application adds a library for the route, on each platform its own. A key ending in
`.user-interface.address` is taken for the address of a workflow module, so an application cannot
use such a key for something else.

Spring Cloud Gateway sets `spring.http.clients.redirects` to `dont-follow` unless the application
sets it, and hands a request factory built with it to every `RestClient`. The addendum below keeps
the HTTP service groups of `support` out of that. The other tests of `support/spring-boot` run
without the gateway, and the tests of the route run in a Surefire execution of their own.

#### Where it applies

- `support/core`: `UserInterfaceRoute`, `UserInterfaceRoutes`, `UserInterfaceRoutesMisconfigured`,
  their tests and `README.md`
- `support/spring-boot`: `UserInterfaceRouteAutoConfiguration`, `UserInterfaceRouteRegistrar`,
  `GatewayRoute`, `UserInterfaceRoutesMisconfiguredFailureAnalyzer`, the files below
  `META-INF`, the `pom.xml` with the optional gateway and the second Surefire execution,
  `TheUserInterfaceComesFromTheNginxTest`, `TheKeysOfTheRouteAreCheckedTest`, the test resources
  `META-INF/workflow-module` and `META-INF/resources/loan-approval/bc-manifest.json`, and
  `README.md`
- `support/quarkus`: `UserInterfaceRoutesOnQuarkus`, `VertxProxyRoute`, the `pom.xml` with the
  optional `vertx-http-proxy`, `TheUserInterfaceComesFromTheNginxTest`,
  `AWrongRouteKeyEndsTheStartTest`, `EchoingNginx` and `README.md`
- `support/quarkus-it`: `AModuleWithItsUserInterfaceInAnNginxTest`, `TheUserInterfaceInAnNginx`,
  `ModuleApi`, `EchoingNginx`, `META-INF/workflow-module`, the `pom.xml` and `README.md`
- `support/README.md`, section "The user interface from an nginx", and the root `README.md`
- the wiki page Connecting-a-workflow-module

**Addendum (decided by the maintainer on 2026-11-19):** the HTTP clients of `support` always follow
redirects, whatever `spring.http.clients.redirects` says for all clients, so the `dont-follow` of
Spring Cloud Gateway does not reach them. Only the group's own `redirects` key changes it. The
gateway did more than set the key: its `RestClientCustomizer` hands Spring Boot's request factory,
built from `spring.http.clients.*`, to every client, and the customizers run after
`HttpServiceClientConventions`. So a group lost its timeouts, TLS, proxy and pool as well. The new
configurer `RequestFactoryAfterTheCustomizers`, order 1, puts the factory the keys built back right
after the customizers. A `RestClientCustomizer` of the application no longer changes the request
factory of a group; a `RestClientHttpServiceGroupConfigurer` still does. The routes of the gateway
pass redirects on as before. The application's own other clients keep the gateway's default. On
Quarkus nothing changes: `RestClients` reads only the keys at its prefix, and `redirects` defaults
to following there already. It applies in `HttpServiceClientConventions`,
`RequestFactoryAfterTheCustomizers`, `HttpServiceClientConventionsAutoConfiguration`,
`SupportClientsFollowRedirectsNextToTheGatewayTest` and the sections "The user interface from an
nginx", "The keys of a group" and "Changing more" of `support/README.md`.

**Addendum (story 1906, 2026-11-19):** the route on Quarkus leaves out the headers of the
connection to the nginx from its answer: `Connection`, `Keep-Alive`, `Proxy-Connection`,
`Proxy-Authenticate`, `TE`, `Trailer`, `Transfer-Encoding`, `Upgrade` and every header `Connection`
names (RFC 9110, section 7.6.1). `vertx-http-proxy` passed nginx's `Connection: keep-alive` on.
Quarkus accepts HTTP/2 without TLS (h2c), and in HTTP/2 such a header makes the answer malformed
(RFC 9113, section 8.2.2): the JDK's `HttpClient` of Java 25 refuses it with "Prohibited header name
'connection'", and a browser with HTTP/2 over TLS would be hit as well. Spring Cloud Gateway leaves
these headers out on its own, so Spring Boot is unchanged. The `IllegalStateException` in
`HttpClientRequestImpl.write` which came with it is a consequence of the refused answer and is gone
with the fix. It applies in `VertxProxyRoute`, `EchoingNginx`, `TheUserInterfaceComesFromTheNginxTest`
and the section "The user interface from an nginx" of `support/README.md`.

### 119. A Quarkus workflow module logs the users of its tests in with `TestLogin`, and a login of its own lives next to the cockpit's cookie

This entry adds to decisions 104 and 106, which gave the Quarkus module of `support` its check of
the cockpit's login token.

#### What was found

A test of a Quarkus workflow module which calls the beans of the module as different users sets the
user with `TestIdentityAssociation` of `quarkus-test-security`. That takes the identity as it is.
Quarkus brings the permission checkers of a module (`@PermissionChecker`) to an identity through a
`SecurityIdentityAugmentor`, which a login runs and `TestIdentityAssociation` does not. So every
check of a permission refused the call, and each module test with permission checkers ran the
augmentors in a loop of its own.

A blueprint with HTTP basic authentication switched the check of the cockpit's token off with
`business-cockpit.jwt.enabled=false`, because it was not clear whether the two logins work side by
side.

#### The decision

- A new module `support/quarkus-test`, published as
  `io.vanillabp.businesscockpit:business-cockpit-quarkus-support-test`, holds
  `io.vanillabp.cockpit.support.test.TestLogin`. It is an artifact of its own and not a test jar of
  `support/quarkus`, so a module gets the helper and nothing of the tests of `support`. It is a plain
  jar with a Jandex index and brings `quarkus-test-security`. A workflow module adds it in test
  scope.
- `TestLogin.logIn(user, roles...)` builds the identity, runs every augmentor of the application on
  it, the one with the highest priority first, and sets it. `logOut()` takes it away. The roles are
  the ones the test names. The `GroupResolver` of the cockpit's login is not applied, because a
  login of the application's own does not apply it either.
- `TestIdentityAssociation` keeps one user for the whole application, so the user of a test holds
  for a request over HTTP without a login of its own as well. The documentation says to log out
  after each test.
- A login of the module's own and the check of the cockpit's token work side by side. The check is
  passive, so a request without the cookie goes on to the other login. Such a module keeps the
  secret and the directory. `business-cockpit.jwt.enabled=false` is only for a module which does
  not read the cockpit's token at all.

#### What it costs

One more artifact is published. A test which forgets to log out leaves its user to the next test
class.

#### Where it applies

- `support/quarkus-test`, new: `TestLogin`, the `pom.xml` and `README.md`
- `support/pom.xml`, `bom/pom.xml`, `bom/README.md`, `test-coverage-report/support/quarkus/pom.xml`
  and `test-coverage-report/README.md`
- `support/quarkus-it`: `ATestLogsAUserInTest`, `RiskAssessment`, `AuditorsOfTheTests`,
  `ALoginOfItsOwnNextToTheCookieTest`, `ALoginOfItsOwnNextToTheCookie`, the `pom.xml` with
  `quarkus-elytron-security-properties-file` and the test artifact, and `README.md`
- `support/quarkus/README.md`, section "The Quarkus extensions it needs", `support/README.md` and
  the root `README.md`
- the wiki page Connecting-a-workflow-module, section "On Quarkus"

### 120. The extension depends on the extension SPI alone

This changes decision 2 and decision 43. `extensions-commons/core` no longer sees
`migration-adapter`, and the constant decision 43 names is now `PhaseTwoOutbox.BLOCKED_ENTRIES_GUIDE`
instead of `PhaseTwoOutboxProperties.BLOCKED_ENTRIES_GUIDE`. `adapter-platform-integration` made the
same change on its side.

Decision 2 let the neutral half see the two SPI artifacts of VanillaBP and the platform-neutral core,
`migration-adapter`. The extension took five types from the core: `MigrationAdapterProperties` for
the configured adapters and workflow modules, `PhaseTwoOutboxResolver` and
`TransactionRunnerResolver` for the store and the transaction of a workflow aggregate,
`PhaseTwoOutboxProperties` for one constant, and through them the whole core on its compile path.
None of these types was a promise of the platform, and each could change with any change of the
core.

The platform now offers all of it in its SPI artifacts:

- `VanillaBpSettings` in `io.vanillabp.integration.extension.spi.settings` answers the adapter ids
  and their types, `adapterIdsOfType`, the prioritized adapters, the workflow module ids and the
  root `PREFIX`. Both platforms publish their bound configuration under this type, too. The
  extension reads it there and no longer reads `MigrationAdapterProperties`.
- `PhaseTwoOutboxResolver`, `TransactionRunnerResolver` and `TaskDeliveryLogResolver` are interfaces
  of `io.vanillabp.integration.extension.spi.resolver`.
- `BLOCKED_ENTRIES_GUIDE` is a constant of `PhaseTwoOutbox` in the integration SPI. It is still the
  same address the platform's own ERROR lines use.

So every module of `extensions-commons` names `vanillabp-extension-spi` (and, where it uses its
types directly, `vanillabp-integration-spi`) and nothing else of VanillaBP in a scope an application
gets. `migration-adapter`, `vanillabp-adapter-spi`, `vanillabp-spring-boot-integration` and
`vanillabp-quarkus-integration` are test dependencies only. A test may build the configuration the
way a platform binds it, and a test may play an adapter. Nothing of that reaches an application.

An enforcer rule in `extensions-commons/pom.xml` holds this for every module below it. It bans the
four artifacts in the scopes `compile`, `provided` and `runtime`, also when they arrive through
another dependency. It is the rule of the platform's sample extensions, narrowed to these scopes,
because unlike the samples these modules have tests which boot a platform.

The tests which boot an application now inject `VanillaBpSettings` instead of
`MigrationAdapterProperties`. So they also show that both platforms publish the bean under that
type.

**Addendum:** the enforcer rule moved from `extensions-commons/pom.xml` into the `pluginManagement`
of the root `pom.xml`. Each module of `extensions-commons` switches it on by naming the plugin:
`core`, `test-support`, `spring-boot` and `quarkus`, whose `runtime` and `deployment` inherit it.
The reason is decision 140: each module now has the parent of its platform, or `parents/shared`, as
its parent, so the modules of `extensions-commons` share no parent below the root any more, and
`extensions-commons/pom.xml` only lists them. The banned artifacts, the scopes and the message are
the same.

### 121. The cockpit refuses a registration it cannot route, and the startup passes over a stored one

#### What was found

The cockpit built the route of a workflow module from a registration after it had stored it, and
it read a stored group hierarchy as it was. A registration is now checked before anything of it is
stored, and the cockpit starts even if a stored registration cannot be routed.

#### The decision

1. The id of a workflow module is a plain segment of a path. It holds only letters, digits, `-`,
   `_`, `.` and `~`, the characters a URI never has to encode, and it is not made of dots only.
2. The `uri` of a registration is an absolute `http` or `https` URI with a host.
3. A registration which breaks 1 or 2 is refused before anything is stored. Both versions of the
   BPMS API answer `400 Bad Request` with a plain text body which names the field. Over Kafka the
   registration is dropped, and an error in the log names the module and the reason.
4. In the group hierarchy of a registration, an entry without a group and two entries for one group
   are refused the same way. A target which is `null` is dropped, and an entry without targets has
   none.
5. The route of a module is built before it replaces the one before. A route which cannot be built
   changes nothing.
6. At startup a stored module which cannot be routed is passed over, with an error in the log. The
   cockpit starts, and the module gets its route when it registers again with valid values. A stored
   hierarchy is read as far as it can be: targets which are `null` and entries without a group are
   dropped, and two entries for one group are joined.
7. The extension checks rules 1 and 2 when the workflow module starts, so a wrong value stops the
   module and not the cockpit.

#### What follows

- A workflow module whose id has any other character, a `:` or a space for example, cannot report
  to the cockpit any more, although some of these ids could be routed before. The list of allowed
  characters is short on purpose: such an id reads the same in a path, in a URL the browser builds
  and in the log, with nothing to encode.

#### Where it applies

- `business-cockpit`: `WhatARegistrationMustSay`, `WorkflowModuleService`,
  `MicroserviceProxyRegistry`, both `BpmsApiController` classes and `KafkaWorkflowModuleController`
- `extensions-commons/core`: `BusinessCockpitConfiguration`
- the wiki pages "Connecting a workflow module" and "Configuration"

### 122. Addendum to decision 91: a login is not renewed once the directory does not know its user any more

This entry adds to decision 91. It also changes point 3 of decision 87 and point 6 of decision 90
for the renewal of a login. The rest of these entries stays as it is.

#### What was found

Decision 91 said that a locked account ends earlier than a change of its groups. The cockpit renews
its own login token from the claims of the old one, without asking the identity provider or the
directory, so this held for the groups only. Decisions 87 and 90 describe the renewal the same way.

#### The decision

1. A login is not renewed once the directory does not know its user any more, although it knew the
   user before. The login then ends when its token expires, at most
   `business-cockpit.jwt.cookie.expires-duration` later, twelve hours by default.
2. The token remembers whether the directory knew the user. The login and every renewal which finds
   the user in the directory write the claim `known_to_directory` with the value `true`. A token of
   an older version gets the claim at its first renewal.
3. `business-cockpit.jwt.cookie.unknown-user-renewal` chooses the behaviour:
   - `refuse-if-known-before`, the default: as in point 1. A user the directory never knew keeps
     the login and is renewed as before. This is the case of an application whose directory does
     not know the users by the id of the login, for example because it is not set up yet. Such an
     application keeps working, and the log warns about every unknown user, as decision 87 says.
   - `refuse`: no login of a user the directory does not know is renewed, whether it knew the user
     before or not.
   - `allow`: the behaviour before this entry. Every login is renewed up to `max-login-duration`.
4. The renewal asks no system of its own. It uses the answer of `getUser` which the request asked
   for anyway. So how fast a removed user is noticed depends on the cache of the directory. With the
   directories the cockpit brings and their defaults, the directory notices it at most 14 hours
   later, or at the clearing at 2 a.m. if that comes first. With the twelve hours of the last token,
   a removed user is logged out at most 26 hours after the change, usually on the next day. For a
   user who must go at once, operations empty the cache with the actuator endpoint
   `userdirectorycache`. Then the login ends at most `expires-duration` later.
5. A disabled user in Keycloak counts as unknown, as decision 90 says. For LDAP a user counts as
   unknown only when its entry is gone, or is no longer found below `user-search-base`. The LDAP
   directory reads no attribute which marks a locked account.
6. There is no list of single tokens which are not valid any more. A token which was handed out
   stays valid until it expires, at the cockpit and at every workflow module which checks it with
   the same key. Only a new key ends all logins at once.

#### What follows

- Only the cockpit renews tokens, so only the cockpit reads the key. A workflow module checks the
  token and never renews it. On Quarkus the key is refused with the other keys which say how the
  cookie is written.
- An application which builds its own `JwtMapper` gets the behaviour if its authentication keeps
  the user the directory gave, as `JwtAuthenticationTokenMapper` does. If it does not, every user
  counts as unknown, and the default renews as before.
- The wiki page Security says how fast a removed user is logged out.

### 123. Addendum to decision 91: the chains of `container` refuse `/actuator`, and an application which exposes an endpoint writes a chain for it

This entry adds to decision 91. It replaces the first point of its "What follows". The rest of
decision 91 stays as it is.

#### What was found

Decision 91 said that the two security chains of the cockpit do not cover `/actuator`. The GUI chain
of `container` takes every request which no other chain takes, so it covers `/actuator/**` as well.
A management port of its own does not change that, because Spring Boot uses the security filter of
the application on the management side too.

#### The decision

1. The GUI chain of `container` refuses `/actuator/**` to every user, with `denyAll()` before
   `anyRequest()`. The chain of the derived cockpit in the tests and the chains the skill
   `business-cockpit-creator` writes do the same.
2. An application which exposes an actuator endpoint writes a security chain of its own with
   `securityMatcher("/actuator/**")` and an order below 99, the order of the GUI chain, and lets
   only operations in. This holds for a management port of its own as well.
3. The library brings no chain and does not change. `container` brings no Actuator, so nothing
   changes for it until an application adds Actuator.

#### What follows

- The wiki page Security shows such a chain for operations.
- The rule `BE-005` of the skill names the refusal of `/actuator/**`.

### 124. The GUI API reads a body of at most 1 MB, a note of at most 10,000 characters and at most 1,000 ids per request

Every request of the GUI API comes from a browser, and a browser sends small bodies: a list request,
a note, a setting, a list of ids. A note is stored in every entry a request names, and every list
answer carries it. So the cockpit ships limits, and an application can change the ones which are
settings.

#### Which limits

- A request body to `/gui/api/*` holds at most 1 MB. The key
  `business-cockpit.gui-api.max-request-body-size` changes it. A larger body answers 413 with a text
  which names the limit. A body which says its length is refused before it is read. A body sent in
  chunks is counted while it is read.
- The text of a note holds at most 10,000 characters. A longer text answers 400.
- A request which changes several entries at once, like the note of several cases or the claim of
  several user tasks, names at most 1,000 of them. A longer list answers 400.
- Jackson reads a string of at most 10,000,000 characters from any JSON body, the reports of the
  BPMS API included. The cockpit sets Spring Boot's key
  `spring.jackson.factory.constraints.read.max-string-length` to this value when the application does
  not set it. Jackson's own default is ten times as long.

The note and the list of ids are limited in the OpenAPI document of the GUI API (`maxLength`,
`maxItems`), so a generated client and the bean validation of the server know the same numbers. They
are no settings, because a user interface has to know them as well.

The size of a page, `pageSize` and `size`, stays without a limit, see decision 55.

#### Why the body limit is not a setting of the server

Neither Tomcat nor Spring limits the body of a JSON request by itself. A limit of the server would
hold for the BPMS API as well, and the reports of the workflow modules can carry more business data
than 1 MB. So the limit is a servlet filter for the paths of the GUI API only.

#### What this changes in decision 74

Decision 74 says the settings of a user have no limit of the cockpit, only the 16 MB of MongoDB.
That is no longer true: one setting holds at most what fits into a body of 1 MB, or whatever the
application sets. The 16 MB of the whole document still hold as well, and a write which would make
the document larger still answers 413.

### 125. The field `sort` of a list request names at most five paths in 500 characters

Decision 57 limits which paths a list may be sorted by and how many sort indexes a collection may
have. It did not limit the field `sort` itself. The rule of a path checks its characters, not its
length, and the server kept every new combination it saw in memory for as long as it ran. Now both
the field and what the server remembers have a limit.

#### What the cockpit does now

- `sort` holds at most 500 characters and names at most five paths. A longer one answers 400 before
  any of its paths is looked at. The answer does not repeat the field. The OpenAPI document of the
  GUI API says the same (`maxLength: 500`).
- `SortIndexes` remembers the combinations which have their index. They are no more than the
  indexes MongoDB takes per collection. Of the combinations left without an index, because the
  limit was reached or the index could not be created, it remembers the last 1,000 only.
- A combination is remembered only once it was dealt with. A failure to read the indexes leaves it
  for the next request.

#### What this changes in decision 57

Decision 57 says the server warns once per combination which is sorted without an index of its
own. Now it warns once while the combination is among the last 1,000 of them. A combination which
was forgotten and comes back is warned about again.

### 126. A user may not write the key `_class` into the user document, and the poller reads each user on its own

Spring Data writes the key `_class` into a stored document to say which Java type it holds, and it
reads the key back to create that type. The settings of a user, the notification configuration and
the recipient configurations are free JSON a user writes into the user document, so they must
not hold that key. The notification poller now reads each user on its own, so a document which
cannot be read concerns that one user only.

#### What the cockpit does now

- The key `_class` is refused with 400: as the name of a setting, at any depth inside the value of a
  setting, as a key of the recipient configuration, and as a key of the maps of the notification
  configuration.
- The poller reads each user with the one field it needs, the notification configuration, and turns
  each document into a user on its own. A document which cannot be read leaves out that one user,
  and the poller logs a warning which names the user.
- The poller sends what waits in the outbox even when planning the changes of a cycle failed.
- A check at startup looks for documents which still hold the key in one of these fields, and logs a
  warning which names each user and field. It changes nothing, so an operator decides how to remove
  the key. A changeset was not chosen, because removing a key at any depth of free JSON cannot be
  written as one update, and a changeset which guesses wrong changes data of users for good.

#### What this changes in decision 74

Decision 74 says a value of a setting is any JSON and the cockpit does not look into it. That is no
longer quite true: the cockpit looks into the value for the key `_class` and refuses it.

### 127. An assign in the GUI API names a user the directory knows, and a report still decides who sees a task which addressed nobody

An assign now names a user the directory knows, and a later report that names somebody decides
who sees a task which addressed nobody. An assign through the GUI API makes a person a candidate of
a user task, and a candidate should be somebody who can see and work on the task.

#### What the cockpit does now

- An assign asks the user directory (`UserDirectoryService.getUser`) whether it knows the id. An id
  it does not know, or no id at all, answers 400. The mapper of the application is not asked,
  because both mappers the cockpit ships turn any id into a person. An unassign is not checked, so
  a person who left the directory can still be removed.
- A task which addressed nobody and got its only candidates from an assign in the cockpit is marked
  (`UserTask.addressedByTheCockpitOnly`). Such a task still takes who sees it from the first later
  report which names somebody, as a dangling task does. The candidates of the assign are dropped
  then. A report which names nobody leaves the assign as it is. Removing the last candidate again
  makes the task dangling and clears the mark.

Ordinary assign and takeover stay as decision 54 describes them.

#### No separate check for a task visible to nobody

A task is visible to nobody only when the people it names are people nobody is. With the check of
the directory an assign always adds a person the directory knows, and taking the last candidate away
makes the task dangling again, which shows it to everybody. So the cockpit has no second check after
the change.

#### What this adds to decision 54

Decision 54 says a dangling task takes who sees it from the first later report which names
somebody. This now holds as well for a task whose only candidates came from an assign in the
cockpit while it was dangling.

### 128. A sort names at most one field which holds a list, and a write an index cannot take fails every time

Decision 57 creates an index for each new combination of sort paths. Some fields of the lists hold
a list themselves: `candidateUsers` and `candidateGroups` of a user task, `accessibleToUsers` and
`accessibleToGroups` of a workflow. MongoDB indexes at most one field which holds a list per
document in an index over several fields. Measured with MongoDB 8.2, the image the tests of this
repository use:

- On an empty collection MongoDB creates an index over `candidateUsers` and `candidateGroups`. After
  that it refuses every document which holds both fields with code 171 (`CannotIndexParallelArrays`),
  even when both lists are empty.
- On a collection which holds such a document, MongoDB refuses the index with the same code. The
  cockpit logs that and sorts without the index.
- An index over two paths into the same list, like `candidateUsers.sort,candidateUsers.id`, works.

So a sort names at most one of these fields, and a write MongoDB refuses with code 171 counts as
one which fails every time.

#### What the cockpit does now

- A sort which names two different fields which hold a list is answered with 400, before any index
  is built: `'sort' may name only one of the fields 'candidateGroups' and 'candidateUsers' at a time,
  because each of them holds a list` (for workflows `'accessibleToGroups' and 'accessibleToUsers'`).
  The text is written for a user, because the user interface shows it as it is. Several paths into
  the same field stay allowed, which is what a column of persons sends. Keys below `details.` cannot
  be known to hold a list, so for them the limit of five paths stays the only one.
- A write which MongoDB refuses with code 171 counts as one which fails every time
  (`OutcomeOfStoring`). REST answers 422 and Kafka skips the record, instead of repeating it
  without end. The reason says to drop the index whose name starts with `_sort_`. Such an index can
  still exist from before this change.

#### What stays as it was

Both lists add their default order behind the requested paths, so paging stays stable: user tasks
`dueDate`, `createdAt`, `_id`, workflows `createdAt`, `_id`. A field the request named is left out of
that addition. The index of a sort covers the requested paths and these fields, in this order.

### 129. A notification goes to a user the directory knows and who used the cockpit recently, at one mailbox - the point about queued notifications superseded by decision 138

A user gets a document in the collection `users` at the first login, and nothing deletes it. So the
document alone does not say whether the user may still read about the tasks. The user directory
says that, and the time of the last use says whether anybody still uses the account.

#### What the cockpit does now

- The poller plans a notification only for a user whom the user directory knows
  (`UserDirectoryService.getUser`) and who used the cockpit within
  `business-cockpit.notification.recipients-active-within`, 90 days by default. This holds for
  every kind of notification: a task which addresses nobody, a personal candidate, the assignee at
  the end of a task, and a group. A task which addresses nobody stays visible to every user, but
  only these users get a mail about it.
- The time of the last use is `lastLoggedIn` of the user document. Every request of a logged-in user
  refreshes it, at most once per window and node. A user who was away longer is notified again after
  the next login. A document without `lastLoggedIn` counts as not used.
- The poller asks MongoDB only for the users who were active within that time, and only for the
  notification configuration. It asks the directory once per such user and cycle, which the
  directory answers from its cache.
- The address a user sets for the mails has to be one mailbox, like `jane@example.com` or
  `Jane Doe <jane@example.com>`. A list of addresses, a group like
  `team: a@example.com, b@example.com;` and an address without a domain are refused with 400. A
  mail server delivers a group to each of its members. An address of that form which is stored
  already gets no mail. The cockpit logs a warning which names the user, and the delivery does not
  count as failed, so it is not repeated.

#### Why both checks

The directory check alone misses an account which the identity provider disabled and the directory
still returns, as LDAP does for a locked account. The time of the last use alone would keep mailing a
removed user for up to its length. Together a removed user gets no mail from the next cycle on, as
soon as the cache of the directory has noticed the change, and an account nobody uses stops after
the time set.

#### What stays as it was

- A self-set address is not confirmed by a mail to it. The user is logged in when setting it.
- A queued notification is sent with the task as it is at the time of sending. Superseded by decision 138:
  the poller checks it against the task and the recipient as they are right before it sends.
- The setting has to be a positive duration. Any other value ends the start with a message which
  names the key.

### 130. Addendum to decision 38: a value MongoDB cannot store fails every time - the `BigInteger` superseded by decision 137

This entry adds to decision 38. Its list of the failures which come back every time gets three more
kinds. The rest of decision 38 stays as it is.

#### What was found

Decision 38 counts a failure as one which comes back every time when it depends on nothing but the
document. Its list missed the failures of a value which cannot be turned into what MongoDB stores,
so such a report counted as a failure for now and was repeated.

#### The decision

These failures come back every time as well (`OutcomeOfStoring`):

- A `ConversionFailedException` of Spring. A converter refuses a value. The known case is a decimal
  number with more than the 34 digits MongoDB's `Decimal128` keeps, or with an exponent out of its
  range. A report over Kafka carries every number as a decimal, so `new BigDecimal(0.1)` is such a
  number.
- A `CodecConfigurationException` of the driver. The driver has no codec for the type of a value.
  The known case is a `BigInteger`, which Jackson makes of a whole number of a JSON body beyond the
  range of a `long`. A decimal number of a JSON body becomes a `double` and is stored rounded.
- A `BsonSerializationException` of the driver. It cannot encode the document.
  `BsonMaximumSizeExceededException`, which decision 38 lists already, is one of them.

Each of them is thrown before anything is sent. REST answers 422 and Kafka skips the record, as
decision 38 says for the other failures of this kind. The reason says that the record holds a value
MongoDB cannot store, and it does not repeat the value, because the message of a converter does.

#### What stays as it was

The cockpit does not round a number or turn a `BigInteger` into another type. Rounding would drop
digits a workflow module sent on purpose and helps for the digits only, not for the exponent. The
wiki page about reporting tells a workflow module to round such a value itself.

Superseded by decision 137 for the `BigInteger`: a whole number of up to 34 digits is stored as a
`Decimal128`. Rounding stays out.

### 131. `business-cockpit-bom` names the cockpit's own artifacts and imports only the VanillaBP BOM

This changes decision 86. Decision 86 stays for the BOM itself, its parent and what it costs, but
the BOM no longer imports `spring-boot-dependencies` and `spring-cloud-dependencies`.

#### What was found

`business-cockpit-bom` imported the BOMs of Spring Boot and Spring Cloud. So it was wrong in a
Quarkus application: the Spring versions would have won over the ones `quarkus-bom` brings. The
wiki, the README files and the upgrade skill had to tell every workflow module on Quarkus not to
import it, and to name the version of each cockpit artifact itself. `io.vanillabp:vanillabp-bom`
imports no BOM of a framework and fits both platforms. Most libraries do the same: the BOMs of
Testcontainers, Jackson and Spring Cloud do not import the Spring Boot BOM either. The application
decides which framework version it runs.

No build relies on the Spring versions of the BOM. Neither this repository (the root `pom.xml`
imports the Spring BOMs itself, and `container` inherits them), nor the five adapter repositories
`business-cockpit-*`, nor the blueprints import `business-cockpit-bom`. Only a derived cockpit
application does, as the wiki page "Building a custom Business Cockpit" and the skill
`business-cockpit-creator` describe it.

#### The decision

- `business-cockpit-bom` imports `vanillabp-bom` and names `mongodb-changesets` and every published
  artifact an application or a workflow module builds against, now with
  `official-gui-api-quarkus-client`. It imports no BOM of Spring Boot, Spring Cloud or Quarkus.
- An application chooses its framework versions itself. A derived cockpit takes
  `spring-boot-starter-parent` as its parent or imports `spring-boot-dependencies`, on the Spring
  Boot line the cockpit is built with: the version of `spring-boot-dependencies` in the root
  `pom.xml`. A workflow module on Quarkus imports `quarkus-bom`. Both import `business-cockpit-bom`
  as well.
- Spring Cloud is there for one reason: the proxy of the library under `/wm/` is
  `spring-cloud-starter-gateway-server-webmvc`. Its version lives in the root `pom.xml`, which
  imports `spring-cloud-dependencies`. The published POM of `business-cockpit` inherits that import
  from `business-cockpit-parent`, so an application gets the gateway in the version the cockpit is
  built with, without an import of its own. An application which uses Spring Cloud for something
  of its own imports `spring-cloud-dependencies` itself, in the release train which fits its Spring
  Boot.

**Addendum:** the published POMs are flattened now (`flatten-maven-plugin` in the root
`pom.xml`). The published POM of `business-cockpit` names no parent, so it inherits no import of
`spring-cloud-dependencies` any more. It names the gateway with its version written out, the
version the cockpit is built with. For an application nothing changes: it gets the gateway in the
same version, without an import of its own.

#### What it costs

A derived cockpit names one more thing: its Spring Boot parent or its import of
`spring-boot-dependencies`. Without it the starters have no version and the build stops with a
message which says so, so nobody runs on the wrong versions by accident. The version of Spring Boot
is no longer written twice in this repository: `bom/pom.xml` keeps only `version.vanillabp` and
`version.mongodb-changesets` next to the root `pom.xml`.

**Addendum:** `bom/pom.xml` keeps a third version now, `version.business-cockpit-spi-for-java`.
Decision 141 moved `spi-for-java` into a repository of its own, so the SPI no longer has the
version of this repository. The BOM still names it, because `support` brings it, and it names it
with the version of the SPI's own release. The root `pom.xml` names the same property, so like the
other two it is written twice and a change has to change both.

#### Where this is relied on

- `bom/pom.xml`, the description and the comment above `vanillabp-bom`
- `bom/README.md`
- `README.md`, the list of modules, entry `bom`
- `UPGRADE.md`, section "Your application chooses Spring Boot, the cockpit's BOM names only the
  cockpit"
- `support/quarkus/README.md` and `apis/official-gui-api/client/quarkus/README.md`, where the
  version of a Quarkus artifact comes from
- the skill `business-cockpit-creator`, `references/backend.md` (the parent pom and Gradle) and
  `references/reference-1.0.0.md` (`BE-001`, `BE-024`)
- the wiki of this repository: "Building a custom Business Cockpit", section "Setting the
  application up", and "Connecting a workflow module", section "On Quarkus"
- outside this repository: the wiki page "Migrating from version 1" of
  `adapter-platform-integration`, section 6, and the skill `vanillabp-upgrade-v1-to-v2`,
  `references/business-cockpit.md`, in the skills repository

**Addendum:** the root `pom.xml` no longer imports `spring-boot-dependencies` and
`spring-cloud-dependencies`. Both imports and the property `version.spring-boot` are now in
`parents/spring-boot/pom.xml`, the parent of every Spring Boot module, `business-cockpit` and
`container` included, as decision 140 says. So where this entry names the root `pom.xml` for the
Spring Boot line or for the version of Spring Cloud, read `parents/spring-boot/pom.xml`. A derived
cockpit takes the Spring Boot line named there. For an application nothing changes:
`business-cockpit-bom` still imports no BOM of a framework, and the published POM of
`business-cockpit` still names the gateway with its version written out.

### 132. The proxy to the workflow modules needs the login of the cockpit

This changes decision 76. Its table named `/wm/**` among the open paths. That path is no longer
open, see the addendum of decision 76.

#### What was found

The cockpit forwards every request below `/wm/<workflow-module-id>/` to the workflow module. The
security chains of `container`, and the chain the wiki page "Security" shows, opened `/wm/**` to
everybody. The idea was that each workflow module checks the login cookie itself.

That leaves the protection to every single module. A module which checks nothing, or checks
wrongly, is open to everybody who can reach the cockpit. The files of its user interface are open
anyway. So the cockpit protects the proxy itself, although the workflow module checks the login
once more.

#### The decision

- A request below `/wm/` needs the login of the cockpit, the same cookie the GUI API needs. A chain
  no longer opens `WebSecurityConfiguration.workflowModulesProxyRequestMatcher`. The constant stays,
  because a chain still needs it, see the next point.
- A request below `/wm/` without a login gets 401, also from a login by OpenID Connect, which sends
  a page to the provider. The user interface of the cockpit loads a module's manifest with `fetch`
  and its parts with `import()`. Neither can follow a redirect to the provider: the browser refuses
  the answer of another origin, and the user sees a broken module instead of a login. This is the
  rule the chains of `container` already have for the GUI API and the BPMS API. So the chain of
  `container` adds the matcher to `API_REQUEST_MATCHER`, which answers 401. A person who is not
  logged in opens a page of the cockpit first, and that page sends them to the login.
- The workflow module still checks the login itself, with the module `support`. The cockpit's check
  is a second wall, not a replacement. The groups of `getAccessibleToGroups` are still not checked
  at the proxy.
- A request below `/wm/` renews the login, like every other request with a valid cookie except the
  update stream.

#### What it costs

- An application which wrote its chains from the wiki page "Security" has to drop the matcher from
  its open paths, and should add it to the paths which get 401. Until it does, its proxy stays open
  as before. Nothing breaks.
- A script or a test which calls `/wm/` of a cockpit has to log in first, with the cookie or with
  the login of its chain.

### 133. Named candidates limit who gets a mail about a new task

A user task may name candidate groups and candidate users at the same time. Until now every member
of a candidate group got a `CREATED` mail, and each named person got a `CANDIDATE_USER` mail as
well. When the business already knows who is to work on a task, it names these people. Then only
they need a mail. For the others it is enough that the task shows up in their task list.

So a task which names at least one candidate user who is not also excluded by name sends no
`CREATED` mail to the members of its candidate groups, and none to everybody for a task which
would otherwise be visible to all. The named people get `CANDIDATE_USER` as before. A task whose
named people are all excluded is mailed to its groups as before.

Three things stay as they are. The assignee of a task which is reported as taken over still gets
`CREATED`, because the task is addressed to them in person, just like a named candidate. `FORCE`
does not lift the limit, because it overrides the users' settings and not the choice of
recipients. Users admitted as readers get no mail, which was already so.

Who sees the task in the task list does not change. Only the mails do.

The places which rely on this:

- `NotificationScanner#planCreated` and the Javadoc of `NotificationScanner`
- `NotificationScannerTest`, the tests whose names start with `namedCandidate`
- the wiki pages `Notifications` ("Who gets a mail", the summary at the top, the table of kinds and
  "What the workflow module decides") and `Reporting-workflows-and-user-tasks` (the paragraph
  about `notificationDelivery`)

### 134. A cockpit instance claims a notification before it sends it

Several cockpit instances may run against one database. One lease in `notification_poll_state`
makes sure that only one of them plans the notifications of a cycle. The instance gives the lease
back right after the planning and then sends what waits in the outbox. Another instance may start
its cycle while the first one still sends, for example to a slow mail server. Until now both read
the same open entries and both sent them, so a user got the mail twice.

So an instance now claims each entry of a bulk right before it sends the bulk. The claim is one
`findAndModify` per entry, which sets `claimedBy` and `claimedUntil` on an entry that is not sent
and has no claim, or whose claim ran out. MongoDB changes a document for one caller only, so only
one instance gets an entry. The other one skips it. Sending the entry, or failing to send it, gives
the claim back.

We chose a claim per entry over a lease which is held until the sending ends. A claim does not
depend on how long a whole cycle runs. It also cleans up after a crash: an instance which dies
while it sends leaves its claim behind, and after ten minutes another instance sends those entries.
A lease held for the whole sending would have to be made longer while a long cycle runs.

What a cycle planned earlier is still sent when the planning of the current cycle fails. The claim
changes nothing about that.

Delivery stays at least once in one case: an instance sends a mail and dies before it marks the
entry as sent. Then the claim runs out and another instance sends the mail again. A claim also has
to last longer than one bulk takes to send, or a second instance may send it again.

The fields are new and optional, so no changeset is needed. An entry stored before has no claim.

The places which rely on this:

- `NotificationPoller#drainOutbox`, `NotificationPoller#claim` and the Javadoc of
  `NotificationPoller`, with the constant `CLAIM_TTL`
- `NotificationOutboxEntry`, the fields `claimedBy` and `claimedUntil`
- `TwoCockpitInstancesSendANotificationOnceTest` and `NotificationPollerDeliveryTest`
- the wiki page `Notifications`, section "Delivery, retries and several cockpit instances"

### 135. A workflow module which names no group is hidden

A workflow module names the groups which may see it in its `WorkflowModuleDetailsProvider` bean, and
its registration carries them as `accessibleToGroups`. Until now a module without that bean, or with
an empty list, was open to everybody. It was in the module list of every user, and every user could
fetch it by its id.

That default was wrong in both directions. A module which forgot the bean showed its parts to people
who should not see them, and nothing told its developer. And a list of all users is almost never
what a module wants: its user tasks and cases are addressed to certain groups.

So the default turns around. A module whose `accessibleToGroups` is missing or empty is called
dangling, and it is hidden unless a view asks for it explicitly:

- `WorkflowModuleVisibility` has a second component, `Boolean includeDanglingWorkflowModules`. Only
  `Boolean.TRUE` lets dangling modules through. `null` counts as `false`.
- `modulesAddressedTo(user)` leaves dangling modules out, and so does the module list of `container`.
  A dangling module cannot be fetched by its id either.
- `everyWorkflowModule()` still lets every module through, dangling ones included.
- The constructor which takes only the groups stays, so a derived cockpit which builds the record
  itself keeps compiling. It leaves dangling modules out.
- The list and the request for a single module are answered from one condition in
  `WorkflowModuleService`, so the two cannot drift apart.
- The dev shell simulator uses the same rule, so a test of a workflow module against the simulator
  shows who sees the module.

A module which forgets the bean now loses its forms in the user interface, because the loader of the
user interface fetches the module by its id and gets 404. So the cockpit logs a warning when it
stores a registration without groups. The warning names the bean `WorkflowModuleDetailsProvider` as
the fix. It is logged once for each stored change and not for a registration which repeats what is
stored, so a module which starts often does not fill the log. All three ways a registration comes
in, REST version 1, REST version 1.1 and Kafka, end in the same method of `WorkflowModuleService`,
so the warning is written there.

Tasks and cases of a dangling module keep their own visibility. Only the module list changes.

The places which rely on this:

- `WorkflowModuleVisibility`, `WorkflowModuleService#getWorkflowModules`,
  `WorkflowModuleService#getWorkflowModule(WorkflowModuleVisibility, String)` and
  `WorkflowModuleService#warnIfHiddenFromEveryUser`
- the Javadoc of `GuiApiController` (workflow modules) in `container` and of
  `WorkflowModuleDetailsProvider` in `spi-for-java`
- `WorkflowModuleService` of the dev shell simulator, its README and its OpenAPI file
- `WorkflowModulePermissionsTest`, `ADanglingWorkflowModuleIsHiddenUnlessAskedForTest`,
  `ARegistrationWithoutGroupsIsWarnedAboutTest` and `TheSimulatorShowsWhichWorkflowModulesAUserSeesTest`
- the wiki pages `Security` (section about `WorkflowModuleDetailsProvider`) and
  `Developing-UI-components-locally` ("Which workflow modules a user sees")

### 136. The skill which generates a cockpit lives in vanillabp/skills - supersedes decision 27

The skill `business-cockpit-creator` used to live here, in `skills/business-cockpit-creator`.
Decision 27 put it here so that a change to the GUI API, to the loading of module parts or to the
types of the user interface would show up in the same diff as the description of it.

It now lives in [vanillabp/skills](https://github.com/vanillabp/skills), next to the other skills,
in `skills/business-cockpit-creator`. The skill changes far more often than the cockpit is released,
and it does not depend on one release of the cockpit. A skill which lives here is installed from a
release tag of this repository, so each correction of the text would wait for the next cockpit
release, or the user has to install it from `main` by hand. `vanillabp/skills` has no releases, so
`gh skill install` always takes its newest state, and a user installs all skills with one command.

The skill names the version it is written for in the field `compatibility` of its front matter,
Business Cockpit 1.0 for now. That field is what ties the text to a release of this repository.

The price is the one decision 27 warned about: nothing here fails when the skill goes out of date.
`AGENTS.md` says what a change to the described surfaces has to do instead. It searches the skill
for what it changed and opens a pull request in `vanillabp/skills`.

The rest of decision 27 still holds and moves with the skill. Where the skill and the code disagree,
the code is right and the skill is the defect, and nothing in it may be an unproven promise.

The places which rely on this:

- `AGENTS.md`, the section "The skill which generates a cockpit lives elsewhere".

### 137. A whole number beyond the range of a `long` is stored as a `Decimal128` - supersedes the last section of decision 130

Decision 130 counts a `BigInteger` among the values MongoDB cannot store, and says that the cockpit
does not turn a `BigInteger` into another type. Jackson makes a `BigInteger` of a whole number of a
JSON body beyond the range of a `long`, so such a report over REST was refused with 422.

The cockpit now writes a `BigInteger` as a `Decimal128` (`BigIntegerWriteConverter`), the type it
already writes a `BigDecimal` as. A `Decimal128` keeps 34 digits, so a whole number of up to 34
digits is stored with all its digits. It is not rounded. A whole number with more digits makes the
`Decimal128` throw, and the report is refused with 422 as before, because it fails every time.

There is no reading half. The stored value comes back as a `BigDecimal` without fraction digits, and
the GUI API writes it to JSON with the same digits. A report over Kafka carries every number as a
decimal already, so it is not touched by this.

The rest of decision 130 stays: a decimal number with more than 34 digits, or with an exponent out of
the range of a `Decimal128`, is refused and not rounded.

The places which rely on this:

- `BigIntegerWriteConverter` and `OutcomeOfStoring`, which say it in their own words.

### 138. A queued notification is checked again before it is sent - supersedes one point of decision 129

Decision 129 says under "What stays as it was" that a queued notification is sent with the task as
it is at the time of sending. The recipients and what they may see were not checked again.

A notification waits in the outbox until a cycle sends it, and a failed delivery waits longer. In
that time the task may have changed and so may the recipient. Right before the poller sends, it now
checks each waiting notification against the task and the recipient as they are now
(`NotificationScanner.whyNoLongerDue`). The rules are the ones of the planning:

- The recipient is still one: the user directory knows them, and they used the cockpit within
  `business-cockpit.notification.recipients-active-within`.
- The task still lets the notification through this medium: `FORCE`, else not `SUPPRESS`, else the
  setting of the user.
- `CREATED` and `CANDIDATE_USER` need a task which has not ended. `CREATED` needs a recipient who
  still sees the task in the way the planning asks for. `CANDIDATE_USER` needs a recipient who is
  still a candidate by name and not excluded.
- `COMPLETED` and `CANCELED` need a recipient who is still the assignee.

What the planning reads from the moment of the change is not checked again: whether the change was
new since the last scan, and who caused it.

A notification which no longer fits is dropped, and so is one whose task no longer exists. A dropped
entry is neither sent nor retried. It is not marked as sent, because no mail went out. Instead it
gets two fields of its own: `droppedAt`, the time it was dropped, and `droppedBecause`, the check it
failed in words, like "the user no longer sees the task". So operations can tell a sent mail from a
dropped one in `notification_outbox`. The poller logs each drop at DEBUG.

The outbox now has three states: waiting (neither `sentAt` nor `droppedAt`), sent (`sentAt`) and
dropped (`droppedAt`). The query for waiting entries and the claim of an entry both ask for a
missing `droppedAt`. The cleanup removes dropped entries after the same time as sent ones,
`business-cockpit.notification.cleanup-sent-older-than`.

No changeset is needed. A document stored before has no `droppedAt`, and MongoDB matches a missing
field with `null`, so it counts as waiting or sent as before. The index for waiting entries starts
with `sentAt`, and a dropped entry stays in it until the cleanup, which costs only a filter on few
documents. The cleanup reads `droppedAt` without an index. The collection holds the entries of the
retention time only, 48 hours by default, so that scan stays small.

A cockpit before 1.0 does not know `droppedAt`. If it runs against a database with dropped entries,
next to a 1.0 node or after a rollback, it sends them as waiting entries, as long as their delivery
attempts are not used up. Nothing in this repository can change an older release, so this is a
price of the decision.

The recipients are read once per drain of the outbox, the same way the planning reads them once per
cycle.

The places which rely on this:

- `NotificationPoller` and `NotificationScanner`, which say it in their own words.

### 139. A key which holds a time takes an ISO-8601 duration only

Spring Boot and Quarkus read a time differently. A number without a unit means milliseconds to
Spring Boot and seconds to Quarkus, and neither says anything. Each of them also has a short form
of its own, such as `5s` or `300ms`. So the same line of configuration could mean a thousand times
more or less, depending on the platform. The docs showed several ways to write one value, and the
extension even took a number of milliseconds on purpose, because version 1 counted them.

Every key of this repository which holds a time now takes an ISO-8601 duration only, such as
`PT5S`, on every platform. The value is read as text and parsed with `Duration.parse`. Every other
form ends the start:

- A number without a unit gets both readings, the ISO form of that many milliseconds, which is
  what version 1 counted and what Spring Boot reads, and of that many seconds, which is what
  Quarkus reads. The developer picks the one that was meant.
- A short form gets its ISO form, `5s` becomes `PT5S`.
- Any other text gets an example of the ISO form.
- A negative value is refused, and so is zero where it would not work: a timeout of zero waits
  without end, a scheduler cannot run at an interval of zero, and a token without a lifetime would
  be fetched for every request. Zero stays allowed where it means something, for example to switch
  the cache of the user directory off.
- A duration which does not fit into a `long` of milliseconds is refused.
- An empty value, or one of blanks only, is refused too, on every platform. It does not mean the
  default: a key which is not written at all keeps its default. Quarkus drops an empty value before
  its mapping sees it, so the Quarkus side reads the written value from the configuration itself.

All wrong values are named at once, so one restart is enough. The message names the full key, so
the fix is a copy and paste. The defaults stay the same and are written in the ISO form.

The keys keep their names. This changes only the values they accept, so decision 14 still holds:
the keys of version 1 stay where they were. A version 1 application which wrote
`vanillabp.cockpit.rest.connect-timeout: 1500` gets a message which shows `PT1.5S`.

This is the rule the other VanillaBP repositories follow for their keys, so a developer writes one
form everywhere.

#### The keys

- The cockpit: `business-cockpit.notification.interval`, `.cleanup-interval`,
  `.cleanup-sent-older-than` and `.recipients-active-within`, `business-cockpit.follow-up.check-rate`,
  `business-cockpit.gui-sse.update-interval`, `.collecting-interval` and `.filtering-interval`,
  `business-cockpit.user-directory.cache-duration`, `business-cockpit.jwt.cookie.expires-duration`
  and `.max-login-duration`, `mongodb.use-timeout` and `mongodb.change-stream-max-await-time`.
- The extension: `vanillabp.cockpit.rest.connect-timeout` and `.read-timeout`, and the same two
  below `vanillabp.cockpit.rest.authentication.oauth`.
- An HTTP service group of `support` on Spring Boot and the REST clients of `support` on Quarkus:
  `connect-timeout`, `read-timeout`, `retry.period`, `retry.max-period`, `oauth.renew-before` and
  `oauth.lifetime-without-expires-in`.

A new key which holds a time follows the same rule and goes into one of the lists the places below
hold.

#### The places which rely on this

- `support/core`: `io.vanillabp.cockpit.support.configuration.IsoDuration`, which reads one value
  and words the messages.
- `extensions-commons/core`: `io.vanillabp.cockpit.extension.config.IsoDuration`, the copy of the
  extension, which compiles against no other module of the cockpit, and
  `BusinessCockpitConfiguration.duration`.
- `extensions-commons/quarkus/runtime`: `EmptyTimeValues`, which finds an empty value Quarkus
  dropped.
- `business-cockpit`: `CockpitConfiguration.writtenValueOf`, which sees an empty value, `TimeKeys`
  with its list of keys, `StartupConfigurationCheck` for the two lifetimes of the login token, and
  `UserDirectorySettings` for the cache of the user directory.
- `support/spring-boot`: `HttpServiceClientConventions.TIME_KEYS`.
- `support/quarkus`: `RestClientKeys.duration`, which also reads an empty value Quarkus dropped.
- `UPGRADE.md`, section "Every key which holds a time takes an ISO-8601 duration".

### 140. A version which a platform BOM manages gets no pin here, and each platform module takes its own BOM

Spring Boot and Quarkus each publish a BOM (bill of materials) with the versions of the libraries
they bring. That BOM answers a question nobody here should have to ask: does this version of a
library fit the Spring Boot or Quarkus version in use? The platform has already answered it.

**What a platform manages gets no version of ours.** A library which the Spring Boot BOM or the
Quarkus BOM manages, or which a Spring Boot starter or a Quarkus extension brings along, gets no
version property and no pin in this repository. Renovate raises the BOM, and the library moves with
it.

**Each platform has its own versions.** A Spring Boot module imports the Spring Boot BOM. A Quarkus
module imports the Quarkus BOM. No module imports both. Where both are imported, the first import
wins for every library the two have in common, and the other platform gets a version it was not
built for. This happened with H2: the Spring Boot BOM was imported first, so the Quarkus half got H2
2.4, but Quarkus 3.40.2 needs 2.5.

**A pin of our own is an exception, and its comment says why and when it goes.** There are three
reasons for such a pin. Neither BOM manages the library. A security fix is needed before the BOM has
it. Or a BOM brings a broken version. The comment stands right at the pin. It gives the reason and
says what has to happen before the pin can go, for example "until Spring Boot manages Nimbus" or
"until the Quarkus BOM has 2.5.252 or later". Whoever takes a framework update (Spring Boot,
Quarkus, the BOM of the BPMS) reads these comments, and removes in that same update every pin whose
condition is now met.

**When the two platforms want different versions.** Quarkus may already want a newer version of a
library while Spring Boot still wants the older one, or the other way round. An application runs on
one platform only, so at run time the BOM of its platform wins. The platform modules build and test
with the version of their own platform. A shared module holds code which both halves use (here
`support/core`, `extensions-commons/core` and `spi-for-java`). It sets no version of its own,
compiles against the older of the two versions, and uses only API which both versions have. The
tests of each platform module prove that the shared code works with the version of that platform. If
the two APIs drift apart, the part which differs moves out of the shared module into the two
platform modules.

**A pin without such a comment is not one of the platform's.** It names a library which neither
BOM brings. It is still checked at every framework update, because a BOM may have taken the
library on since.

POMs written before this entry may still pin what a BOM manages. They are cleaned up in a change of
their own. A new pin follows this entry from now on.

**Addendum:** the POMs are cleaned up now, and two points work differently from what this entry
says.

A module gets the BOM of its platform from its parent and does not import it itself.
`parents/spring-boot` imports the BOMs of Spring Boot and Spring Cloud, `parents/quarkus` imports
the Quarkus BOM, and every platform module inherits one of the two. The root `pom.xml` imports no
platform BOM any more. `PublishedPomsTest` in the coverage gate fails when a module gets the BOMs
of both platforms.

A shared module does get versions, but nobody chooses them freely. The shared modules are now
`support/core`, `extensions-commons/core`, `extensions-commons/test-support` and the client and the
protobuf classes of `bpms-api`. `spi-for-java` has left this repository, see decision 141. Their
parent is `parents/shared`, which imports no platform BOM. A module without a BOM still needs a
version for every library it uses, so `parents/shared` names each one: the older of the two
versions the platform BOMs manage, or the only one where just one of them manages the library. The
coverage gate, which belongs to neither platform, does the same for JUnit. These pins have no
comment which says when they go, because they never go: they follow the older BOM. Renovate leaves
the two files alone, and `SharedVersionsTest` in the coverage gate fails when a pin is not the
older version any more. The published POMs of the shared modules name these versions. An
application which imports the BOM of its platform still gets the versions of that BOM.

### 141. The cockpit's SPI for Java lives in a repository of its own

`io.vanillabp.businesscockpit:spi-for-java` moved from `spi-for-java/` of this repository to
`vanillabp/business-cockpit-spi-for-java`, before the release of Business Cockpit 1.0. It is the
part of the cockpit a workflow module's business code is written with, so it gets its own
repository, its own wiki and its own releases, like VanillaBP's `spi-for-java`. Its history came
along. This was the maintainer's decision.

The coordinates did not change, so an application notices nothing. Here the modules which read it
name its version with the property `version.business-cockpit-spi-for-java`, in the root POM and a
second time in the BOM. A release train releases that repository before this one, and the release
of this repository raises the property from the snapshot to the released version.

Where the move shows:

- `pom.xml` and `bom/pom.xml`, the property and the list of modules
- `support/spring-boot`, `support/quarkus`, `business-cockpit` and `extensions-commons/core`, the
  version of the dependency
- `test-coverage-report/application/spring-boot/pom.xml`, which no longer counts the SPI
- `bin/check-the-chain.sh`, which watches the new repository
- `README.md`, section "The modules"

Entries before this one name files below `spi-for-java/`. Those files are now in the new
repository, at the same paths without that prefix.

### 142. The chain check accepts released versions next to one SNAPSHOT

Decision 143 replaces this entry.

Each repository of the cockpit chain stays releasable on its own. So a repository names a SNAPSHOT
of VanillaBP or of the cockpit only while it needs changes which nobody has released yet, and a
released version otherwise. After a release the repositories name the released version, for
example VanillaBP 2.0.1, while the main branch of the released repository moves on to the next
SNAPSHOT. That is the normal state and not a mismatch. This was the maintainer's decision.

So question 1 of `bin/check-the-chain.sh` reads the pins `vanillabp` and `business-cockpit` this
way: versions which differ are a note as long as at most one of them is a SNAPSHOT. Two or more
different SNAPSHOTs stay a finding, because an application would then get one of two unreleased
states. The other pins, the release parent, Java, Spring Boot, Quarkus and JaCoCo, still have to
be the same everywhere.

Where it shows: `bin/check-the-chain.sh`, question 1.

### 143. A release is good enough until there is a change after it

Right after a release, main of the released repository differs from the release only in its
version. A repository which names the release gets the same code, so it has nothing to do. As soon
as main has a change, the repositories have to follow, and the chain check says which ones.
Dependency updates by Renovate and commits which only touch tests or documentation do not count as a
change. Nor do commits which only touch workflows, scripts or the configuration of Renovate, because
no published artifact contains these files. A commit which touches a `pom.xml` still counts, because
the published POM is made from it. This was the maintainer's decision.

So question 1 of `bin/check-the-chain.sh` accepts two values for the pins `vanillabp` and
`business-cockpit`: the version on main of the repository the pin comes from, which is
`adapter-platform-integration` or `business-cockpit`, and a release of it with no change since.
Any other release is a finding, and so is any other SNAPSHOT.

Whoever plans a release has to know about these commits too. So question 5 lists for each
repository what its main has since its last release, dependency updates, test changes and
changes to workflows and scripts included. It is never a finding.

Where it shows: `bin/check-the-chain.sh`, questions 1 and 5.

### 144. A BPMS half may say that a workflow is gone, and then a change of it ends without a report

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

