# Working on business-cockpit

The VanillaBP Business Cockpit: the cockpit application itself, its APIs, and the
platform-neutral half of the Business Cockpit extension for VanillaBP Version 2.

Read [`README.md`](./README.md) first. It says what each module is, how coverage is measured and
what breaks a build.

Documentation is split by who reads it. The README files of this repository and its modules are for
somebody working on the code: what a module is, how it is built, what a change to it costs. The
[wiki](https://github.com/vanillabp/business-cockpit/wiki) is for somebody using the cockpit:
running it, configuring it, deriving an application from it, connecting a workflow module. Put a new
paragraph on the side its reader is on, and link across rather than writing it twice.

## One integration lives here

The Version 1 integration under `adapters/*` was built on `io.vanillabp:spring-boot-support`. It is
no longer part of this repository. Read it at the `0.4.0` tag if you need it, and use the 0.8.x
line for a workflow module which still runs on VanillaBP Version 1.

`extensions-commons` is the Version 2 integration, or rather its platform-neutral half. It joins the
deployment pipeline of the VanillaBP core through `io.vanillabp:vanillabp-extension-spi` and knows
no BPMS. That artifact is the only one of VanillaBP it compiles against. The core of VanillaBP,
the adapter SPI and the platform integrations are allowed in test scope only, and an enforcer rule
holds that. The rule is written in the root `pom.xml`, and each module of `extensions-commons`
switches it on. The five BPMS halves live in their own repositories and
consume this one as a published artifact:

- [vanillabp/business-cockpit-camunda7-adapter](https://github.com/vanillabp/business-cockpit-camunda7-adapter)
- [vanillabp/business-cockpit-camunda8-adapter](https://github.com/vanillabp/business-cockpit-camunda8-adapter)
- [vanillabp/business-cockpit-cibseven-adapter](https://github.com/vanillabp/business-cockpit-cibseven-adapter)
- [vanillabp/business-cockpit-operaton-adapter](https://github.com/vanillabp/business-cockpit-operaton-adapter)
- [vanillabp/business-cockpit-process-engine-api-adapter](https://github.com/vanillabp/business-cockpit-process-engine-api-adapter)

Whatever those five need from here is an interface in `io.vanillabp.cockpit.extension.spi`. A
change there is a change to a published contract, so it is made deliberately and documented in the
module's README.

## The skill which generates a cockpit lives elsewhere

The skill `business-cockpit-creator` describes the GUI API, the way a workflow module's parts are
loaded and the types of the user interface, so that an agent can build a cockpit from it. It lives
in [vanillabp/skills](https://github.com/vanillabp/skills/tree/main/skills/business-cockpit-creator),
not here, because it changes more often than the cockpit is released.

So nothing in this repository fails when the skill goes out of date. A change to the GUI API, to
the loading of module parts or to the types is therefore not finished with its own pull request.
Search the skill for the files and names you changed, and open a pull request in `vanillabp/skills`
for what it still says the old way. Name it in the description of your own pull request.

## Two names for the same thing

The wiki calls this an adapter. This repository, and the three adapter repositories, call it an extension. Both are right, and which
word fits depends on where you stand.

Somebody using the Business Cockpit adds one dependency and sees their user tasks in the cockpit.
From there this is a cockpit adapter, sitting next to the BPMS adapter which runs their workflows.
The VanillaBP core sees something else: a bean which joins its deployment pipeline through
`vanillabp-extension-spi`, and a bean like that is what the core calls an extension.

So the end-user documentation says adapter and never extension. The documentation in this repository
says extension where the core's own term is meant, and adapter where it is about what a user adds to
their application. Say which of the two you mean, rather than assuming the reader knows.

## The decision log is binding

[`DECISIONS.md`](./DECISIONS.md) holds the decisions several places in this repository rely on. It
is the ONLY thing the code is allowed to cite, in the plain greppable form
`see decision 7 in the repository's DECISIONS.md`, and only entries of THIS repository.

Read it before you change behaviour. An entry is not background reading, it is the reason the code
around it looks the way it does, so a change which contradicts one is wrong until the entry says
otherwise.

**A decision is changed or replaced only after asking.** Where your change would make an entry
untrue, stop and put the question to the maintainer before you write the change. If the answer is
yes, the same commit updates the log: the old entry STAYS, marked as superseded and naming the
entry which replaced it, and the new decision takes the next free number. Numbers are never reused
and never renumbered, because a citation in an older release still points at them.

Adding an entry has the same rule. A decision earns a number when several places rely on it and
copying the explanation to each of them would rot; anything smaller is a comment where it belongs,
and anything larger is documentation.

## How we write

Most people who read this repository read English as a second language, and so does the
maintainer. Long sentences, rare words and stacked nouns slow them down. Write so that
nobody has to read a sentence twice.

Short main sentences, one thought each. One subordinate clause is enough. Active voice.
The common word instead of the rare one: `use` instead of `leverage`, `about` instead of
`regarding`, `so` instead of `consequently`, `has` instead of `possesses`. A technical term
stays a technical term, but say what it means the first time it turns up, and write an
abbreviation out once. If a sentence trips you up when you read it aloud, rewrite it.

This holds for every English text here: the README files, `DECISIONS.md`, this file, the
Javadoc and comments which explain something, in the main code and in the tests, and the
texts of commits and pull requests. It holds for the
[wiki](https://github.com/vanillabp/business-cockpit/wiki) as well, because the wiki clone has
no `AGENTS.md` of its own.

Nothing a program reads is renamed for the sake of language. Class and method names,
configuration keys, artifact coordinates and the headlines of decision log entries stay as
they are, because code, tests and other repositories point at them.

Before and after, from this repository:

> What a pull request is checked by is two jobs beside each other.

becomes

> A pull request is checked by two jobs which run beside each other.

A second pair:

> The BPMS' own event id is deliberately not part of the key, and no clock reading is - version 1
> built an event id from `System.nanoTime()`, which made every repetition a new event.

becomes

> The BPMS' own event id is deliberately left out of the key, and so is any clock reading.
> Version 1 built an event id from `System.nanoTime()`, which turned every repetition into a new
> event.

And a third:

> A result type `UserTaskDetails` is expected. The effected task-id can be passed by defining a
> parameter annotated by `@TaskId`.

becomes

> The method returns `UserTaskDetails`. To get the id of the task, add a parameter annotated with
> `@TaskId`.

## After a security audit

The wiki page [Security audit](https://github.com/vanillabp/business-cockpit/wiki/Security-audit)
has a table with one row per run of the skill `security-audit`. Keep it complete:

- A run ends with a new row at the top of the table: the date, the audited commit, and the number
  of confirmed findings per level. Update the date of the last run in the README as well.
- A change which fixes a finding adds its commit to the cell of that finding's level. Link the
  commit with the name of its repository if it is not this one. A finding which is not fixed on
  purpose is entered as "accepted", with a link to the decision. A finding nobody has fixed yet is
  entered as "open".
- The table, the page and the commit messages name no details of a finding and no titles of
  findings, because the page is public.

## Before you open a pull request

A number your branch hands out can be taken by the time you open the pull request. Another branch
was open at the same time and got there first. So check your numbers against `origin/main` and
against every open pull request, before the pull request exists.

It went wrong twice on 2026-09-13 in this repository: two branches claimed one number, which
had to become 19 and 20, and two more claimed the next, which had to become 21 and 22. Both
times it showed up at the merge, which is the worst moment for it. A merge happens on GitHub,
and a `see decision 21` in a Java file cannot be changed there.

The check:

```bash
script=$(curl -fsSL https://raw.githubusercontent.com/vanillabp/maven-release-parent/main/.github/scripts/check-decision-numbers.sh) && bash -c "$script"
```

All VanillaBP repositories share this script. It lives in
[maven-release-parent](https://github.com/vanillabp/maven-release-parent#shared-build-files).

The script reports and changes nothing. By hand it is:

```bash
git fetch origin
git show origin/main:DECISIONS.md | grep -E '^#+ [0-9]+\. '   # the numbers already taken
gh pr list --state open
gh pr diff <n> | grep -E '^\+#+ [0-9]+\. '                    # for each open pull request
```

`gh pr diff` takes no path argument, so the grep does the filtering.

If your number is taken, your entry gets the next free one, and you correct every citation of it
in the code and in the documentation.

Read each citation before you change it. Not every `see decision <n>` in the branch is about your
decision. A branch can cite a number somebody else handed out long ago, and that citation stays
as it is. A search and replace over the branch turns a right reference into a wrong one.

None of this breaks the rule that a number is never renumbered. That rule is about a merged
number, which a citation in a released artifact points at. Until the pull request is merged,
nothing outside the branch has seen the number, so correcting it costs no more than the branch.

Every other running number is checked the same way. The story prompts are such a series. They are
kept outside this repository, so they are checked where they are kept.

### A decision which has no number yet

Several agents work on branches at the same time, and each of them checking the free numbers is not
enough: two branches ask on the same afternoon, both get the same answer, and the second one to
merge carries a number which is taken. So a branch does not number its decision at all. It writes
it as its own file under `DECISIONS.pending/`, named after the story it comes from, in the form an
entry of the log has, and without a number.

Whoever merges the branch gives the number and moves the text into `DECISIONS.md`. The file under
`DECISIONS.pending/` is deleted in the same step, and the headings of the text move one level below
the entry, because the log has no sub-headings of its own.

Two things go while the text moves: a line saying who decided it and when, and anything naming a
story, a prompt or a measurement outside this repository. The section further down about what code
may point at says why. Where such a line carried a reason the entry needs, the reason is written
again without the person and without the number.

## What code may point at

Nothing which a later change can invalidate without anything noticing: no story or prompt number,
no issue or pull-request number, no chat transcript, no person. Those record a conversation at a
point in time.

Where a name can carry the reason, the name is the better fix. Where it cannot, a comment says why
in its own words, complete where it stands. Only what several places have to carry becomes an entry
in the log.

Commit messages and pull-request descriptions may cite whatever they like. They are records of a
point in time themselves.

## A released changeset never changes

The MongoDB changesets live in the packages `*/model/changesets`. One which was part of a release is
not changed again: not its code, not its class, method or bean name, not its `order`, not even its
imports. The changeset library knows a changeset by its class and method name only, and it does not
compare the code. So a changed changeset never runs again on a database which ran it, and a renamed
one runs a second time. A correction is a new changeset in a new class, see decision 67 in the
repository's DECISIONS.md.

The code of a released changeset also reads names from outside: the names of the collections, the
prefix of the sort indexes, the names of the end reasons, the fields `UserTask` and `Workflow` map,
and `PersonAndGroupMapper`. Changing one of them changes what the changeset does on a new database,
and not a line of the changeset changes. These names say so where they are declared, and
`NamesTheReleasedChangesetsReadTest` holds their values. If that test turns red, keep the old value.

## Formatting

Spotless formats the whole repository the way every other VanillaBP repository is formatted: the
same plugin version, the same Eclipse settings in `formatting_conventions.xml` and the same rules.
It formats the Java sources, the POMs, the Markdown and the YAML files. Run `mvn spotless:apply` at
the root before every commit. The `check` goal runs in the phase `process-sources` of every module,
so a violation fails the build. An unused import counts as one. Do not add `-N`. The Java formatter
reads only the source folders of the module it runs in, and the root module has none. The YAML
formatter drops comments and turns some quoted strings into numbers. So the workflows below
`.github`, the OpenAPI specs, the Spring configuration below `config`, the Docker Compose file and
the YAML files below `src/test/resources` are left out. A comment in a test's YAML file therefore
stays.

The commit which formatted the whole repository is listed in `.git-blame-ignore-revs`. Run
`git config blame.ignoreRevsFile .git-blame-ignore-revs` once, and `git blame` skips it. GitHub
skips it on its own.

## Tests keep quiet until one fails

A test which passed has nothing to say. Whoever reads a red build is looking for the one place
where something went wrong, and the output of hundreds of happy tests is what hides it.

So every test class registers the output suppression of `io.vanillabp:test-utils`:

```java
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput   // only where a container or a server keeps writing
class MyTest {
```

The version of `test-utils` comes from the VanillaBP BOM, `io.vanillabp:vanillabp-bom`. The root
`pom.xml` does not import it. Each module imports it in its own `dependencyManagement`, or gets the
import from its parent, as the modules below `parents/shared` do. So a module names the dependency
in test scope and no version.

The annotation belongs on the class which holds the tests, not only on its base class. JUnit would
inherit it, but `TestClassConventionsTest` in `test-coverage-report/coverage-gate` reads the sources,
and it can only see what the file says.

Write the suppression above `@Testcontainers`. JUnit registers extensions in the order they are
written, and a Testcontainers extension registered first starts its container and logs it before
anything is listening.

INFO is the level everything is collected at, and nothing above it is ever dropped. A failure hands
all of it back, which is what somebody analysing that failure needs, and a level which drops a
record keeps it out of the capture too. So no `logback-test.xml` and no test configuration ever
goes above INFO. Going up TO INFO is a different thing and sometimes needed: logback defaults to
DEBUG when nothing configures it, and `extensions-commons/core` has the file which brings it to
INFO, because at DEBUG the Docker client writes a few hundred lines into every green build. A test
which has to read what was logged takes a `CapturedOutput` parameter instead of redirecting the
streams itself.

`CoverageGateTest` is the one class which prints on a green build. It carries `@PrintsWhenPassing`
with the reason, because its measured number is worth having in every log. A second exemption needs a
reason of that shape.

## Where a snapshot comes from

Only a push to `main` publishes a snapshot, to the snapshot repository of Maven Central. A
snapshot has the same coordinates on every branch. A branch which publishes one gives every
consumer a version of this repository that no pull request has agreed to yet. On 2026-09-22 a
branch did exactly that, and the main branch of all three adapter repositories stayed red until
the change was merged here.

Do you need a snapshot of your branch, to try it in another repository before the merge? Then
run the workflow `Publish snapshots` by hand on that branch. This way you know that you overwrote
the shared coordinates, and so does everybody who reads the run.

Do not add a branch trigger back to `.github/workflows/publish-snapshots.yaml` to test
something quickly. Somebody else is building against those coordinates while you do it.

## Building

The Maven build is a Java build and nothing else. You need neither node nor npm, not even in a
dev container. A full `mvn install` at the root still takes a while, so build only the modules you
touched:

```bash
mvn --batch-mode -pl extensions-commons/core,extensions-commons/spring-boot -am install
```

Quarkus tests load the extension from `~/.m2`, so they need `install`, never `package`.

This repository holds no user interface and no npm package. Each user interface, and the dev shell
which goes with it, lives in a repository of its own. Do not add a `package.json`, a
`frontend-maven-plugin` or an npm step to a workflow. See decisions 62 and 63 in
[`DECISIONS.md`](./DECISIONS.md).
