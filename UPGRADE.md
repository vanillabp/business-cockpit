# Upgrading

What an application built on the Business Cockpit has to change when it moves to a new version of
the cockpit. Each section names one version and lists only what breaks or changes. Everything the
section does not name keeps working.

The wiki page [Releases](https://github.com/vanillabp/business-cockpit/wiki/Releases) tells the
whole story of a version. This file is the short list of what somebody has to touch.

If your application is on 1.0, go to [From 1.0 to 1.1](#from-10-to-11). If it is on 0.4.3 or on an
older version, start at [From 0.4.x and earlier](#from-04x-and-earlier).

## Short version

This is the way from 0.4.x to the cockpit 1.0, which runs with VanillaBP 2.0. The full list below
stays the reference.

1. Swap the dependencies. On 0.3.x or earlier, move to [Spring Boot 4.1 and Java 21](#first-spring-boot-41-and-java-21-if-you-are-on-03x-or-earlier)
   first. Then depend on [`business-cockpit`](#depend-on-business-cockpit-not-on-container), import
   [its BOM](#your-application-chooses-spring-boot-the-cockpits-bom-names-only-the-cockpit), and let a workflow module depend on [`support` instead of `commons`](#commons-is-gone-support-and-the-library-module-take-its-classes).
2. Build, and fix what the compiler names. The biggest part is [Spring MVC instead of WebFlux](#the-backend-runs-on-spring-mvc-instead-of-webflux).
3. Start the application and follow its errors and warnings until it comes up without any. Each
   message names the key or the bean to write. One of them is about times: a key which holds a time
   takes [an ISO-8601 duration only](#every-key-which-holds-a-time-takes-an-iso-8601-duration),
   such as `PT10S`.

No start shows you the way for these.

- Write the [five list controllers](#the-five-list-controllers-are-yours-to-write), or every list stays empty, and the workflow list now shows a user only what is addressed to them.
- The [jar carries no user interface](#the-cockpit-jar-carries-no-user-interface), so bring your own.
- A bean which [waits for the migration](#a-bean-which-waits-for-the-migration-asks-for-another-type) takes a `ChangesetApplier`.
- A field `@Autowired Logger` [ends the start](#the-cockpit-no-longer-injects-a-logger) with a message which does not say what to write.
- Your `UserDirectoryService` is asked [on every request](#the-groups-of-a-user-come-from-the-directory-not-from-the-login-token), so let it cache.
- An OpenID Connect login of your own needs the [post processor of the login filter](#the-runnable-jar-logs-a-person-in-at-the-simulator), or no cookie `bc` is written.
- A report [no longer changes who sees a user task](#a-report-no-longer-changes-who-sees-a-user-task).
- A module behind the proxy gets [no `X-Forwarded-*` headers](#a-module-behind-the-proxy-gets-no-forwarded-headers-until-you-trust-a-proxy) until you trust your ingress.
- With `by-application`, a report [without an initiator](#every-report-names-an-initiator-and-one-new-key-says-who-answers-it) fails together with the engine's work.
- A module [renders its templates](#a-workflow-module-keeps-its-templates-in-its-own-directory) from `<moduleId>/business-cockpit-templates` now.
- A group hierarchy bean publishes an [event after each change](#group-hierarchy-bean-name-becomes-a-bean).
- The dev-shell simulator takes [BPMS API 1.1 only](#the-dev-shell-simulator-takes-version-11-of-the-bpms-api-only), brings [defaults like `ddl-auto: update`](#an-application-which-extends-the-dev-shell-simulator-gets-its-defaults), logs users in [with `test`](#signing-in-is-the-applications) and answers the [official GUI API at a new path](#the-simulators-answer-the-official-gui-api-at-official-apiguiapiv1).
- The profile `local` of `container` [logs in at the simulator](#the-runnable-jar-logs-a-person-in-at-the-simulator), so start the simulator first.
- In the data, you may drop a [table of the version 1 Camunda 8 adapter](#a-table-of-the-version-1-camunda-8-adapter-stays-behind), check the guessed [`endReason`](#a-task-and-a-case-say-why-they-ended), and set [`latestChange`](#an-event-of-the-update-stream-names-who-made-the-change) in code which writes the collections directly.
- The first start builds new indexes, which takes a while on a large database: see [count endpoints](#two-count-endpoints) and [workflow modules](#a-list-can-be-limited-to-workflow-modules).
- A user interface of your own follows the GUI API: [update stream](#the-update-stream-tells-each-tab-only-what-it-may-see), [`uiUri`](#uiuritype-is-a-string-and-the-address-is-the-user-interfaces-business), [`mode`](#opentasks-is-gone), [ended tasks](#an-ended-user-task-refuses-claim-and-assign), [giving back](#giving-back-somebody-elses-task-answers-400), [401 without a login](#the-user-signed-in-is-part-of-the-official-gui-api), [suspended tasks](#nobody-can-work-on-a-suspended-task-through-the-gui-api), [literal search](#the-search-takes-the-text-literally), [two filters on one path](#two-filters-on-one-path-are-joined-with-or) and [suggestions](#the-suggestions-of-a-search-field-are-the-most-frequent-words).

Every other entry says at its top whether the start or the build tells you, or that nothing has to
change.

## From 0.4.x and earlier

The last release of the cockpit is 0.4.3. 0.8.0 was planned as the first release on Spring MVC and
never came out. So the section [Up to 1.0.0](#up-to-100) is not a step after a release you know.
It is the second half of your way. If your application is on 0.4.x or earlier, work through this
section first and then through every entry of the next one.

This section names each big change once and links to where it is described in full. The changes
which make your application quietly do less than before are written out here.

### First Spring Boot 4.1 and Java 21, if you are on 0.3.x or earlier

0.4.0 moved the cockpit to Spring Boot 4.1 and Java 21, and 0.4.x is still reactive. An application
on 0.3.x or earlier does this upgrade first, with Spring Boot's own migration guide, and in a commit
of its own. It brings Jackson 3, and most MongoDB keys move from `spring.data.mongodb.*` to
`spring.mongodb.*`. The wiki page
[Releases](https://github.com/vanillabp/business-cockpit/wiki/Releases#up-to-040) has the short
version. An application on 0.4.x has this part behind it.

### The backend runs on Spring MVC instead of WebFlux

The cockpit is no longer reactive. It runs on Spring MVC with virtual threads. What your application
overrides loses `Mono`, `Flux` and `ServerWebExchange`. `SecurityFilterChain` replaces
`SecurityWebFilterChain`, `UserContext` replaces `ReactiveUserContext`, and `MongoTemplate`
replaces `ReactiveMongoTemplate`. The request matchers of `WebSecurityConfiguration` have new
names, and that breaks a security chain of your own when it compiles. The MongoDB data stays as it
is, and the REST APIs keep their OpenAPI files. So a workflow module needs nothing for this step.

The skill `business-cockpit-upgrade-to-blocking` in the
[skills repository](https://github.com/vanillabp/skills) does this step with you. It looks at your
application first and lists what it found, before it changes anything. The wiki page
[Releases](https://github.com/vanillabp/business-cockpit/wiki/Releases#the-blocking-backend) says what the
step costs. The skill covers the move to Spring MVC only. The rest of this file still applies after
it.

### Depend on `business-cockpit`, not on `container`

Up to 0.4.x, `io.vanillabp.businesscockpit:container` was the library and the runnable application
in one jar. Now the library is `io.vanillabp.businesscockpit:business-cockpit`, and
`business-cockpit-bom` names its version. `container` is the application which comes with the
cockpit. Do not depend on it. Read it, because it is the example of everything your application
writes itself now: the main class, the list controllers, the login, the user directory and the
configuration. The wiki page
[Building a custom Business Cockpit](https://github.com/vanillabp/business-cockpit/wiki/Building-a-custom-Business-Cockpit#what-the-container-brings-and-you-write-yourself)
has the full table.

Your main class carries `@SpringBootApplication` and starts the application itself.
`BusinessCockpitApplication` is deprecated and empty. A class which still extends it compiles and
works, but the class goes away in a release after 1.0. So drop the `extends`, see
[Setting the application up](https://github.com/vanillabp/business-cockpit/wiki/Building-a-custom-Business-Cockpit#setting-the-application-up).

### Your application chooses Spring Boot, the cockpit's BOM names only the cockpit

Import `io.vanillabp.businesscockpit:business-cockpit-bom` in the `dependencyManagement` of your
application. It names the version of `business-cockpit` and of every other artifact of the cockpit,
and it imports the VanillaBP BOM. It names no version of Spring Boot or Spring Cloud. So keep what
gives your application its Spring Boot versions today, `spring-boot-starter-parent` as the parent or
an import of `spring-boot-dependencies`, and take the Spring Boot 4.2 line the cockpit is built with.
Without one of them, the Spring Boot starters of your POM have no version and the build stops.

The cockpit's proxy under `/wm/` uses the Spring Cloud gateway, and the library brings it in the
version the cockpit is built with. Import `spring-cloud-dependencies` yourself only if your
application uses Spring Cloud for something of its own, or if it still runs on Spring Boot 4.1. The
cockpit brings the Spring Cloud train 2026.0, which starts only on Spring Boot 4.2. An application
on Spring Boot 4.1 imports the train 2025.1 instead, and then the cockpit runs on 4.1 as well. The
wiki page
[Building a custom Business Cockpit](https://github.com/vanillabp/business-cockpit/wiki/Building-a-custom-Business-Cockpit#setting-the-application-up)
shows the POM.

### The five list controllers are yours to write

Up to 0.4.x, `container` brought five concrete controllers of the GUI API, the API the user
interface calls. They stayed in `container`. The library has only their abstract base classes. So
without controllers of your own, nobody answers the lists. The application starts, the user
interface loads, and it shows no tasks, no cases and no workflow modules. The log does not say why.

Write one subclass for each list your user interface asks for. Each of them answers one question:
who may see what. The five of `container` are the template, and each is a few lines long:

|                   class in `container`                   |     `@RequestMapping`      |                base class                 |                       what it returns                        |
|----------------------------------------------------------|----------------------------|-------------------------------------------|--------------------------------------------------------------|
| `tasklist.api.v1.GuiApiController`                       | `/gui/api/v1`              | `AbstractUserTaskListGuiApiController`    | `UserTaskVisibility.everythingTheUserMayWorkOn(currentUser)` |
| `tasklist.api.v1.CurrentUsersTasksGuiApiController`      | `/gui/api/v1/current-user` | `AbstractUserTaskListGuiApiController`    | `UserTaskVisibility.onlyWhatIsTheUsersOwn(currentUser)`      |
| `tasklist.api.v1.UsersRoleAssignedTasksGuiApiController` | `/gui/api/v1/user-roles`   | `AbstractUserTaskListGuiApiController`    | `UserTaskVisibility.whatTheUsersGroupsMayTake(currentUser)`  |
| `workflowlist.api.v1.GuiApiController`                   | `/gui/api/v1`              | `AbstractWorkflowListGuiApiController`    | `WorkflowVisibility.workflowsAddressedTo(currentUser)`       |
| `workflowmodules.api.v1.GuiApiController`                | `/gui/api/v1`              | `AbstractWorkflowModulesGuiApiController` | `WorkflowModuleVisibility.modulesAddressedTo(currentUser)`   |

The packages start with `io.vanillabp.cockpit`. Give each controller a bean name of its own, as
`container` does, because three of the classes have the same simple name.

The workflow list of 0.4.x showed every workflow to everybody. The one of `container` now shows a
user only the workflows which name them in `accessibleToUsers` or one of their groups in
`accessibleToGroups`, and the workflows which name neither. If your users have to see every
workflow, return `WorkflowVisibility.everyWorkflow()`. The wiki page
[Building a custom Business Cockpit](https://github.com/vanillabp/business-cockpit/wiki/Building-a-custom-Business-Cockpit#the-controllers-you-write-yourself)
says more.

The module list of `container` shows a user only the workflow modules which name one of their groups
in `accessibleToGroups`. A module which names no group is hidden from every user, and so are the
forms of its user tasks. So give each workflow module a bean which implements
`WorkflowModuleDetailsProvider` and names its groups. If a view of yours has to show such modules,
return a `WorkflowModuleVisibility` with `includeDanglingWorkflowModules` set to `true`, or
`WorkflowModuleVisibility.everyWorkflowModule()`.

### A list controller answers with a visibility

The build tells you this.

Up to 0.4.x, the three abstract classes had an abstract method for each read and each action, and a
subclass wrote all of them. Now each class has one abstract method, and it returns a visibility:

|                base class                 |             abstract method             |          returns           |
|-------------------------------------------|-----------------------------------------|----------------------------|
| `AbstractUserTaskListGuiApiController`    | `userTasksVisibleTo(UserDetails)`       | `UserTaskVisibility`       |
| `AbstractWorkflowListGuiApiController`    | `workflowsVisibleTo(UserDetails)`       | `WorkflowVisibility`       |
| `AbstractWorkflowModulesGuiApiController` | `workflowModulesVisibleTo(UserDetails)` | `WorkflowModuleVisibility` |

The base class answers the list, the search, the count, a single entry and every action on one from
that visibility. So a task the list does not show cannot be opened, claimed or assigned by its id
either. Each of the three visibility types names the views the cockpit has ready, and you can build
your own where none of them fits.

What happens to the methods your subclass has from 0.4.x:

- `getUserTask`, `markAsRead`, `claimTask`, `claimTasks`, `assignTask`, `assignTasks`,
  `setFollowUpDate`, `getWorkflow` and `getWorkflowModules(UserDetails)` are no longer hooks. The
  base class does their work. Delete them. A method you leave behind without `@Override` compiles
  and is never called.
- `getUserTasks`, `getUserTasksUpdated` and `kwic` of the task list, and `getWorkflows`,
  `getWorkflowsUpdated`, `getUserTasksOfWorkflow` and `kwic` of the workflow list, are no longer
  abstract. Delete them as well, unless you read the data in a way of your own. An override takes
  the visibility as its first parameter instead of the current user, and returns `Page` or `List`
  instead of `Mono` or `Flux`. `countUserTasks` and `countWorkflows` are new hooks of the same kind.
  Write `@Override` on each override, so the compiler tells you when a parameter changes. The
  entries below name the parameters which changed after 0.4.x: the mode of
  [`OpenTasks` is gone](#opentasks-is-gone), the business ids of
  [The update of the list of workflows takes `businessIds`](#the-update-of-the-list-of-workflows-takes-businessids)
  and the workflow module ids of
  [A list can be limited to workflow modules](#a-list-can-be-limited-to-workflow-modules).

The methods of `UserTaskService` and `WorkflowlistService` which read a list take a
`UserTaskVisibility` or a `WorkflowVisibility` now, instead of the flag for entries which address
nobody and the lists of users and groups. The injected field `userContext` of the base classes is a
`UserContext` instead of a `ReactiveUserContext`.

### The update stream tells each tab only what it may see

`GET /gui/api/v1/updates` sends a different stream than in 0.4.x. A user interface of your own has
to follow four changes:

- An element no longer has `targetGroups`. It has `workflowModuleId` instead, see
  [A list can be limited to workflow modules](#a-list-can-be-limited-to-workflow-modules).
- `type` has the new value `RELOAD`, with an empty `id`. It means: load every list of this kind
  again. The cockpit sends it right after a stream opens, and again when the stream had to forget
  ids the browser may still show. A user interface which ignores it shows old lists after a
  reconnect.
- A stream gets only the changes of entities the user may see in one of their lists, and of entities
  the browser of this tab still shows. Up to 0.4.x every stream got every change. The visibility of
  your list controllers decides this as well.
- The stream ends when the sign-in expires. Without a sign-in it answers 401. The browser's
  `EventSource` opens a new stream after the end.

The cockpit's OpenAPI file describes the stream, see
[The update stream is in the OpenAPI file](#the-update-stream-is-in-the-openapi-file).

If your application publishes a `GuiEvent` of its own, the constructor changed. It was
`GuiEvent(source, targetGroups, event)`. It is `GuiEvent(kindOfEntity, entityId, event)` now. The
first value is the name of the event in the stream, for example `UserTask`. The cockpit decides who
gets an event of the kinds `UserTask` and `Workflow` by the id, with the visibility of the lists.
An event of another kind, and an event without an id, reaches every stream.

### A module behind the proxy gets no forwarded headers until you trust a proxy

No start shows you this. Releases after 1.0.0 warn, but only about whose headers Tomcat believes.

The proxy of 0.4.x added `X-Forwarded-*` headers to every request it sent on to a workflow module
under `/wm/<id>/`, among them `X-Forwarded-Prefix: /wm/<id>`. The proxy of 1.0 runs on Spring MVC.
It removes these headers as long as no proxy is trusted, and the cockpit trusts none by default. The
forwarding itself works as before. Two kinds of module break without a word:

- A module which reads its own id from `X-Forwarded-Prefix` no longer finds it.
- A module which builds links or redirects with `server.forward-headers-strategy` points to its own
  path instead of `/wm/<id>/`.

If none of your modules reads these headers, nothing changes for you. The modules and blueprints of
VanillaBP do not read them. Otherwise set
`spring.cloud.gateway.server.webmvc.trusted-proxies` in your application to a pattern of the
addresses of your ingress, for example `10\.0\.0\.5|10\.0\.0\.6`. Do not set it to `.*`: then
every client which reaches the cockpit directly can put the prefix of another module in front of
the real one. A module should know its id from its own configuration and not take it from a header.
On Kubernetes, Spring Boot sets `server.forward-headers-strategy` to `native` by itself, and then
Tomcat reads some of these headers before the proxy does. Tomcat believes them from every client in
a private network, so usually from every pod of the cluster. Releases after 1.0.0 warn about that on
every start and name three ways out. One of them is the new key
`business-cockpit.trust-forwarded-headers-of-private-networks`, which only ends the warning. The wiki
page
[Connecting a workflow module](https://github.com/vanillabp/business-cockpit/wiki/Connecting-a-workflow-module#the-headers-a-module-gets-from-the-proxy)
shows what a module receives with each value, and why.

### A page of a module in a frame needs a line in your chain with 1.0

No start tells you this.

A module may show a page of its own in a frame, a viewer for PDF files for example, and allow it with
`X-Frame-Options: SAMEORIGIN`. The reactive chain left that header alone. The servlet chain of Spring
Security replaces it by its own value, `DENY` by default, and the frame stays empty. With the cockpit
1.0, allow it in your chain:

```java
.headers(headers -> headers
        .frameOptions(HeadersConfigurer.FrameOptionsConfig::sameOrigin))
```

From 1.1 on you need no such line, the value of the module stays.

### Every key which holds a time takes an ISO-8601 duration

The start tells you, with the value to write.

Spring Boot reads a number without a unit as milliseconds, and Quarkus reads it as seconds. Each of
them also has a short form of its own, such as `10s`. So the same line could mean a thousand times
more or less, depending on the platform. Every key of the cockpit which holds a time now takes an
ISO-8601 duration only, on every platform: `PT0.5S`, `PT10S`, `PT5M`, `PT12H`, `P7D`.

A number without a unit or a short form ends the start. The message names the key and the ISO form
of what you probably meant. For a number it shows both readings, milliseconds as version 1 counted
and seconds:

```
'vanillabp.cockpit.rest.connect-timeout' is 1500, a number without a unit. Spring Boot reads such a number as milliseconds and Quarkus as seconds, so VanillaBP reads neither. Write an ISO-8601 duration: 'PT1.5S' if you meant 1500 milliseconds, or 'PT25M' if you meant 1500 seconds.
```

The keys are:

- in the cockpit: `business-cockpit.gui-sse.update-interval`, `.collecting-interval` and
  `.filtering-interval`, which counted milliseconds in 0.4.x, the four times below
  `business-cockpit.notification`, `business-cockpit.follow-up.check-rate`,
  `business-cockpit.user-directory.cache-duration`, `business-cockpit.jwt.cookie.expires-duration`
  and `.max-login-duration`, `mongodb.use-timeout` and `mongodb.change-stream-max-await-time`;
- in a workflow module: `vanillabp.cockpit.rest.connect-timeout` and `.read-timeout`, and the two
  below `vanillabp.cockpit.rest.authentication.oauth`, which counted milliseconds in version 1;
- in a REST client of `support`, on both platforms: `connect-timeout`, `read-timeout`,
  `retry.period`, `retry.max-period`, `oauth.renew-before` and `oauth.lifetime-without-expires-in`.

A value of zero is refused where it would not work, for example a timeout, which would wait without
end. The defaults stay the same.

An empty value of any of these keys ends the start too, and so do blanks only, on every platform.
Before, `business-cockpit.notification.interval=` or `vanillabp.cockpit.rest.connect-timeout=`
started with the default. Remove the key to keep the default, which the message names:

```
'business-cockpit.notification.interval' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT1M'.
```

## Up to 1.0.0

### `commons` is gone: `support` and the library module take its classes

The artifact `io.vanillabp.businesscockpit:commons` no longer exists. There is no artifact under the
old name which points at the new ones. What a workflow module can use as well went into the new
artifact `io.vanillabp.businesscockpit:business-cockpit-spring-boot-support`, called `support`
below. A workflow module on Quarkus takes
`io.vanillabp.businesscockpit:business-cockpit-quarkus-support` instead. Its packages start with
`io.vanillabp.cockpit.support` as well. What only the cockpit uses went into the library module
`io.vanillabp.businesscockpit:business-cockpit`.

A cockpit application depends on `business-cockpit`, which brings `support` along. It changes its
imports and nothing in its POM. A workflow module or another service which depended on `commons`
depends on `support` instead. `support` brings no MongoDB and no Kafka.

`support` brings the cockpit's SPI, `io.vanillabp.businesscockpit:spi-for-java`, and through it the
SPI of VanillaBP. A workflow module which names the SPI itself may keep it or remove it. With
`support` as its only dependency, a workflow module compiles. To run, it still needs the cockpit's
adapter for its BPMS, `business-cockpit-*-adapter`. A workflow module which is a library of its own
takes the adapter in test scope, and the application which runs it brings the adapter.

One line per package. Replace the beginning of each import:

|                                      before                                      |                                   now                                    |      artifact      |
|----------------------------------------------------------------------------------|--------------------------------------------------------------------------|--------------------|
| `io.vanillabp.cockpit.commons.security.jwt`                                      | `io.vanillabp.cockpit.support.security.jwt`                              | `support`          |
| `io.vanillabp.cockpit.commons.security.usercontext.WorkflowModuleGroupHierarchy` | `io.vanillabp.spi.cockpit.workflowmodules.WorkflowModuleGroupHierarchy`  | `spi-for-java`     |
| `io.vanillabp.cockpit.commons.security.usercontext`                              | `io.vanillabp.cockpit.support.security.usercontext`                      | `support`          |
| `io.vanillabp.cockpit.commons.rest`                                              | gone, see the REST clients below                                         |                    |
| `io.vanillabp.cockpit.commons.exceptions.BcUnauthorizedException`                | `io.vanillabp.cockpit.support.security.BcUnauthorizedException`          | `support`          |
| `io.vanillabp.cockpit.users.UserDetailsProvider`                                 | `io.vanillabp.cockpit.support.security.usercontext.UserDirectoryService` | `support`          |
| `io.vanillabp.cockpit.users.UserDetailsImpl`                                     | `io.vanillabp.cockpit.support.security.usercontext.UserDetailsImpl`      | `support`          |
| `io.vanillabp.cockpit.commons.exceptions`                                        | `io.vanillabp.cockpit.exceptions`                                        | `business-cockpit` |
| `io.vanillabp.cockpit.commons.kafka`                                             | `io.vanillabp.cockpit.kafka`                                             | `business-cockpit` |
| `io.vanillabp.cockpit.commons.mapstruct`                                         | `io.vanillabp.cockpit.mapstruct`                                         | `business-cockpit` |
| `io.vanillabp.cockpit.commons.mongo`                                             | `io.vanillabp.cockpit.mongo`                                             | `business-cockpit` |
| `io.vanillabp.cockpit.commons.utils.DateTimeUtil`                                | `io.vanillabp.cockpit.mongo.converters.DateTimeUtil`                     | `business-cockpit` |
| `io.vanillabp.cockpit.commons.utils.LoggerFactory`                               | gone, see below                                                          |                    |

`WorkflowModuleGroupHierarchy` went to the cockpit's SPI, which `support` brings, because the
adapter reads it. The section
[`group-hierarchy-bean-name` becomes a bean](#group-hierarchy-bean-name-becomes-a-bean) says
what else changed about it.

`BcUnauthorizedException` left its siblings, because `UserContext` in `support` throws it and
`support` cannot see the library module.

`UserDetailsImpl` moved to `support` as well. It is the plain implementation of `UserDetails`,
which the cockpit and a workflow module both need. Before, a workflow module had to write its own
or depend on the library module.

The directory of the users got a new name on its way to `support`, so it is no longer confused with
the `UserDetailsProvider` which says who is calling. Its methods stayed. A controller which extends
`AbstractUserTaskListGuiApiController` finds it in the field `userDirectoryService` instead of
`userDetailsProvider`.

The two auto-configurations of the MongoDB package have new names as well. An application which
names one of them in `spring.autoconfigure.exclude` replaces the name, for the same reason as the
[changeset auto-configuration](#read-your-springautoconfigureexclude):

|                                    before                                    |                                 now                                  |
|------------------------------------------------------------------------------|----------------------------------------------------------------------|
| `io.vanillabp.cockpit.commons.mongo.BusinessCockpitMongoDbAutoConfiguration` | `io.vanillabp.cockpit.mongo.BusinessCockpitMongoDbAutoConfiguration` |
| `io.vanillabp.cockpit.commons.mongo.ChangesetPropertiesAutoConfiguration`    | `io.vanillabp.cockpit.mongo.ChangesetPropertiesAutoConfiguration`    |

They now come with `business-cockpit` only. A workflow module which had `commons` on its class path
got both of them, and with them the MongoDB settings of the cockpit. With `support` it gets neither.

### `support` answers for a user task a workflow module cannot serve

Nothing to change.

`support` has three exceptions in `io.vanillabp.cockpit.support.usertask` for a form which asks for
a user task: `BcUnknownTaskException` for a task id the module does not know,
`BcTaskNotOpenException` for a task which is no longer open, and
`BcTaskClaimedByAnotherUserException` for a task which another user claimed. The last one carries
the ids and, if the module knows it, the user who claimed the task. `BcUserTaskExceptionHandler` on
Spring Boot and `BcUserTaskExceptionMapper` on Quarkus answer the first two with `404 Not Found`,
because for a form there is no open task of that id either way, and the third with `409 Conflict`.
A workflow module which wrote its own exceptions for these cases can use these. On Spring Boot
nothing registers the handler on its own: import it with `@Import(BcUserTaskExceptionHandler.class)`.

### The cockpit no longer injects a `Logger`

`commons` had a bean which handed an SLF4J `Logger` to every field or parameter of that type, and
the cockpit's auto-configuration imported it. The bean is gone. The cockpit's own classes use
Lombok's `@Slf4j` now. A class of the application which has `@Autowired Logger logger` fails at
the start with a missing bean of type `org.slf4j.Logger`. The report of the failed start names the
field or parameter and says what to write instead. Write
`private static final Logger logger = LoggerFactory.getLogger(MyClass.class);` or use `@Slf4j`.

### `ClientsConfigurationBase` is gone: REST clients are HTTP service clients

The build tells you this.

The REST client of `commons` built on OpenFeign and OkHttp is gone, with the whole package
`io.vanillabp.cockpit.commons.rest.adapter`: `ClientsConfigurationBase`, `Client`,
`Authentication`, `KeycloakAuthentication`, `OauthAuthentication`, `Proxy`, `Retry`,
`BearerTokenBasedAuthInterceptor`, `OAuthClient`, `OAuthOkHttpClient`, `OauthBearerTokenHandler`,
`OffsetDateTimeAwareExpander`, `TlsTruststoreUtil` and `ApiVersionAware`. `support` brings neither
OpenFeign nor OkHttp, and neither does the BOM `business-cockpit-bom`. An application which uses
OpenFeign or OkHttp for clients of its own names them, with their versions, in its own POM.

A REST client is built the new way, in the package `io.vanillabp.cockpit.support.rest.httpservice`.
A client is an interface which the generator `spring` writes with the library
`spring-http-interface`, and Spring Framework turns it into a client. The requests go through the
JDK's own `java.net.http.HttpClient`. The section [REST clients](support/README.md#rest-clients) of
the support README shows the way step by step.

`support` brings `spring-boot-starter-restclient`, and the auto-configuration
`HttpServiceClientConventionsAutoConfiguration`. It configures every HTTP service group of the
application, so an application which already has groups of its own gets them checked at the start:
a group without `base-url`, or a key nobody reads, stops the start with a message which names the
key.

To move a client which extended `ClientsConfigurationBase`:

1. Generate the interface with the generator `spring` and the library `spring-http-interface`
   instead of `java` with `feign`.
2. Replace the configuration class which extends `ClientsConfigurationBase` by
   `@ImportHttpServices` and an `HttpServiceGroupPrefix` bean, which names the prefix of the
   properties class the client read before. Delete the properties class.
3. Rename the keys which changed, see the table below.
4. Catch Spring's exceptions instead of Feign's.

|                  Key of `Client`                   |                                    Key of an HTTP service group                                     |
|----------------------------------------------------|-----------------------------------------------------------------------------------------------------|
| `base-url`                                         | `base-url`. It has no placeholder default; a missing one stops the start                            |
| `connect-timeout: 1500`                            | `connect-timeout: PT1.5S`, an ISO-8601 duration                                                     |
| `read-timeout: 10000`                              | `read-timeout: PT10S`, an ISO-8601 duration                                                         |
| `log`, `verify-ssl`                                | the same                                                                                            |
| `connection-pool-size`, the idle connections kept  | `connection-pool-size`, the connections open at most. Only Apache HttpClient 5 has a limit to raise |
| `proxy.*`, `retry.*`                               | the same. `proxy.port` has no default                                                               |
| `ssl-truststore-filename`, `-password`             | `ssl.bundle`, naming a Spring Boot SSL bundle `spring.ssl.bundle.jks.<name>.*`                      |
| `authentication.basic`, `.username`, `.password`   | `default-header.Authorization: Basic <base64 of user:password>`                                     |
| `authentication.oauth.base-url`                    | `oauth.token-uri`                                                                                   |
| `authentication.oauth.client-id`, `.client-secret` | `oauth.client-id`, `oauth.client-secret`                                                            |
| `authentication.oauth.basic: true`                 | `oauth.client-authentication-method: client_secret_basic`                                           |
| `authentication.oauth.proxy.*`, TLS keys           | none: token requests use the group's proxy and TLS                                                  |
| `additional-get-parameters`                        | none. It was never read                                                                             |

A token without `expires_in` is no longer used until the server answers `401`. It is kept for
`oauth.lifetime-without-expires-in`, one hour unless set. A token is replaced when a tenth of its
lifetime is left, but at most `oauth.renew-before` before it expires, 30 seconds unless set.

A caller of a moved client gets Spring's exceptions. An answer with an error status comes as
`HttpClientErrorException` or `HttpServerErrorException` instead of `feign.FeignException`, for
example `HttpClientErrorException.NotFound` instead of `FeignException.NotFound`. No answer at all
comes as `ResourceAccessException` instead of `feign.RetryableException`. A refused token request
comes as Spring Security's `OAuth2AuthorizationException`.

### The client of the BPMS API sends with the JDK's `HttpClient`

The build tells you this.

`bpms-api-client` is generated with the library `native` of the generator `java` instead of
`feign`. It brings no OpenFeign and no OkHttp. The messages keep their package and their names.
`BpmsApi` is a class now, created with `new BpmsApi(apiClient)`, and its methods throw the checked
`ApiException`, which carries the status, the headers and the body of the answer. The client
brings the path of the API along as `BpmsApiPath.PATH`. The REST transport of the adapters uses
the client this way, so a workflow module which only configures `vanillabp.cockpit.rest.*` changes
nothing: the keys, the messages and the token of the OAuth client credentials grant stay as they
were. The transport logs each report it sent at level `DEBUG`, with the logger
`io.vanillabp.cockpit.extension.transport.RestTransport`.

### The MongoDB migration is a library of its own

Nothing to change.

The cockpit no longer carries the MongoDB changeset mechanism. It uses
`com.phactum.mongodb:mongodb-changesets`, which does the same thing and is published on its own.
The library `business-cockpit` brings the dependency along, so an application which depends on the
cockpit gets it without naming it.

Nothing on disk changes. The collection is still called `ChangesetInformation`, a step is still
identified by the class name of its changeset bean plus the name of its method, and the cockpit's
own changeset beans stayed where they were. A database migrated by an earlier version runs no step
a second time.

### The write concern is yours now

The start tells you this.

The changeset mechanism used to set `WriteConcern.JOURNALED` on the application's `MongoTemplate`
while it migrated and never took it back. Every application built on the cockpit ran with that
value without asking for it. Now the library leaves the template as it found it, so the write
concern is the one the application configures.

The delivered `container` configures it. A custom cockpit adds:

```yaml
mongodb:
  write-concern: majority
  write-concern-journal: true
```

Without it the cockpit writes with one acknowledging node and warns about that on every start. A
write which only the primary has is lost when that primary steps down, and the user task the
cockpit has already confirmed to the BPMS adapter never appears.

Write the value here and not into `spring.mongodb.uri`. The cockpit's `MongoTemplate` checks the
result of every write, and Spring Data replaces the write concern of the connection with a plain
acknowledged write while it does that. `mongodb.write-concern: 0` ends the start.
[The write concern](https://github.com/vanillabp/business-cockpit/wiki/Running-the-Business-Cockpit#the-write-concern)
in the wiki has the list of what each value costs.

### A table of the version 1 Camunda 8 adapter stays behind

The version 1 adapters left this repository with 1.0.0. One of them leaves something in the
database: the Camunda 8 adapter created a table `CAMUNDA8_BC_PROCESS_INSTANCES` through its
Liquibase changelog, and nothing ever wrote a row into it. A changelog which drops the table was
written back then and never switched on, so the table is still there and no version of the cockpit
removes it.

An application which ran the version 1 Camunda 8 adapter can drop the table by hand. Nothing reads
it, nothing writes it, and dropping it costs no data.

### Read your `spring.autoconfigure.exclude`

The start tells you this.

The auto-configuration has a new fully qualified name.

|                                   before                                   |                             now                             |
|----------------------------------------------------------------------------|-------------------------------------------------------------|
| `io.vanillabp.cockpit.commons.mongo.changesets.ChangesetAutoConfiguration` | `com.phactum.mongodb.changesets.ChangesetAutoConfiguration` |

Spring Boot refuses an exclude entry only while the class it names is on the class path. The old
class is gone, so Spring Boot reads the entry and ignores it. An application which switched the
migration off by the old name would run it without a word. So the cockpit ends the start for every
entry of `spring.autoconfigure.exclude` which starts with `io.vanillabp.cockpit.commons.`. The
message names the new class, also for the two auto-configurations of the MongoDB package in
[`commons` is gone](#commons-is-gone-support-and-the-library-module-take-its-classes). Replace the
name. The other entries are left alone.

### A changeset bean of your own changes two imports

The build tells you this.

The annotations are called `DbChangeset` and `DbChangesetConfiguration`. They were called
`Changeset` and `ChangesetConfiguration` before 1.0, and they sit in another package now.

|                                 before                                 |                            now                            |
|------------------------------------------------------------------------|-----------------------------------------------------------|
| `io.vanillabp.cockpit.commons.mongo.changesets.Changeset`              | `com.phactum.mongodb.changesets.DbChangeset`              |
| `io.vanillabp.cockpit.commons.mongo.changesets.ChangesetConfiguration` | `com.phactum.mongodb.changesets.DbChangesetConfiguration` |

Nothing else about such a bean changes. It is still a Spring bean, its steps are still public
methods which take a `MongoTemplate` or nothing, and they still answer with the command which
undoes what they did.

### A bean which waits for the migration asks for another type

A bean used to take a parameter of the auto-configuration to say "build me after the migration".
Now the parameter has to be `com.phactum.mongodb.changesets.ChangesetApplier`. The
auto-configuration only does the wiring, and a configuration class is built before the beans it
declares. So a parameter of the auto-configuration's type compiles and starts, but it guarantees
nothing.

### `ChangesetInformation.timestamp` is an `Instant`

The build tells you this.

It was an `OffsetDateTime`. The document is the same either way, a BSON date, so there is no data
migration. Only code which reads the field in Java is affected.

### The workflow provider API is gone

The build tells you this.

The artifacts `io.vanillabp.businesscockpit:workflow-provider-api-client` and
`io.vanillabp.businesscockpit:workflow-provider-api-server` held no code, and the cockpit never
called the API. Both artifacts and the OpenAPI file are gone. Remove the artifacts from your POM if
you named them. A workflow module may still send `workflowProviderApiUriPath` when it registers;
the cockpit stores it and does nothing with it.

### No configuration key changes

Nothing to change.

The library reads `mongodb.changesets.mode`, and the cockpit hands it the value of its own
`mongodb.mode`. So `mongodb.mode` stays the key to set, and `mongodb.changesets.mode` must not be
set: the cockpit binds the prefix `mongodb` strictly, and a key below it which the cockpit does not
know ends the start. The message of that start says to set `mongodb.mode` instead.

### `WorkflowDetailsProviders` is gone

The build tells you this.

The annotation `io.vanillabp.spi.cockpit.workflow.WorkflowDetailsProviders` is no longer
published. It was the container of a repeatable annotation, but `@WorkflowDetailsProvider` is not
repeatable, so Java never put a value into it and nothing ever read one. Delete the import if your
code carries it. Nothing else changes, because the type could not be reached from a running
application.

A BPMN process has one workflow details provider, and that stays as it is. The method serves the
whole process, so there is nothing to repeat. `@UserTaskDetailsProvider` is a different case: it
stays repeatable and keeps its container `UserTaskDetailsProviders`.

### Every report names an initiator, and one new key says who answers it

The initiator is the user who caused what is reported: who started a case, who took a task. In
version 1 the field was optional, and most applications left it empty. Now every report carries a
value, and a new key says where the value comes from:

```yaml
vanillabp:
  cockpit:
    initiator-source: by-application
```

The key has no default, so write it before you start the application. `by-application` means your
code sets the initiator in a method annotated with `@WorkflowDetailsProvider` or
`@UserTaskDetailsProvider`. `system` means this workflow module knows no action a user causes, and
every report of it then names `system`. A workflow module may say something of its own at
`vanillabp.workflow-modules.<moduleId>.cockpit.initiator-source`, and a single workflow at
`vanillabp.workflow-modules.<moduleId>.workflows.<process>.cockpit.initiator-source`.

With `by-application` a report which names nobody after your provider ran fails, and it takes the
engine's work with it, because the report is built in the transaction of the event. The constant
`io.vanillabp.spi.cockpit.Initiator.SYSTEM` is the way to say that no user caused this one event. It
is also how you drop a value Camunda 7 prefilled: calling `setInitiator(null)` looks exactly like a
provider which did nothing.

Your existing cases keep what they have. Nothing is filled in afterwards, because nobody can find
out later who started a case which ran without an initiator. That is also why the key has no
default: a value which cannot be filled in later is worth one line of configuration.

### A workflow module keeps its templates in its own directory

A workflow module now finds its title templates in `<workflow-module-id>/business-cockpit-templates`
of the classpath, with nothing configured. All of them go there, also `workflow-title.ftl`,
`workflow-fulltext-search.ftl` and a `task-fulltext-search.ftl` which serves every task. A module
which keeps them somewhere else names the directory in its own
`vanillabp.workflow-modules.<moduleId>.cockpit.template-loader-path`.

`vanillabp.cockpit.template-loader-path` keeps working for every module which names no directory of
its own. While it is set, the default directory is not looked at, so nothing changes for an
application which uses it. To move a module's templates into the default directory, remove the key
from the application, or give the other modules a `template-loader-path` of their own.

One thing may change without a key: a module with Freemarker on its classpath, without the key of
the application, and with a directory `<moduleId>/business-cockpit-templates` which held something
else. Its templates are rendered now. Before, the cockpit showed the BPMN names.

### `uiUriType` is a string, and the address is the user interface's business

`uiUriType` was an enum with two values in the published schemas. It is a plain string now, in
`bpms-api` v1 and v1_1 and in `official-gui-api` v1. `EXTERNAL` and `WEBPACK_MF_REACT` are still
valid strings, so a workflow module which reports one of them needs no change.

The field stays required. For a module whose user interface is federated anyway, leaving it out
looks tempting. But then the database fills up with entries that say nothing. On the day a second
value shows up, nobody could tell what an empty one was meant to say. One line of configuration
answers that question once.

The start of an application still checks `ui-uri-type`, and it only checks that a value is there.
Any string passes. The message where nothing is configured names no values. It sends you to the
cockpit user interface instead.

The names are a convention between a workflow module and the user interface which loads it.
VanillaBP passes the value on and never reads it, so it has no list of names and no class with
constants for them. `WEBPACK_MF_REACT` was the value of the React user interface which came with
the cockpit up to 0.4. It is still accepted, like any other string. Which names a user interface
understands is written down with that user interface. If your user interface comes with a small
jar of constants, your workflow modules can use that.

What changes for a user interface is `uiUri` in the GUI API. Before 1.0 the cockpit built the whole
address: `/wm/<workflowModuleId>` plus the path the workflow module reported. Only for the type
`EXTERNAL` it handed out the reported value unchanged. Now the reported path is handed out in every
case, and the user interface builds the address. A cockpit user interface follows one rule. A path
which starts with `http://` or `https://` is an address already and is opened as it is. Every other
path gets `/wm/<workflowModuleId>/` in front of it. `workflowModuleId` and `workflowModuleUri` are in
the same answer, so nothing has to be looked up for it.

So the type no longer decides whether a path is an address. A workflow module whose pages live in
another application reports the whole address in `ui-uri-path`, or per case through `setUiUriPath`
of `PrefilledUserTaskDetails` and `PrefilledWorkflowDetails`. It is opened without the route in
front, whatever `ui-uri-type` says.

If you built your own user interface against the old answer, there are two ways out.

The first is to do it in the browser. Your code looks at the text it got. Where it starts with
neither `/wm/` nor `http://` or `https://`, it adds the proxy route of the module. That keeps
working against both versions of the cockpit, which matters while the two are rolled out one after
the other.

The second is to change what is stored, so the answer looks like it used to. Report the whole
address as `ui-uri-path`, `/wm/taxi-ride/remoteEntry.js` rather than `/remoteEntry.js`, and update
the entries which are already there in one block. This way only fits a user interface of your own
which does not follow the rule above. One which follows it would put the route in front a second
time. Three things are worth knowing before you do that.

The field exists twice. A user task has one and a workflow has one, so two MongoDB collections carry
it, `UserTask` and `Workflow`.

The database holds the reported path, never the computed address. Only `GuiApiMapper` built the
address, at the moment it answered, so nothing in the database has to be taken apart.

Entries whose path starts with `http://` or `https://` must be left alone. Their path is the whole
address already, the cockpit never prefixed it, and prefixing it now would send the browser to a
route of the cockpit which does not exist. So an update in one block has to leave them out. Up to
0.4 the type `EXTERNAL` said the same thing. If an entry of that type has a path without `http://`
or `https://`, give it the whole address in the same block.

### A report no longer changes who sees a user task

The report which creates a user task in the cockpit sets its assignee, its candidate users, its
candidate groups and its excluded candidate users. Later reports, an update or an end, do not change
them any more. Before, an update replaced the candidate groups and the excluded users, and an update
which named an assignee replaced the assignee. Only taking a task over and assigning it in the
cockpit still change the assignee and the candidate users. `admittedUsers` is still read from every
report. A task which names nobody is shown to everybody, and it takes the names from the first later
report which has some.

A workflow module which handed a task to other people by reporting it again has to end the task and
enter it again, for instance with a boundary event. The new task gets the new values. Nothing else
needs to change: the details provider may keep setting the values for every report.

### The cockpit jar carries no user interface

`io.vanillabp.businesscockpit:business-cockpit` and the runnable jar of `container` no longer
contain the React user interface. The repository holds no user interface any more, and no npm
package of the cockpit is released with 1.0.0. If your application depends on `business-cockpit`,
it serves no user interface, and a path no API knows gets 404 instead of the single-page
application.

If your application brings a user interface of its own, name its `index.html` with
`application.spa-default-file` (from 1.1 on `business-cockpit.spa-default-file`), for example
`classpath:/static/index.html`, and unknown paths get it
as before. The library has no value for the key any more, see "Two values are the application's" below. Decisions 62 and 63 in [DECISIONS.md](./DECISIONS.md) have the details.

### `OpenTasks` is gone

The GUI API knew two names for the same list of user tasks: `OpenTasks` and
`OpenTasksWithFollowUp`. `OpenTasks` is gone. A request which still sends it gets 400. Send
`OpenTasksWithFollowUp` instead. The list is the same: every task which has not ended, with or
without a follow-up date. Its partner is `OpenTasksWithoutFollowUp`, which leaves out the tasks with
a follow-up date in the future.

A request without `mode` now gets the same list for the first page and for the update:

- `POST /usertask` without `mode` shows no ended tasks any more. Before, it showed all tasks.
- `POST /workflow` without `mode` shows no ended workflows any more. Before, it showed all workflows.
- `POST /workflow/{workflowId}/usertasks` reads the whole `mode` now, like `POST /usertask`. Before,
  it only looked for `OpenTasks` and answered every other mode with all tasks of the workflow,
  `ClosedTasksOnly` included. Without `mode` it shows the open tasks of the workflow.

If you need the ended ones, send `All`.

A subclass of `AbstractWorkflowListGuiApiController` which overrides `getUserTasksOfWorkflow` gets a
mode instead of the `boolean` which said whether to leave out the ended tasks. The same goes for a
caller of `UserTaskService.getUserTasksOfWorkflow`.

The dev-shell simulator still shows all tasks and all workflows without `mode`. It only fills the
list a developer picks a task from, and it holds a few tasks only.

### An ended user task refuses claim and assign

Claiming a user task, giving it back, assigning it and unassigning it now answer 409 for a task which
has ended. Before, they answered 200 and changed the task. The list forms do the same: if one of the
tasks the user may see has ended, the request changes none of them and answers 409. A user interface
which relied on 200 has to switch these actions off for a task whose `endedAt` is set.

Marking as read and as unread still work for an ended task, and so does `GET /usertask/{id}` with
`markAsRead=true`. A read marker only changes how the list shows the row.

The list forms never answered 404, although the OpenAPI file said so. The file no longer says it.

### Two count endpoints

`POST /usertask/count` and `POST /workflow/count` are new. Each takes a list of filters, the same
filters as its list, and answers one count per filter, with no rows and without sorting. Nothing
else changes. A user interface which counted with a page of size 1 can switch when it likes. Two new
changesets add indexes on the fields which decide who sees a user task or a workflow. On a large
database the first start after the upgrade takes a little longer while MongoDB builds them.

### Signing in is the application's

The library `business-cockpit` brings no login any more. The two security chains `guiHttpSecurity`
and `bpmsApiHttpSecurity`, the users with the password `test` and the bean `userDetailsProvider`
moved into the module `container`. The runnable jar of `container` behaves as before.

If your application depends on `business-cockpit` and relied on what the library brought, write
these three beans yourself. The classes `GuiSecurityConfiguration` and
`BpmsApiSecurityConfiguration` in `container` are the template, and the wiki page
[Security](https://github.com/vanillabp/business-cockpit/wiki/Security) says what every chain has to
keep.

- Without `userDetailsProvider` the application does not start. The failure report shows the bean
  to write.
- Without any chain of your own, Spring Boot adds its default chain. It asks for a login on every
  path, with a password it generates and prints. Your users and the BPMS adapters cannot log in.
- With some chains of your own but not these two, a request which none of your chains takes is not
  checked at all.

On every start the log names each of the two chains your application does not have. The keys
`bpms-api.realm-name`, `bpms-api.username` and `bpms-api.password` stay. The library no longer
builds a chain from them, the chain of `container` does.

The constants `BPMS_API_ROLE` and `BPMS_API_AUTHORITY` moved from
`io.vanillabp.cockpit.bpms.BpmsApiWebSecurityConfiguration` to
`io.vanillabp.cockpit.bpms.BpmsApiAuthority`. The BPMS API still answers only a caller with the
authority `ROLE_BPMS-API`.

The users of the dev-shell simulator log in with `test` now, as they do at the cockpit. Before, it
was `Secure_123`.

### The dev-shell simulator takes version 1.1 of the BPMS API only

The dev-shell simulator answers `/bpms/api/v1_1` only, and `/bpms/api/v1` answers 404 there. A
workflow module whose adapter still reports through version 1 needs a current adapter to be tried
in the dev shell. The cockpit itself still takes version 1.

### An application which extends the dev-shell simulator gets its defaults

The defaults of the dev-shell simulator are in `dev-shell-simulator-defaults.yaml` now, not in its
`application.yaml`. In 0.4.x, an application which extends `DevShellSimulator` and has an
`application.yaml` of its own hid the one of the simulator and got none of its values. Now it gets
every default, with the lowest priority. A value the application sets itself still wins, also one
it passes to `SpringApplicationBuilder.properties(...)`.

Read the file once and compare it with your configuration. Two values change how the application
behaves:

- `spring.jpa.hibernate.ddl-auto: update`. If your tables come from the changelog
  `db/changelog/dev-shell-simulator.yaml`, set `spring.jpa.hibernate.ddl-auto: none` or `validate`
  yourself.
- `spring.jpa.open-in-view: false`. The simulator stores a report in one transaction and repeats it
  when another report about the same task or case came first. Each attempt needs an entity manager
  of its own, so the request must not hold one open. If controllers of your own load lazy fields
  after their transaction, you can set `spring.jpa.open-in-view: true` again. Then a repeated
  attempt works with the entity manager of the first one, and two reports which arrive at the same
  moment may not both be kept.

### Two values are the application's

The start tells you this.

The library has no value for `application.spa-default-file` (from 1.1 on
`business-cockpit.spa-default-file`) and `business-cockpit.default-locale` any more. `container` sets
both in its `application.yaml`.

- `application.spa-default-file` was `classpath:/static/index.html`. Without it, every path no API
  knows gets 404, and the log says so on every start. If your application has a user interface,
  write the key.
- `business-cockpit.default-locale` was German. `container` sets English now, so the delivered
  application writes a mail in English to a user who has no language of their own. Without the
  key, such a mail uses the template without a language in its name, and the log warns while
  e-mail notifications are switched on. If your application relied on German, write
  `business-cockpit.default-locale: de`.

### The update stream is in the OpenAPI file

The build tells you this.

`GET /gui/api/v1/updates` is now described in the cockpit's own OpenAPI file,
`business-cockpit/src/main/resources/api/gui/v1.yaml`, with its events and their data. What the
stream sends changed after 0.4.x, see
[The update stream tells each tab only what it may see](#the-update-stream-tells-each-tab-only-what-it-may-see).

Two classes moved to another jar, in the same package `io.vanillabp.cockpit.gui.api.v1`.

The operation no longer declares the header `X-Refresh-Token`. The cockpit never read it. So the
generated Java clients of the official GUI API call `currentUser()` without an argument, and a
controller which implements `OfficialCurrentUserApi` overrides `currentUser()`. The operation is in
the official API only since this version, so only code written against a snapshot has to change.
`UserTaskEvent` and `WorkflowEvent` are no longer in `official-gui-api-server`. They are in
`business-cockpit` now, and their `type` is an enum instead of a string. A client generated from the
official file alone no longer has them. Generate it from both files. `Person` and `Group` used to
be in both jars. Now they are only in `official-gui-api-server`. `UserAllOf` is gone, nothing used
it. The generator of the cockpit's file is now 7.24.0, the same as for the official file.

### A task and a case say why they ended

`UserTask` and `Workflow` of the GUI API carry `endReason`: `COMPLETED` or `CANCELLED`, and nothing
while they are open. The cockpit sets it from the report of the end. Two changesets give the tasks
and cases which ended before a reason, on the first start: `CANCELLED` where `comment` has text,
`COMPLETED` otherwise. That is the rule the old releases left in the data, and it is not exact. A
cancellation without a reason becomes `COMPLETED`, and a completion with a comment becomes
`CANCELLED`. If you need it otherwise, correct `endReason` in the collections `usertask` and
`workflow` by hand after the start. A list can also be filtered and sorted by `endReason`.

### A note on a task and on a case

Nothing to change.

`UserTask` and `Workflow` of the GUI API carry `note`, a text the users keep about the entry. It is
set with `PATCH /usertask/{userTaskId}/note` and `PATCH /workflow/{workflowId}/note`, and for
several entries at once with `PATCH /usertask/note` and `PATCH /workflow/note`. Nothing else
changes. The full-text filter of the lists now finds an entry by its note as well.

### The settings of a user

Nothing to change.

`GET`, `PUT` and `DELETE /gui/api/v1/app/current-user/settings/{key}` are new. They keep one setting
of the user signed in, in the new field `customSettings` of the collection `users`. Nothing breaks.
A chain of your own needs nothing new, as long as it keeps `currentUserRequestMatcher` as it is and
does not open `/gui/api/v1/app/current-user/**`.

### The list of workflows says `InProgress` and `Done`

The build tells you this.

`WorkflowRetrieveMode` has two new names: `InProgress` for the workflows which have not ended, and
`Done` for those which have. A suspended workflow has not ended, so it is in `InProgress`. A request
without `mode` gets `InProgress`, the same list as before.

`Active` and `Inactive` still work and give the same lists as `InProgress` and `Done`. They are
deprecated and go with the next major version at the earliest. Since there is "suspend" and
"activate", `Active` reads like "not suspended", and that is not what it shows. So move a user
interface to the new names when you touch it.

A Java caller has to change. `WorkflowlistService.RetrieveItemsMode` knows only `All`, `InProgress`
and `Done` now. A subclass of `AbstractWorkflowListGuiApiController` which overrides `getWorkflows`,
and a caller of `WorkflowlistService`, use `InProgress` instead of `Active` and `Done` instead of
`Inactive`. The generated `WorkflowRetrieveMode` of the official GUI API has all five values, so code
which reads it gets two more cases in a `switch`.

### `avatar` is gone from `Person` and `User`

The build tells you this.

`Person` and `User` of the GUI API no longer have the number `avatar`. Nothing said what it meant,
and the cockpit only passed on what your `PersonAndGroupApiMapper` returned. If your mapper set
`avatar`, remove that line, because the generated `Person` has no `avatar(...)` any more. If your
user interface shows a picture of a person, load it from an endpoint of your application, and show
the initials when there is none.

### The groups of a user come from the directory, not from the login token

The login token names the user and the time of the login, but no groups any more. On every request
the cockpit asks your bean of type `UserDirectoryService` for the user, by the subject of the token,
and takes the groups from `getAuthorities()` of the answer. So a group you take away in the
directory is gone on the next request. Before, it stayed until the login ended, which by default is
seven days.

`getUser` now runs on every request of a logged-in user. If your directory asks a remote system,
like an identity provider or LDAP, let it cache the users for a few minutes. If `getUser` throws, the
request fails with an error in the log. A user the directory does not know keeps the login, but has
no groups.

A token written by 0.4.x still names the groups in the claim `authorities`. It stays valid, so
nobody is logged out by the update. The claim is not read, and a renewal drops it.

The subject of a new token is `getName()` of the authentication of the login. For a login by user
name and password that is the user name, as before. For a login by OpenID Connect it is the claim
Spring Security names the user by, `sub` unless you configure `user-name-attribute`. Before, a
login by OpenID Connect got no token at all. The directory has to know the user by this id.

What to change:

- If you use the library's `jwtMapper` bean, nothing. It takes your `UserDirectoryService`.
- If you build a `JwtAuthenticationTokenMapper` yourself, in the cockpit or in a workflow module,
  pass a `UserDirectoryService`:

  ```java
  new JwtAuthenticationTokenMapper(properties, userDirectoryService, groupHierarchyService::resolveGroups)
  ```

  The constructors without a directory are gone. Pass `Function.identity()` if you have no group
  hierarchy. A workflow module which reads the cockpit's token needs a `UserDirectoryService` of
  its own for this.

- `new JwtUserDetailsProvider()` stays as it is. Name, short name and e-mail address now come from
  the directory and, where it has none, from the claims of the token.

- A `GrantedAuthoritiesMapper` which copies the groups of an OpenID Connect login into the
  authentication is no longer needed. Those groups do not reach the token.

### `group-hierarchy-bean-name` becomes a bean

The adapter no longer reads `vanillabp.workflow-modules.<id>.cockpit.group-hierarchy-bean-name`,
and the start ends if the key is set. Write a fixed hierarchy below
`vanillabp.workflow-modules.<id>.cockpit.group-hierarchy`.

If the hierarchy changes while the application runs, keep the bean instead, and remove the key:

- Import `io.vanillabp.spi.cockpit.workflowmodules.WorkflowModuleGroupHierarchy`.
- Add the method `getWorkflowModuleId()`. It returns the id of the module the bean answers for.
  The adapter finds the bean by its type and this id, and no longer by its name.
- After a change, publish a `WorkflowModuleGroupHierarchyChangedEvent` with the id of the module.
  On Spring Boot use the `ApplicationEventPublisher`. The adapter then registers the module at the
  cockpit again, with the new hierarchy.
- If your module resolves the groups of a request with this hierarchy, ask the bean on every
  request. The adapter keeps no copy, so there is no cache to clear.

A module with the bean and the key `group-hierarchy` does not start, and neither does a bean for a
module which reports nothing to the cockpit.

### The search takes the text literally

A search in the list of user tasks or of workflows finds the text the user typed, and the
suggestions of a search field do the same. Before, the cockpit sent the text to MongoDB as a regular
expression. Now characters like `.`, `(`, `+`, `*` and `\` find themselves. So `Mei.r` no longer
finds `Meier`, and `4.7` no longer finds `437`. A pattern like `(a+)+$` is searched for as text and
can no longer keep the database busy. Whether the search ignores case stays as it was.

If your user interface or a caller of `UserTaskService` or `WorkflowlistService` sent a pattern,
it gets no result for it any more. Send the plain text instead.
`SearchQuery.query()` is plain text now. If code of your own builds a regular expression from what
a user typed, call `SearchCriteriaHelper.literally(...)` the same way.

### Two filters on one path are joined with OR

Nothing to change.

A list request may carry several `searchQueries`. Filters on different paths are joined with AND,
as before. Filters on the same path are joined with OR now, and so are filters without a path. So
two filters on `details.name`, one for `Anna` and one for `Bert`, find the entries of Anna and the
entries of Bert. Before, such a request was answered with `500 Internal Server Error`, in the list,
in its update and in the count. The suggestions of a search field answered, but took both filters
at once, so they found nothing. They join the filters the same way as the list now.

A caller of `SearchCriteriaHelper.buildSearchCriteria` gets one criterion per path. Join them with
the other conditions of the query in one `andOperator`, or pass them to
`SearchCriteriaHelper.withFilters`. Do not add them to a query one by one: Spring Data refuses a
second criterion with the same key.

### The suggestions of a search field are the most frequent words

`OPTIONS /usertask` and `OPTIONS /workflow` answer with the 21 words found most often, the most
frequent first. Words found equally often come in alphabetical order. Before, the answer held any
21 words, and the rarest came first.

If your user interface sorted the suggestions itself or showed them from the end of the list, show
them in the order they come instead.

### A user directory for Keycloak and for LDAP comes with the cockpit

Nothing to change.

If your directory reads the users of a Keycloak realm or of an LDAP directory, you can drop it and
let the cockpit bring one. Set `business-cockpit.user-directory.type` to `keycloak` or `ldap`. The
next start names every value the directory still needs, with an example. The directory keeps each
user with its groups for 14 hours, `business-cockpit.user-directory.cache-duration`, and forgets
every user each night at 2 a.m., `business-cockpit.user-directory.cache-clear-cron`. So a group given
or taken away counts the next day at the latest. The actuator endpoint `userdirectorycache` empties
the cache at once, if the application has Spring Boot Actuator and exposes the endpoint.

- The LDAP directory needs `org.springframework.ldap:spring-ldap-core`. The cockpit does not bring
  it along, so add it. The Spring Boot BOM names its version.
- The Keycloak directory needs no library. It logs in with a client whose service account has the
  role `view-users` of `realm-management`. Newer releases of Keycloak also need the client scope
  `kc-admin-api` among the default client scopes of that client.
- Do not keep a bean of type `UserDirectoryService` of your own next to it. The start stops if you
  do, and it stops as well if there is no directory at all. Both messages say what to do.

The wiki page about security says more.

### The update of the list of workflows takes `businessIds`

The build tells you this.

`PUT /workflow` takes `businessIds` now, the same filter `POST /workflow` has. Before, the update
left the business ids out, so a list filtered by them got workflows which did not belong to it.
The field is optional. A user interface which filters by business ids sends them with the update
too, and one which does not use them changes nothing.

A subclass of `AbstractWorkflowListGuiApiController` which overrides `getWorkflowsUpdated` gets the
business ids as a new parameter after `initialTimestamp`. A caller of
`WorkflowlistService.getWorkflowsUpdated` passes them at the same place, or `null` for all
workflows.

### A list can be limited to workflow modules

Every request of a list takes the optional `workflowModuleIds` now: `POST` and `PUT` of
`/usertask` and `/workflow`, the two count endpoints and the suggestions of a search field. The
list then holds only the entries of these workflow modules. Without the field, or with an empty
array, a list holds the entries of every workflow module, as it always did. A user interface which does not use the field changes
nothing.

Each element of the update stream names the workflow module of its entity in `workflowModuleId`,
next to `event`. A user interface which checks the keys of an element strictly has to accept the
new one.

A Java caller has to change. A subclass of `AbstractUserTaskListGuiApiController` which overrides
`getUserTasks`, `countUserTasks`, `getUserTasksUpdated` or `kwic` gets the workflow module ids as a
new parameter. So does a subclass of `AbstractWorkflowListGuiApiController` which overrides
`getWorkflows`, `countWorkflows`, `getWorkflowsUpdated` or `kwic`. A caller of the methods of the
same names in `UserTaskService` and `WorkflowlistService` passes the ids, or `null` for every
workflow module. In all of these methods the new parameter comes right before `searchQueries`.

Two new changesets index `workflowModuleId` together with `endedAt` in the collections `usertask`
and `workflow`.

### Where the rights of a user come from

Nothing to change.

`GET /gui/api/v1/app/current-user/group-hierarchy` is new. It answers the user signed in with the
groups the user directory gives them, and for each workflow module with a group hierarchy the
entries of the user's groups. So a user interface can show where each group and right comes from.
Nothing breaks. A chain of your own needs nothing new, as long as it does not open
`/gui/api/v1/app/current-user/**`.

### A key the adapter does not read ends the start on Spring Boot too

The start tells you this.

A workflow module on Spring Boot no longer starts with a key in one of the adapter's sections which
the adapter does not read: below `vanillabp.cockpit`, or in the `cockpit` section of a workflow
module, a workflow or a user task. Version 1 ignored such a key without a word. The message names
the key and the one it is nearest to, or, for a key of version 1, what became of it. Remove the key
or write the one the message names. Quarkus refused these keys before.

This includes the `cockpit` section of a user task written below `tasks.<task>` instead of
`user-tasks.<task>`. On Spring Boot the check let such a key through, and nobody read it. The
message names the key below `user-tasks`.

### An event of the update stream names who made the change

The `event` of each element of `GET /gui/api/v1/updates` has two new optional fields.
`initiatorKind` says who made the change: `USER`, `SYSTEM` for the workflow system or `COCKPIT` for
the cockpit itself. `initiator` holds the id of the user, and it is there only for `USER`. Both are
missing in a `RELOAD` and when the cockpit no longer holds the entity. If several changes of one
entity are sent at once, each of them names who made it. On Azure Cosmos DB for MongoDB they all
name who made the latest, because a change event there does not say what an update changed.

A page which shows one user task or case can now tell whether somebody else changed it, without
loading it first: `initiatorKind` is `USER` and `initiator` is not the user signed in. A list loads
again for every change, as before. A user interface which checks the keys of an event strictly has
to accept the two new ones. Nothing else breaks.

A note written in the cockpit now records its writer as the `initiator` of a user task, like every
other change made in the cockpit. Marking a task as read or unread, which also happens when a user
opens it, is no change of the task any more: it leaves `initiator`, `updatedAt` and `updatedBy` as
they are, and the update stream sends no event for it. A case keeps who made its latest change in the new field
`initiatorOfLatestChange`, because its `initiator` is what the latest report said. A case nobody
changed since the upgrade has no value there. Nothing reads it before the next change.

Every update of a user task or a case which the cockpit sends now also sets the new field
`latestChange`: who made the change and an id which is new for every write. MongoDB then names the
person in the change event of that update. No changeset fills the field, and nothing but the
change stream reads it. Code of your own which updates the two collections directly should set it
the same way, with `LatestChange.recordIn`, or its events name who made the latest change instead.

### The user signed in is part of the official GUI API

The build tells you this.

`GET /gui/api/v1/app/current-user` moved from the cockpit's own OpenAPI file to the official one,
`apis/official-gui-api/openapi/v1.yaml`, so a workflow module can ask it with a generated client.
The path, the user it answers and the security chains stay as they are.

One answer changed, and neither the build nor the start tells you. Without a login, 0.4.x answered
200 without a body. Now the cockpit answers 401. A user interface of your own which takes the empty
answer as "nobody is signed in" has to look for 401 instead. The request which logs in itself, for
example with HTTP basic authentication, still gets 200 without a body. Ask again with the cookie it
got.

A user interface which generates
its client from both files finds the operation `currentUser` under the new tag
`officialCurrentUser` instead of `login`. In a TypeScript client that is `OfficialCurrentUserApi`
instead of `LoginApi`. The model `User` moved along: it is in `official-gui-api-server` now, in the
same package `io.vanillabp.cockpit.gui.api.v1`.

### The dev-shell simulator describes what only it answers

Nothing to change.

The paths only the dev-shell simulator answers, `/simulator-api/**` and `/dev-shell/user/**`, are
described in an OpenAPI file of their own, `apis/dev-shell-simulator-api/openapi/dev-shell-simulator-api.yaml`.
A test of a workflow module reads the report of a user task with the generated client
`io.vanillabp.businesscockpit:dev-shell-simulator-api-client` instead of a call written by hand.
The paths and the answers stay as they were, with one exception: `POST /dev-shell/user/{userId}`
for a user the simulator does not know answers 404. Before, it answered 500.

The simulator now also answers `GET /official-api/gui/api/v1/app/current-user` and the
notification settings below `/official-api/gui/api/v1/notifications`, as the cockpit answers them
below `/gui/api/v1`. A workflow module which asks for the user signed in works with the simulator
as it does with the cockpit.

### The simulators answer the official GUI API at `/official-api/gui/api/v1`

The dev-shell simulator and the simulator of `development/simulator` answer the official GUI API
at `/official-api/gui/api/v1`, no longer at `/official-api/v1`. Each system a simulator plays gets a
prefix of its own, and the path of the original goes below it. The cockpit's official GUI API has
the prefix `/official-api`.

- A workflow module whose client of the official GUI API points at a simulator sets the address of
  the simulator with the prefix, and nothing more:
  `spring.http.serviceclient.official-gui-api.base-url=http://localhost:8079/official-api`, or the
  same value in a group or prefix of its own. The client adds `/gui/api/v1` itself, as it does for
  the cockpit. A client built by hand for the simulator is not needed any more.
- A dev shell which builds its clients from the address `/official-api/v1` takes
  `/official-api/gui/api/v1`. The proxy of its dev server keeps forwarding `/official-api/**`.
- A test or a page which calls `/official-api/v1/...` by hand calls
  `/official-api/gui/api/v1/...`. The old path answers 404.

The BPMS API stays at `/bpms/api/v1_1`, so `vanillabp.cockpit.rest.base-url` stays the bare address
of the simulator.

### Giving back somebody else's task answers 400

`PATCH /usertask/{id}/claim?unclaim=true` and its list form answered 200 for a task another user had
claimed, and changed nothing. Only the assignee can give a task back, so they answer
`400 Bad Request` now and write nothing. The list form is all or nothing, as it is for an ended
task: if another user claimed one of the tasks the user may see, none of them is given back. A task
without an assignee still answers 200.

The answers come in this order: 404 for a task the user may not see, 409 for a task which has
ended, and 400 for a task another user claimed. The 400 and the 409 of claim and unclaim carry a
plain text body which says why.

A user interface which shows "give back" only for the user's own tasks sees no difference. One
which offers it for every task reads the task again after a 400, redraws the row and tells the user
that somebody else holds the task.

The forms of a workflow module answer a task another user claimed with 409, see
[`support` answers for a user task a workflow module cannot serve](#support-answers-for-a-user-task-a-workflow-module-cannot-serve)
above. The two APIs answer different questions. A form refuses an
answer for a task that is not the user's, and that is a conflict of two users. Giving back a task
that is not yours is a request which cannot work, whatever the state of the task.

### Nobody can work on a suspended task through the GUI API

Claim, unclaim, assign and unassign of the GUI API answered 200 for a task whose process instance
is suspended, and changed it. Only the BPMS refused to complete the task. Now these four requests
answer `409 Conflict` for a suspended task and write nothing:

- `PATCH /usertask/{id}/claim`, with and without `unclaim=true`, and `PATCH /usertask/claim`
- `PATCH /usertask/{id}/assign`, with and without `unassign=true`, and `PATCH /usertask/assign`

A task is suspended while its `suspendedAt` is set. The list forms are all or nothing, as they are
for an ended task: if one of the tasks the user may see is suspended, none of them is changed.
Setting the follow-up date, writing the note and marking as read or unread still work. Once the
BPMS activates the task again, the requests work again.

The answers come in this order: 404 for a task the user may not see, 409 for a task which has
ended, 409 for a task which is suspended, and 400 for giving back a task another user claimed. Each
409 carries a plain text body which says why and names no user. The 409 of assign and unassign for
an ended task had no body before, now it has one as well.

A user interface which leaves the four actions out for a suspended task sees no difference. One
which offers them reads the task again after a 409, redraws the row and shows the text of the
answer. A bulk action leaves the suspended tasks out of its request, or the whole request is
refused.

### The runnable jar logs a person in at the simulator

The profile `local` of `container` logs a person in by OpenID Connect now, at the simulator of
`development/simulator`. The simulator is the provider: it shows a login form on port 8079, and
every user of `dev-shell-simulator.users` logs in with `test`. The login ends in the cookie `bc`, as
before, so nothing changes for a user interface or a workflow module. The token in the cookie stays
the same.

So start the simulator before the cockpit, as you did for the users. If you run the cockpit with
the dev-shell simulator alone, or from a script, add the profile `basic-auth`. It brings back the
login with a user name and a password, `test` for every user:

```sh
java -Dspring.profiles.active=local,basic-auth -jar target/container-*-runnable.jar
```

An application built on `business-cockpit` with a login by OpenID Connect of its own checks one
line. The wiki showed `oauth2Login(login -> login.securityContextRepository(..))`, and that line has
no effect: Spring Security replaces the repository while it builds the chain. The login then stays
in the HTTP session. The browser does not notice, but no cookie `bc` is written, so a workflow
module behind the proxy does not know the user, and the login is not renewed. Set the repository
with a post processor of the login filter instead, as `GuiSecurityConfiguration` of `container`
does and the wiki page [Security](https://github.com/vanillabp/business-cockpit/wiki/Security)
shows now.

## From 1.0 to 1.1

Nothing stops the start or the build of an application with the usual controllers and chains. Without
the changes below it works as with 1.0, with one exception: a user has
[at most 20 update streams](#a-user-has-at-most-20-update-streams-at-one-instance).

### A login may end at another instance

No start tells you this.

With several instances and a login by OpenID Connect, the provider can send the browser back to another
instance than the one where the login started. The login in progress was kept in the HTTP session of the
first one, so the person ended at `/login?error`. The chain of `container` keeps it in an encrypted
cookie now, and needs no sticky sessions.

Your application has its own copy of the chain, so it gets this only by changing it. Copy
`KeepTheLoginInProgressInACookie` from `container` and set it as the `authorizationRequestRepository` of
`oauth2Login`. Keep the page to open in a `CookieRequestCache`, and give the same cache to a success
handler of your own with `setRequestCache`. The wiki page
[Security](https://github.com/vanillabp/business-cockpit/wiki/Security#putting-an-identity-provider-in-front-of-it)
shows the whole chain. With one instance you may leave the chain as it is.

### A logout ends the update streams of the user

No start tells you this.

The library brings the bean `CloseUpdateStreamsAtLogout`. Add it to the logout of your chain, or a
logout ends no stream, as before:

```java
.logout(logout -> logout
    .addLogoutHandler(closeUpdateStreamsAtLogout)
```

### A user has at most 20 update streams at one instance

Each open browser tab has one. If a user opens one more, their oldest stream ends. Raise
`business-cockpit.gui-sse.max-streams-per-user` if your users work with more tabs.

### The update stream says why it ends, and that a row may be gone

This is for a user interface of your own. One which does not know the two new events works as before.

- `CLOSING` is the last event of a stream which the cockpit ends on purpose. Its `reason` says whether
  the browser connects again at once, later or not by itself.
- `NoLongerVisible` says that somebody lost the sight of a user task or a case. It carries no id but a
  `rowHash`, and each task and case of the GUI API has the same field. If a row the browser shows has the
  same value, load its list again. With several instances, a list needs this to drop a task which was
  taken away.
- `GET /gui/api/v1/updates` answers 401 when the sign-in has expired, also in the minute in which the
  cockpit still accepts its token elsewhere.

Both events are in `business-cockpit/src/main/resources/api/gui/v1.yaml`, and `rowHash` is in
`apis/official-gui-api/openapi/v1.yaml`.

### A user interface tells the cockpit which language its user picked

No start tells you this. It is for a user interface of your own in which users can switch the language.

The notification e-mails can come in the language of each user. The cockpit learns it from
`PUT /gui/api/v1/app/current-user/language` with the body `{ "language": "de" }`, and
`GET /app/current-user` returns it in the field `language`. If your user interface keeps the language as
a setting at `/app/current-user/settings/{key}`, send it to the new path instead. Until then all mails
come in `business-cockpit.default-locale`, as before.

### The list controllers are asked when an update stream opens

The log tells you this, if one of them fails.

`userTasksVisibleTo` and `workflowsVisibleTo` are now called when a user opens an update stream as well.
So the stream knows about a list which shows more than the default view. That request is not one of the
list, so let both methods answer from the user alone. A list which fails there is left out with one
warning, and works as before.

### The two audiences of the update stream take the lists

The build tells you this, if it concerns you.

The constructors of `UserTaskStreamAudience` and `WorkflowStreamAudience` have a second argument, the
lists of the application. The cockpit creates both itself, so only code which creates them has to
change.

### `application.spa-default-file` is `business-cockpit.spa-default-file`

The start tells you this, in one line at INFO.

The key which names the shell of the user interface starts with `business-cockpit` now, like the other
keys of the application. The old name still works, so you may leave it. If both are written with
different values, the start ends and names them.

If another server delivers your user interface, write `business-cockpit.spa-default-file: none`. The
warning about the missing key goes away then. An unknown path gets 404, as without a value.

### A page of a workflow module may be shown in a frame again

No start tells you this.

In 1.0 the security chain replaced the header `X-Frame-Options` of every answer below `/wm/` by its own
value, `DENY` by default. So a page which a module shows in a frame, a viewer for PDF files for example,
stayed empty. Now the value of the module stays. Where the module sends none, the one of your chain
counts, as before.

If you wrote `headers.frameOptions(HeadersConfigurer.FrameOptionsConfig::sameOrigin)` into your chain for
this, you can take it out, as long as every such module sends the header itself.

### The cockpit keeps a history of every user task and case

No start tells you this, and nothing has to change.

The cockpit now writes down who changed what and when, into a new collection `history`. The first start
creates it. What exists already gets no entries about the time before.

- MongoDB stores about twice as many documents as before, one more for each report and each change of a
  user. In a measurement 1,000 entries took less than 230 KB on disk, indexes included. The history of an
  entry is kept as long as the entry, and nothing cleans it up.
- The old text of a note stays in the history after a user changed or removed it. If you have to delete
  personal data of somebody, look there as well.
- If your application deletes user tasks or cases from the database itself, call
  `HistoryService.deleteFor` as well.
- If you granted the database user of the cockpit single rights only, it needs them for `history`, too.
- Your list controllers answer `GET /usertask/{userTaskId}/history` and
  `GET /workflow/{workflowId}/history` without a change, with the visibility they have. Your user
  interface can show the history from there.

### A workflow module can add entries of its own to the history

No start tells you this, and nothing has to change.

`BusinessCockpitService` has two new methods, `addToWorkflowHistory` and `addToUserTaskHistory`. They
write a sentence like "Credit check done" into the history of a case or a task, in each of your
languages.

- Update the cockpit before the workflow modules which call them. A cockpit of version 1.0 does not
  know these entries. Over REST the module drops each one with a warning. Over Kafka the cockpit logs an
  error for each one and reads on, and the module does not notice.
- During a rolling update, instances with the old extension may take such an entry from the shared
  outbox. They do not know it. The log has a WARN with "no phase-two operation of that name is
  registered", and the entry waits until a new instance takes it. That is harmless. Finish the update
  within four hours, because then the outbox blocks an entry which failed 50 times (the default of
  `vanillabp.outbox.block-after-attempts`).
- If you go back to the old extension, entries which are still waiting are blocked after that time, with
  one ERROR each. Everything else is reported as before. Look for the operation
  `businesscockpit:ADD_HISTORY_ENTRY` in the outbox. Delete these entries, or keep them and open them
  again once the new extension is back. The page
  [Blocked outbox entries](https://github.com/vanillabp/adapter-platform-integration/wiki/Blocked-outbox-entries)
  has the statements for both.
- If your application brings a `BusinessCockpitTransport` of its own, implement `addHistoryEntry` in it.
  Without it, such an entry is dropped with a warning.
- If you have an implementation of `BusinessCockpitService`, for a test for example, it needs the two new
  methods which take the id of a user.

