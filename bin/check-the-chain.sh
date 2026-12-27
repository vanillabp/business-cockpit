#!/usr/bin/env bash
#
# Looks at the chain of Business Cockpit repositories from the outside and asks five
# questions about their main branches:
#
#   1. Do the six repositories name the same version where they have to?
#   2. Has a pin stayed behind without anybody saying so? That is: a newer release is
#      older than Renovate's waiting time, and there is neither an open pull request for
#      it nor a rule in renovate.json which tells Renovate to leave it alone. Part of this
#      question is whether Renovate still reads the pin at all.
#   3. Was the newest run of every workflow on main green?
#   4. Does the published snapshot belong to the head of main?
#   5. What is on main and not released yet? This one is for planning a release and never a
#      finding.
#
# Nothing is built and no test is run again. Everything is read from the GitHub API, from
# Maven Central and from its snapshot repository. A green state and a state nobody has looked at for days look the
# same from outside, so the answer always starts and ends with the time it was asked.
#
# It changes nothing. It prints a report in Markdown and exits with
#   0  when every question was answered and nothing was found,
#   1  when something was found which nobody works on,
#   2  when a question could not be answered and nothing was found otherwise.
# A question which could not be answered is never green.
#
# Two things are in the report and do not make it red, because somebody has them already:
#
#   - A run on main which failed. The workers of vanillabp/ops go through the failed runs of
#     every repository, and most of them have an issue as well. A run which was cancelled has
#     neither, so it stays a finding.
#   - A difference of versions which a raise covers. When Renovate offers a version of the
#     chain in one repository, a worker of vanillabp/ops raises it in all of them and keeps
#     an issue with the label 'chain-raise' in this repository open while it does. The first
#     line of its text names the pin and the version it goes to:
#     <!-- chain-raise: quarkus 4.0.3 -->
#     A raise covers nothing any more after seven days, so a stuck one turns the check red.
#
# Needs bash, curl, jq, perl, sort -V, GNU date and the GitHub CLI (gh), logged in.
# Question 4 reads the snapshots of the six and of the MongoDB changeset library from the
# snapshot repository of Maven Central, which needs no login.
#
# Run it from anywhere:
#
#   bin/check-the-chain.sh
#   bin/check-the-chain.sh --at 2026-10-01T12:00:00Z
#   bin/check-the-chain.sh --self-test
#
# With --at, questions 1 and 2 read the POMs as main had them at that time, which is how
# the check is shown to see a case that has already been fixed. Questions 3, 4 and 5 are
# about today and ignore it.
#
# With --self-test, the script sorts a few made-up commits into their kinds, holds a few made-up
# versions against a made-up raise, and says whether each one landed where it should. It reads
# nothing from outside, so it needs no login.
#
# The nightly workflow .github/workflows/chain-check.yaml runs the same script and turns
# a finding into an issue.

set -uo pipefail

# Renovate waits five days before it offers a release, see minimumReleaseAge in
# vanillabp/renovate-config, and then needs a night to open the pull request. A release
# younger than this is still on its way and not a finding.
renovate_wait_days=7

# A pin changed on main is read by Renovate in the next night. Until then its dependency
# dashboard still shows the old version, and that is not a finding either.
dashboard_wait_hours=36

# How long a raise of the whole chain covers the differences it is there to end. The builds of
# the repositories run one after the other, and a minor waits for an answer of the maintainer.
raise_covers_days=7

# The six repositories whose pins are compared. The first one is the root of the chain.
repos=(
    vanillabp/business-cockpit
    vanillabp/business-cockpit-camunda7-adapter
    vanillabp/business-cockpit-camunda8-adapter
    vanillabp/business-cockpit-process-engine-api-adapter
    vanillabp/business-cockpit-operaton-adapter
    vanillabp/business-cockpit-cibseven-adapter
)

# The repositories whose main branch and snapshot are watched: the six, the cockpit's SPI
# for Java and the MongoDB changeset library. This repository builds against the snapshots
# of the other two, so a broken or stale snapshot there reaches us first. The SPI lives in
# vanillabp/business-cockpit-spi-for-java and is released before this repository. The
# changeset library lives in another account and is released to Maven Central on its own.
# The pins of the two are not compared: the SPI compiles against nothing but VanillaBP's own
# SPI, and none of the changeset library's versions ends up next to an extension in a
# workflow module.
#
# Per repository: the coordinate of one published artifact, group and artifact, and the
# name of the workflow which publishes it to the snapshot repository of Maven Central. The
# artifact is the one the next repository of the chain reads, or the core of an adapter.
# The version is the one of the repository's root POM.
watched=(
    "vanillabp/business-cockpit io.vanillabp.businesscockpit extensions-commons Publish snapshots"
    "vanillabp/business-cockpit-camunda7-adapter io.vanillabp.businesscockpit businesscockpit-camunda7-adapter Publish snapshots"
    "vanillabp/business-cockpit-camunda8-adapter io.vanillabp.businesscockpit businesscockpit-camunda8-adapter Publish snapshots"
    "vanillabp/business-cockpit-process-engine-api-adapter io.vanillabp.businesscockpit businesscockpit-process-engine-api-adapter Publish snapshots"
    "vanillabp/business-cockpit-operaton-adapter io.vanillabp.businesscockpit businesscockpit-operaton-adapter Publish snapshots"
    "vanillabp/business-cockpit-cibseven-adapter io.vanillabp.businesscockpit businesscockpit-cibseven-adapter Publish snapshots"
    "vanillabp/business-cockpit-spi-for-java io.vanillabp.businesscockpit spi-for-java Build and publish snapshots"
    "phactum/mongodb-changesets com.phactum.mongodb mongodb-changesets Publish snapshots"
)

# The pins which are a promise between the six repositories, one sentence each on why.
# A pin which is not here is not compared, and the list below says why for the ones which
# look as if they belonged.
#
# Per pin: name, Maven Central coordinate whose releases decide whether it stayed behind
# (or '-' for a snapshot, which has no release to fall behind), and the reason.
pins=(
    "release-parent|io.vanillabp:release-parent|The release parent decides the plugins, the Javadoc gate and how a release is cut, and the six are released together."
    "java|-|The lowest Java an application needs is the highest of the six, so they promise one."
    "spring-boot|org.springframework.boot:spring-boot-dependencies|The extension and its BPMS half run in the same Spring Boot application, so they are compiled against the Spring Boot that application brings."
    "quarkus|io.quarkus:quarkus-bom|The extension and its BPMS half are Quarkus extensions of the same application, and a Quarkus extension is built for one Quarkus version."
    "jacoco|org.jacoco:jacoco-maven-plugin|The coverage gate is the same number in every repository, and it means the same thing only when the same JaCoCo counts it."
    "vanillabp|-|The extension and its BPMS half join the same VanillaBP platform in one application."
    "business-cockpit|-|An adapter builds against the extension of the cockpit version it says, and that has to be the one this repository builds."
)

# How each repository names each pin. Two names for one thing are normal here: this
# repository calls every version 'version.<name>', the five adapter repositories use
# '<name>.version'. Renovate reads both. What has to be the same is the value.
#
# Per line: pin, repository, file, how to read it, what to read, and a label for the
# report when a repository names a pin twice.
#   property <name>   a property of the POM
#   parent            the version of the parent
#   project           the version of the project, with ${revision} resolved
#   artifact <id>     the version written right after that artifactId
reads=(
    "release-parent|vanillabp/business-cockpit|pom.xml|parent||"
    "release-parent|vanillabp/business-cockpit-camunda7-adapter|pom.xml|parent||"
    "release-parent|vanillabp/business-cockpit-camunda8-adapter|pom.xml|parent||"
    "release-parent|vanillabp/business-cockpit-process-engine-api-adapter|pom.xml|parent||"
    "release-parent|vanillabp/business-cockpit-operaton-adapter|pom.xml|parent||"
    "release-parent|vanillabp/business-cockpit-cibseven-adapter|pom.xml|parent||"
    "java|vanillabp/business-cockpit|pom.xml|property|version.java|"
    "java|vanillabp/business-cockpit-camunda7-adapter|pom.xml|property|version.java|"
    "java|vanillabp/business-cockpit-camunda8-adapter|pom.xml|property|version.java|"
    "java|vanillabp/business-cockpit-process-engine-api-adapter|pom.xml|property|version.java|"
    "java|vanillabp/business-cockpit-operaton-adapter|pom.xml|property|version.java|"
    "java|vanillabp/business-cockpit-cibseven-adapter|pom.xml|property|version.java|"
    "spring-boot|vanillabp/business-cockpit|parents/spring-boot/pom.xml|property|version.spring-boot|"
    "spring-boot|vanillabp/business-cockpit-camunda7-adapter|spring-boot-parent/pom.xml,pom.xml|property|spring-boot.version|"
    "spring-boot|vanillabp/business-cockpit-camunda8-adapter|spring-boot-parent/pom.xml,pom.xml|property|spring-boot.version|"
    "spring-boot|vanillabp/business-cockpit-process-engine-api-adapter|spring-boot-parent/pom.xml,pom.xml|property|spring-boot.version|"
    "spring-boot|vanillabp/business-cockpit-operaton-adapter|spring-boot-parent/pom.xml,pom.xml|property|spring-boot.version|"
    "spring-boot|vanillabp/business-cockpit-cibseven-adapter|spring-boot-parent/pom.xml,pom.xml|property|spring-boot.version|"
    "quarkus|vanillabp/business-cockpit|pom.xml|property|version.quarkus|"
    "quarkus|vanillabp/business-cockpit-camunda7-adapter|quarkus/pom.xml,pom.xml|property|quarkus.version|"
    "quarkus|vanillabp/business-cockpit-camunda8-adapter|quarkus/pom.xml,pom.xml|property|quarkus.version|"
    "quarkus|vanillabp/business-cockpit-process-engine-api-adapter|quarkus/pom.xml,pom.xml|property|quarkus.version|"
    "quarkus|vanillabp/business-cockpit-operaton-adapter|quarkus/pom.xml,pom.xml|property|quarkus.version|"
    "quarkus|vanillabp/business-cockpit-cibseven-adapter|quarkus/pom.xml,pom.xml|property|quarkus.version|"
    "jacoco|vanillabp/business-cockpit|pom.xml|property|jacoco.version|"
    "jacoco|vanillabp/business-cockpit-camunda7-adapter|pom.xml|property|jacoco.version|"
    "jacoco|vanillabp/business-cockpit-camunda8-adapter|pom.xml|property|jacoco.version|"
    "jacoco|vanillabp/business-cockpit-process-engine-api-adapter|pom.xml|property|jacoco.version|"
    "jacoco|vanillabp/business-cockpit-operaton-adapter|pom.xml|property|jacoco.version|"
    "jacoco|vanillabp/business-cockpit-cibseven-adapter|pom.xml|property|jacoco.version|"
    "vanillabp|vanillabp/business-cockpit|pom.xml|property|version.vanillabp|"
    "vanillabp|vanillabp/business-cockpit-camunda7-adapter|pom.xml|property|adapter-platform.version|"
    "vanillabp|vanillabp/business-cockpit-camunda8-adapter|pom.xml|property|adapter-platform.version|"
    "vanillabp|vanillabp/business-cockpit-process-engine-api-adapter|pom.xml|property|adapter-platform.version|"
    "vanillabp|vanillabp/business-cockpit-operaton-adapter|pom.xml|property|adapter-platform.version|"
    "vanillabp|vanillabp/business-cockpit-cibseven-adapter|pom.xml|property|adapter-platform.version|"
    "business-cockpit|vanillabp/business-cockpit|pom.xml|project||"
    "business-cockpit|vanillabp/business-cockpit-camunda7-adapter|pom.xml|property|business-cockpit.version|"
    "business-cockpit|vanillabp/business-cockpit-camunda8-adapter|pom.xml|property|business-cockpit.version|"
    "business-cockpit|vanillabp/business-cockpit-process-engine-api-adapter|pom.xml|property|business-cockpit.version|"
    "business-cockpit|vanillabp/business-cockpit-operaton-adapter|pom.xml|property|business-cockpit.version|"
    "business-cockpit|vanillabp/business-cockpit-cibseven-adapter|pom.xml|property|business-cockpit.version|"
)

# Pins which look as if they belonged to the list above and do not. Printed in every
# report, so whoever reads a quiet report sees what was left out on purpose.
not_compared=(
    "The Camunda 8 client pins of the release lines (camunda8.version.line-*), the Camunda 8 adapter per line and protobuf: they follow vanillabp/camunda8-adapter and are raised by hand, and the nightly matrix of business-cockpit-camunda8-adapter holds them against that repository."
    "testcontainers.version: tests only. No jar of one of the six carries it into another, and only the Camunda 8 adapter names it, for the cluster that vanillabp/camunda8-adapter starts."
    "lombok.version: it translates the source and is gone from the class files, so it never meets another repository's code."
)

at=""
self_test=""
case "${1:-}" in
    --at)
        at=${2:-}
        [ -n "$at" ] || { echo "--at needs a time, like 2026-10-01T12:00:00Z" >&2; exit 2; } ;;
    --self-test) self_test=yes ;;
    "") ;;
    *)
        echo "Usage: $0 [--at <time in UTC> | --self-test]" >&2
        exit 2 ;;
esac

out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT

findings=0
unanswered=0
red_builds=0

say() { printf '%s\n' "$*"; }
found() {
    findings=$((findings + 1))
    printf -- '- FOUND: %s\n' "$*"
}
not_answered() {
    unanswered=$((unanswered + 1))
    printf -- '- NOT ANSWERED: %s\n' "$*"
}
red_build() {
    red_builds=$((red_builds + 1))
    printf -- '- RED BUILD: %s\n' "$*"
}
# A run which failed is seen by somebody. A run which was cancelled, or ended without an answer in
# another way, gets no issue and no worker, so it stays a finding.
failed_run() {
    case "$1" in
        failure | timed_out) return 0 ;;
    esac
    return 1
}
not_successful() {
    local conclusion=$1
    shift
    if failed_run "$conclusion"; then red_build "$*"; else found "$*"; fi
}
fine() { printf -- '- ok: %s\n' "$*"; }
note() { printf -- '- note: %s\n' "$*"; }

utc_now() { date -u +%Y-%m-%dT%H:%M:%SZ; }
epoch() { date -u -d "$1" +%s 2>/dev/null; }
# The time the questions are about: now, or the time given with --at.
about_epoch() { if [ -n "$at" ]; then epoch "$at"; else date -u +%s; fi; }
days_since() { echo $(( ($(about_epoch) - $(epoch "$1")) / 86400 )); }
hours_since() { echo $(( ($(about_epoch) - $(epoch "$1")) / 3600 )); }

# The commit of main which the files are read from: the head, or with --at the newest
# commit of main at that time.
main_ref() {
    local repo=$1
    local cache="$out/ref/$repo"
    if [ ! -f "$cache" ]; then
        mkdir -p "$(dirname "$cache")"
        if [ -z "$at" ]; then
            echo main > "$cache"
        else
            gh api "repos/$repo/commits?sha=main&until=$at&per_page=1" --jq '.[0].sha // empty' \
                2>/dev/null > "$cache" || { rm -f "$cache"; return 1; }
        fi
    fi
    local ref
    ref=$(cat "$cache")
    [ -n "$ref" ] || return 1
    printf '%s' "$ref"
}

# A file of a repository as it is on main, with the XML comments removed, so a version
# named in a comment is never read as the version. Cached per run.
main_file() {
    local repo=$1 path=$2 ref
    local cache="$out/files/$repo/$path"
    if [ ! -f "$cache" ]; then
        ref=$(main_ref "$repo") || return 1
        mkdir -p "$(dirname "$cache")"
        gh api "repos/$repo/contents/$path?ref=$ref" -H 'Accept: application/vnd.github.raw' \
            2>/dev/null | perl -0pe 's/<!--.*?-->//gs' > "$cache.tmp" || {
            rm -f "$cache.tmp"
            return 1
        }
        mv "$cache.tmp" "$cache"
    fi
    cat "$cache"
}

# The path may name several files, separated by commas: the first one which has the pin
# answers. A repository which gives each platform module its own BOM keeps the platform
# version in the parent of those modules, one which does not keeps it in the root POM.
pin_file() {
    local repo=$1 paths=$2 how=$3 what=$4 path
    IFS=',' read -r -a path_list <<< "$paths"
    for path in "${path_list[@]}"; do
        if [ -n "$(read_pin_in "$repo" "$path" "$how" "$what")" ]; then
            printf '%s' "$path"
            return 0
        fi
    done
    return 1
}

read_pin() {
    local repo=$1 paths=$2 how=$3 what=$4 path
    path=$(pin_file "$repo" "$paths" "$how" "$what") || return 1
    read_pin_in "$repo" "$path" "$how" "$what"
}

read_pin_in() {
    local repo=$1 path=$2 how=$3 what=$4
    local pom
    pom=$(main_file "$repo" "$path") || return 1
    case "$how" in
        property)
            printf '%s' "$pom" | sed -n "s|.*<$what>\([^<]*\)</$what>.*|\1|p" | head -1 ;;
        parent)
            printf '%s' "$pom" | perl -0ne 'print $1 if /<parent>.*?<version>\s*([^<\s]+)\s*<\/version>/s' ;;
        project)
            local v
            v=$(printf '%s' "$pom" | perl -0pe 's/<parent>.*?<\/parent>//s' \
                | perl -0ne 'print $1 if /<version>\s*([^<\s]+)\s*<\/version>/s')
            if [ "$v" = '${revision}' ]; then
                v=$(printf '%s' "$pom" | sed -n 's|.*<revision>\([^<]*\)</revision>.*|\1|p' | head -1)
            fi
            printf '%s' "$v" ;;
        artifact)
            printf '%s' "$pom" \
                | perl -0ne "print \$1 if /<artifactId>\\Q$what\\E<\\/artifactId>\\s*<version>\\s*([^<\\s]+)\\s*<\\/version>/s" ;;
    esac
}

highest() { sort -V | tail -1; }

# Files which are documentation only, and files which only tests use: test sources, the
# modules with integration, migration or load tests, the coverage report and the test
# utilities.
documentation='(\.md$|^LICENSE$|^NOTICE$|^docs/|^readme/)'
tests='((^|/)src/test/|(^|/)([a-z-]*integration-tests?|migration-tests|load-test|test-coverage-report|test-utils)/)'
# Files which only the work on a repository uses: the workflows, the scripts and the
# configuration of Renovate. No published artifact contains them, so a repository which
# builds on this one gets nothing new from a change to them. A pom.xml is not one of them,
# because the published POM is made from it.
tooling='(^\.github/|^bin/|^renovate\.json$)'

# The kind of one commit, from the commit as the GitHub API returns it, or nothing for a
# commit which only sets a version of our own. The kinds are 'documentation' (touches
# nothing but documentation), 'test' (touches tests, and maybe documentation), 'tooling'
# (touches workflows, scripts or the configuration of Renovate, and maybe tests or
# documentation) and 'change' (everything else). The first three change no artifact.
kind_of_commit() {
    local detail=$1
    if printf '%s' "$detail" | jq -e --arg d "$documentation" \
            '.files | length > 0 and all(.[]; .filename | test($d))' > /dev/null; then
        echo documentation
    elif printf '%s' "$detail" | jq -e --arg d "$documentation" --arg t "$tests" \
            '.files | length > 0 and all(.[]; .filename | test($d) or test($t))' > /dev/null; then
        echo test
    elif printf '%s' "$detail" | jq -e --arg d "$documentation" --arg t "$tests" --arg o "$tooling" \
            '.files | length > 0 and all(.[]; .filename | test($d) or test($t) or test($o))' > /dev/null; then
        echo tooling
    elif ! only_own_versions "$detail"; then
        echo change
    fi
}

# The commits main of a repository has after a release, one per line as 'kind<tab>title'.
# The kinds are 'dependency' (made by Renovate) and those of kind_of_commit. Merges are
# left out, and so are the commits which only set a version of our own. With --at, main as
# it was then.
commits_since_release() {
    local repo=$1 release=$2 ref list sha author title detail kind
    local cache="$out/since/$repo/$release"
    if [ ! -f "$cache" ]; then
        mkdir -p "$(dirname "$cache")"
        ref=$(main_ref "$repo") || return 1
        list=$(gh api "repos/$repo/compare/$release...$ref" --jq '.commits[]
            | select((.parents | length) < 2)
            | [.sha, (.author.login // "-"), (.commit.message | split("\n")[0])] | @tsv' \
            2>/dev/null) || return 1
        : > "$cache.tmp"
        while IFS=$'\t' read -r sha author title; do
            [ -n "$sha" ] || continue
            case "$title" in
                "Set next version "*|"Prepare release "*) continue ;;
                "Raise main to "*" after the release of "*) continue ;;
            esac
            if [ "$author" = 'renovate[bot]' ]; then
                printf 'dependency\t%s\n' "$title" >> "$cache.tmp"
                continue
            fi
            detail=$(gh api "repos/$repo/commits/$sha" 2>/dev/null) || return 1
            kind=$(kind_of_commit "$detail")
            [ -z "$kind" ] || printf '%s\t%s\n' "$kind" "$title" >> "$cache.tmp"
        done <<< "$list"
        mv "$cache.tmp" "$cache"
    fi
    cat "$cache"
}

# Whether a commit changes nothing but the versions of VanillaBP and of the cockpit in POMs.
# The sync of a fork brings the version commits of a release over under a title of its own.
only_own_versions() {
    printf '%s' "$1" | jq -e '
        .files | length > 0 and all(.[];
            (.filename | endswith("pom.xml")) and has("patch")
            and ([.patch | split("\n")[] | select(test("^[+-]"))]
                 | all(.[]; test("^[+-]\\s*<(version|revision|business-cockpit\\.version|[a-z0-9-]*adapter[a-z-]*\\.version(\\.line-[0-9.]+)?)>"))))
        ' > /dev/null
}

count_kind() { printf '%s\n' "$1" | grep -c "^$2"$'\t' || true; }

# Made-up commits, each with the kind it has to get. Only the file names and the lines of
# a patch matter to kind_of_commit, so that is all a case gives. A case is
# 'kind|file:patch line,file:patch line'; the patch line may be empty.
self_test_cases=(
    'documentation|README.md:,docs/setup.png:'
    'test|core/src/test/java/ATest.java:,README.md:'
    'test|test-coverage-report/pom.xml:+  <module>x</module>'
    'tooling|.github/workflows/release.yaml:'
    'tooling|bin/check-the-chain.sh:'
    'tooling|renovate.json:'
    'tooling|.github/workflows/ci.yaml:,core/src/test/java/ATest.java:,AGENTS.md:'
    'change|pom.xml:+    <maven.compiler.release>21</maven.compiler.release>'
    'change|.github/workflows/ci.yaml:,pom.xml:+    <maven.compiler.release>21</maven.compiler.release>'
    'change|core/src/main/java/A.java:'
    'change|bin/check-the-chain.sh:,core/src/main/java/A.java:'
    'change|core/renovate.json:'
    '|pom.xml:+  <version>1.0.1-SNAPSHOT</version>'
)

# The open raises, one per line as 'pin<tab>target<tab>issue number'. Only issues which the
# app of vanillabp/ops opened count: anybody may open an issue in a public repository, and
# nobody may turn this check green with one. With --at there is no answer, because a raise is
# only known as it is today.
open_raises() {
    local cache="$out/raises"
    if [ ! -f "$cache" ]; then
        if [ -n "$at" ]; then
            : > "$cache"
        else
            gh issue list -R "${repos[0]}" --state open --label chain-raise --limit 50 \
                --json number,author,createdAt,body 2>/dev/null > "$cache.json" || return 1
            raises_in "$cache.json" > "$cache.tmp" || return 1
            mv "$cache.tmp" "$cache"
        fi
    fi
    cat "$cache"
}

raises_in() {
    jq -r --argjson days "$raise_covers_days" '.[]
        | select(.author.login == "app/vanillabp-ops")
        | select((now - (.createdAt | fromdate)) < $days * 86400)
        | .number as $n | (.body | split("\n")[0])
        | capture("^<!-- chain-raise: (?<pin>[a-z-]+) (?<to>[0-9][0-9A-Za-z.-]*) -->")
        | [.pin, .to, ($n | tostring)] | @tsv' "$1"
}

# Whether every given version is the target of a raise or older. A raise says nothing about a
# version which is newer than its target.
raise_covers() {
    local target=$1 value
    shift
    for value in "$@"; do
        [ "$(printf '%s\n%s\n' "$value" "$target" | highest)" = "$target" ] || return 1
    done
}

# Prints 'target<tab>issue number' of the raise of a pin, or nothing. Fails when the raises
# could not be read.
#
# Two raises of one pin can be open: a patch goes in while a minor waits for its answer. The
# higher target covers what the lower one covers, so it is the one to print.
raise_of() {
    local raises
    raises=$(open_raises) || return 1
    highest_raise "$1" "$raises"
}

highest_raise() {
    printf '%s\n' "$2" | awk -F'\t' -v p="$1" '$1 == p { print $2 "\t" $3 }' | sort -V | tail -1
}

# A case is 'covered or not|target|versions'.
raise_cases=(
    'covered|4.0.3|4.0.2.1 4.0.3'
    'covered|4.0.10|4.0.9 4.0.10'
    'not|4.0.3|4.0.2.1 4.0.4'
)

run_raise_self_test() {
    local case expected target versions got failed=0
    for case in "${raise_cases[@]}"; do
        IFS='|' read -r expected target versions <<< "$case"
        got=not
        # shellcheck disable=SC2086 # the versions are separated by blanks
        ! raise_covers "$target" $versions || got=covered
        if [ "$got" = "$expected" ]; then
            say "ok: $versions, $expected by a raise to $target"
        else
            say "WRONG: $versions, $got by a raise to $target"
            failed=1
        fi
    done
    for case in failure:yes timed_out:yes cancelled:no startup_failure:no action_required:no; do
        got=no
        ! failed_run "${case%:*}" || got=yes
        if [ "$got" = "${case#*:}" ]; then
            say "ok: a run which ended with ${case%:*}, somebody sees it: $got"
        else
            say "WRONG: a run which ended with ${case%:*}, somebody sees it: $got"
            failed=1
        fi
    done
    local today old
    today=$(utc_now)
    old=$(date -u -d '-8 days' +%Y-%m-%dT%H:%M:%SZ)
    jq -n --arg today "$today" --arg old "$old" '
        def issue($n; $who; $when; $text): {number: $n, author: {login: $who}, createdAt: $when, body: $text};
        [issue(1; "app/vanillabp-ops"; $today; "<!-- chain-raise: quarkus 4.0.3 -->\nThe raise."),
         issue(2; "somebody"; $today; "<!-- chain-raise: jacoco 9.9.9 -->"),
         issue(3; "app/vanillabp-ops"; $old; "<!-- chain-raise: spring-boot 4.2.2 -->"),
         issue(4; "app/vanillabp-ops"; $today; "A text without the first line.")]' > "$out/raises.json"
    got=$(raises_in "$out/raises.json")
    if [ "$got" = "$(printf 'quarkus\t4.0.3\t1')" ]; then
        say "ok: only the raise which the app opened this week counts"
    else
        say "WRONG: these raises count: $got"
        failed=1
    fi
    got=$(highest_raise quarkus "$(printf 'quarkus\t4.0.9\t1\njacoco\t9.9.9\t2\nquarkus\t4.0.10\t3')")
    if [ "$got" = "$(printf '4.0.10\t3')" ]; then
        say "ok: of two raises of one version the higher one counts"
    else
        say "WRONG: of two raises this one counts: $got"
        failed=1
    fi
    return "$failed"
}

run_self_test() {
    local case expected files detail got failed=0
    for case in "${self_test_cases[@]}"; do
        expected=${case%%|*}
        files=${case#*|}
        detail=$(printf '%s' "$files" | jq -Rc '{files: [split(",")[] | (index(":")) as $i
            | {filename: .[:$i], patch: .[$i + 1:]}]}')
        got=$(kind_of_commit "$detail")
        if [ "$got" = "$expected" ]; then
            say "ok: ${expected:-nothing} for $files"
        else
            say "WRONG: ${got:-nothing} instead of ${expected:-nothing} for $files"
            failed=1
        fi
    done
    return "$failed"
}

if [ -n "$self_test" ]; then
    self_test_failed=0
    run_self_test || self_test_failed=1
    run_raise_self_test || self_test_failed=1
    exit "$self_test_failed"
fi

# The versions of VanillaBP and of the cockpit, see decision 143 in the repository's
# DECISIONS.md. The version on main of the repository they come from is right, and so is
# a release of it as long as main has no change since then. Everything else has to move.
judge_own_pin() {
    local pin=$1 source=$2 pin_values=$3 current name value since changes line
    current=$(read_pin "$source" pom.xml project "")
    if [ -z "$current" ]; then
        not_answered "$pin: the version of $source could not be read, so nobody is judged."
        return
    fi
    local behind=() unknown=() released=()
    while IFS=$'\t' read -r name value _ _; do
        [ "$value" != "$current" ] || continue
        case "$value" in
            *-SNAPSHOT)
                behind+=("$name: $value is another SNAPSHOT than $current") ;;
            *)
                if ! since=$(commits_since_release "$source" "$value"); then
                    unknown+=("$name: the commits of $source since the release $value could not be read.")
                    continue
                fi
                changes=$(count_kind "$since" change)
                if [ "$changes" -eq 0 ]; then
                    released+=("$name: $value")
                else
                    behind+=("$name: $value, and ${source#vanillabp/} has $changes change(s) since that release")
                fi ;;
        esac
    done < "$pin_values"

    for line in "${unknown[@]}"; do
        not_answered "$pin: $line"
    done
    if [ "${#behind[@]}" -gt 0 ]; then
        found "$pin is at $current, and these have to follow:"
        for line in "${behind[@]}"; do
            say "  - $line"
        done
    elif [ "${#unknown[@]}" -eq 0 ] && [ "${#released[@]}" -gt 0 ]; then
        note "$pin is at $current, and there is no change since the release these name:"
        for line in "${released[@]}"; do
            say "  - $line"
        done
    elif [ "${#unknown[@]}" -eq 0 ]; then
        fine "$pin $current in all of them"
    fi
}

# The releases of a coordinate on Maven Central, without milestones, betas and release
# candidates: Renovate offers those to nobody here, so they are no reason to move.
central_path() {
    local group=${1%%:*} artifact=${1##*:}
    printf 'https://repo1.maven.org/maven2/%s/%s' "${group//.//}" "$artifact"
}
releases() {
    curl --silent --fail --max-time 30 "$(central_path "$1")/maven-metadata.xml" \
        | sed -n 's|.*<version>\([^<]*\)</version>.*|\1|p' \
        | grep -E '^[0-9]+(\.[0-9]+)*(\.Final)?$' | sort -V
}
# Maven Central keeps no release date in its metadata. The time the POM of the release
# was written is the closest thing, and it is what Renovate's waiting time counts from.
released_at() {
    local artifact=${1##*:}
    local date
    date=$(curl --silent --fail --head --max-time 30 \
        "$(central_path "$1")/$2/$artifact-$2.pom" \
        | sed -n 's/^[Ll]ast-[Mm]odified: *//p' | tr -d '\r')
    [ -n "$date" ] || return 1
    date -u -d "$date" +%Y-%m-%dT%H:%M:%SZ
}

# Whether renovate.json of a repository tells Renovate to leave a coordinate alone. That
# is a reason written down, so a pin it holds back is not a silent one. Both forms of
# matchPackageNames used here are understood: '/regex/' and a glob ending in '{/,}**'.
renovate_leaves_alone() {
    local repo=$1 coordinate=$2 config
    config=$(main_file "$repo" renovate.json) || return 1
    printf '%s' "$config" | jq -e --arg c "$coordinate" '
        [.packageRules[]?
         | select(.enabled == false)
         | .matchPackageNames[]?
         | if startswith("/") and endswith("/") then
             (.[1:-1] as $re | $c | test($re))
           else
             (sub("\\{/,\\}\\*\\*$"; "") as $p | ($c == $p) or ($c | startswith($p + ":")))
           end]
        | any' > /dev/null
}

dashboard() {
    local repo=$1
    local cache="$out/dashboard/$repo"
    if [ ! -f "$cache" ]; then
        mkdir -p "$(dirname "$cache")"
        gh issue list -R "$repo" --state open --search 'Dependency Dashboard in:title' \
            --json number,title,updatedAt,body --limit 5 2>/dev/null \
            | jq -c '[.[] | select(.title == "Dependency Dashboard")] | .[0] // empty' \
            > "$cache" || return 1
    fi
    cat "$cache"
}

# The pull requests which are open now, or with --at the ones which were open then.
open_pull_requests() {
    local repo=$1
    local cache="$out/pulls/$repo"
    if [ ! -f "$cache" ]; then
        mkdir -p "$(dirname "$cache")"
        if [ -z "$at" ]; then
            gh pr list -R "$repo" --state open --limit 100 --json number,title,body \
                2>/dev/null > "$cache" || { rm -f "$cache"; return 1; }
        else
            gh pr list -R "$repo" --state all --limit 300 \
                --json number,title,body,createdAt,closedAt 2>/dev/null \
                | jq --arg t "$at" '[.[] | select(.createdAt <= $t
                                     and (.closedAt == null or .closedAt > $t))]' \
                > "$cache" || { rm -f "$cache"; return 1; }
        fi
    fi
    cat "$cache"
}

asked_at=$(utc_now)
say "# Chain check of ${asked_at}"
say
say "Main branches of: ${repos[*]#vanillabp/}, and phactum/mongodb-changesets for the runs and the snapshot."
if [ -n "$at" ]; then
    say
    say "Questions 1 and 2 read main as it was at $at:"
    for repo in "${repos[@]}"; do
        say "- $repo at $(main_ref "$repo" || echo 'no commit found')"
    done
fi

# ---------------------------------------------------------------------------------------
say
say "## 1. Do the six repositories name the same version?"
say
for pin_line in "${pins[@]}"; do
    IFS='|' read -r pin coordinate reason <<< "$pin_line"
    : > "$out/pin-$pin"
    for read_line in "${reads[@]}"; do
        IFS='|' read -r rpin repo path how what label <<< "$read_line"
        [ "$rpin" = "$pin" ] || continue
        name=${repo#vanillabp/}${label:+ ($label)}
        value=$(read_pin "$repo" "$path" "$how" "$what")
        if [ -z "$value" ]; then
            not_answered "$pin: nothing found in $repo, ${path//,/ or } ($how $what). Has the pin been renamed?"
            continue
        fi
        path=$(pin_file "$repo" "$path" "$how" "$what")
        printf '%s\t%s\t%s\t%s\n' "$name" "$value" "$repo" "$path" >> "$out/pin-$pin"
    done
    distinct=$(cut -f2 "$out/pin-$pin" | sort -u)
    count=$(printf '%s\n' "$distinct" | grep -c . || true)
    case "$pin" in
        vanillabp)
            judge_own_pin "$pin" vanillabp/adapter-platform-integration "$out/pin-$pin"
            continue ;;
        business-cockpit)
            judge_own_pin "$pin" vanillabp/business-cockpit "$out/pin-$pin"
            continue ;;
    esac
    if [ "$count" -gt 1 ]; then
        raise_line=$(raise_of "$pin") || {
            not_answered "$pin is not the same everywhere, and whether a raise is under way could not be read."
            continue
        }
        IFS=$'\t' read -r target issue <<< "$raise_line"
        # shellcheck disable=SC2086 # one version per word
        if [ -n "$target" ] && raise_covers "$target" $distinct; then
            note "$pin is not the same everywhere, and the raise to $target is under way: https://github.com/${repos[0]}/issues/$issue"
        else
            found "$pin is not the same everywhere. $reason"
            [ -z "$target" ] || say "  - the raise to $target does not cover it: one of them is newer"
        fi
        while IFS=$'\t' read -r name value _ _; do
            say "  - $name: $value"
        done < "$out/pin-$pin"
        say "  - highest: $(printf '%s\n' "$distinct" | highest). Which one is right is not decided here."
    elif [ "$count" -eq 1 ]; then
        fine "$pin $distinct in all of them"
    fi
done
say
say "Not compared, on purpose:"
for line in "${not_compared[@]}"; do
    say "- $line"
done

# ---------------------------------------------------------------------------------------
say
say "## 2. Has a pin stayed behind without anybody saying so?"
say
if [ -n "$at" ]; then
    note "The dependency dashboards are only known as they are today, so with --at they are not read."
fi
for pin_line in "${pins[@]}"; do
    IFS='|' read -r pin coordinate reason <<< "$pin_line"
    [ "$coordinate" != "-" ] || continue
    all_releases=$(releases "$coordinate")
    if [ -z "$all_releases" ]; then
        not_answered "$pin: Maven Central did not answer for $coordinate."
        continue
    fi
    # one verdict per repository, even when a repository names the pin twice
    while IFS=$'\t' read -r repo value path; do
        name=${repo#vanillabp/}

        # The releases above the pin. The newest is what an update would bring today, and
        # the newest which is older than Renovate's waiting time is the one Renovate should
        # already have offered. A pin can be overdue while the newest release is still
        # young: 3.39.3 stayed for a week while 3.39.4 and 3.39.5 came out, and a release of
        # the day before would have hidden that. With --at, a release which came out after
        # that time does not count.
        newest=""
        newest_at=""
        overdue=""
        overdue_at=""
        undated=""
        for candidate in $(printf '%s\n' "$all_releases" | tac); do
            [ "$candidate" != "$value" ] || break
            [ "$(printf '%s\n%s\n' "$value" "$candidate" | highest)" != "$value" ] || break
            when=$(released_at "$coordinate" "$candidate") || when=""
            if [ -z "$when" ]; then
                undated="$undated $candidate"
                continue
            fi
            if [ -n "$at" ] && [ "$(epoch "$when")" -gt "$(epoch "$at")" ]; then
                continue
            fi
            if [ -z "$newest" ]; then
                newest=$candidate
                newest_at=$when
            fi
            if [ "$(days_since "$when")" -ge "$renovate_wait_days" ]; then
                overdue=$candidate
                overdue_at=$when
                break
            fi
        done

        # Is Renovate reading this pin at all? Its dashboard lists every dependency it
        # found, with the version it found. A pin it does not list, or lists with another
        # version long after main changed it, is a pin nobody will ever be offered an
        # update for.
        if [ -z "$at" ] && ! renovate_leaves_alone "$repo" "$coordinate"; then
            board=$(dashboard "$repo")
            if [ -z "$board" ]; then
                found "$name has no open Dependency Dashboard, so nothing says whether Renovate still visits it."
            elif ! printf '%s' "$board" | jq -r .body | grep -qF "\`$coordinate $value\`"; then
                board_at=$(printf '%s' "$board" | jq -r .updatedAt)
                changed_at=$(gh api "repos/$repo/commits?sha=main&path=$path&per_page=1" \
                    --jq '.[0].commit.committer.date' 2>/dev/null)
                listed=$(printf '%s' "$board" | jq -r .body \
                    | sed -n "s|.*\`$coordinate \([^\`]*\)\`.*|\1|p" | sort -u | tr '\n' ' ')
                if [ -n "$changed_at" ] && [ "$(hours_since "$changed_at")" -lt "$dashboard_wait_hours" ]; then
                    note "$name: the dashboard does not show $coordinate $value yet, and $path changed on $changed_at. Renovate reads it in the next night."
                elif [ -n "$listed" ]; then
                    found "$name pins $coordinate $value, and its Dependency Dashboard still shows ${listed% }. The dashboard was last written on $board_at, $path last changed on ${changed_at:-an unknown date}. Renovate has not read the POM since."
                else
                    found "$name pins $coordinate $value in $path, and its Dependency Dashboard (written on $board_at) does not list $coordinate at all. Renovate does not see this pin."
                fi
            fi
        fi

        if [ -n "$undated" ]; then
            not_answered "$name: $pin $value, and Maven Central gives no date for$undated."
        fi
        if [ -z "$newest" ]; then
            [ -n "$undated" ] || fine "$name: $pin $value is the newest release"
            continue
        fi
        if [ -z "$overdue" ]; then
            note "$name: $pin $value, $newest was released on $newest_at, $(days_since "$newest_at") days ago. Renovate waits for it."
            continue
        fi
        age=$(days_since "$overdue_at")
        if renovate_leaves_alone "$repo" "$coordinate"; then
            note "$name: $pin $value, $overdue was released on $overdue_at. renovate.json tells Renovate to leave $coordinate alone, and says why."
            continue
        fi
        pulls=$(open_pull_requests "$repo") || {
            not_answered "$name: $pin $value, $overdue was released on $overdue_at, and the open pull requests could not be read."
            continue
        }
        raise_line=$(raise_of "$pin") || {
            not_answered "$name: $pin $value, $overdue was released on $overdue_at, and whether a raise is under way could not be read."
            continue
        }
        IFS=$'\t' read -r target issue <<< "$raise_line"
        if [ -n "$target" ] && [ "$target" != "$value" ] && raise_covers "$target" "$value"; then
            note "$name: $pin $value, the raise to $target is under way: https://github.com/${repos[0]}/issues/$issue"
            continue
        fi
        # A pull request of Renovate names each package and its step in a table, as in
        # "`3.39.3` → `3.40.0`". One which starts from the pin moves it, whatever it moves
        # it to.
        pr=$(printf '%s' "$pulls" | jq -r --arg c "$coordinate" --arg v "$value" \
            '[.[] | select((.body // "" | contains($c)) and (.body // "" | contains("`" + $v + "` → `")))]
             | .[0] | if . then "#\(.number) \(.title)" else empty end')
        if [ -n "$pr" ]; then
            fine "$name: $pin $value, pull request $pr moves it"
            continue
        fi
        where=""
        if [ -z "$at" ]; then
            board=$(dashboard "$repo")
            where=" Its Dependency Dashboard does not mention $overdue."
            if printf '%s' "$board" | jq -r '.body // ""' | grep -qF "$overdue"; then
                where=" Its Dependency Dashboard mentions $overdue, so Renovate knows and holds it back."
            fi
        fi
        found "$name pins $pin $value. $overdue was released on $overdue_at, $age days ago, and no open pull request moves the pin.$where Newest release: $newest of $newest_at."
    done < <(awk -F'\t' '!seen[$3]++ { print $3 "\t" $2 "\t" $4 }' "$out/pin-$pin")
done

# ---------------------------------------------------------------------------------------
say
say "## 3. Was the newest run on main green?"
say
for line in "${watched[@]}"; do
    read -r repo _ _ <<< "$line"
    # Runs of main started by a push, the clock or a person. A run started by another run
    # reports about that run, and pull-request runs are not about main.
    runs=$(gh api "repos/$repo/actions/runs?branch=main&exclude_pull_requests=true&per_page=100" \
        --jq '[.workflow_runs[]
               | select(.event == "push" or .event == "schedule" or .event == "workflow_dispatch")
               | {name, status, conclusion, head_sha, created_at, html_url}]' 2>/dev/null)
    if [ -z "$runs" ]; then
        not_answered "$repo: the list of runs could not be read."
        continue
    fi
    printf '%s' "$runs" > "$out/runs-${repo//\//_}"
    if [ "$(printf '%s' "$runs" | jq length)" -eq 0 ]; then
        found "$repo has no run on main among the newest hundred."
        continue
    fi
    while IFS=$'\t' read -r workflow; do
        # The nightly chain check does not judge its own last run. That run failed for what it
        # found then, so asking about it would find "the chain check failed" every night from the
        # first finding on, even when nothing else is wrong any more. Run by hand, the script
        # still reports it.
        if [ "$repo" = "${GITHUB_REPOSITORY:-}" ] && [ "$workflow" = "${GITHUB_WORKFLOW:-}" ]; then
            continue
        fi
        newest=$(printf '%s' "$runs" | jq -c --arg w "$workflow" '[.[] | select(.name == $w)] | .[0]')
        done_run=$(printf '%s' "$runs" | jq -c --arg w "$workflow" \
            '[.[] | select(.name == $w and .status == "completed")] | .[0] // empty')
        running=""
        if [ "$(printf '%s' "$newest" | jq -r .status)" != "completed" ]; then
            running=" A newer run is $(printf '%s' "$newest" | jq -r .status) since $(printf '%s' "$newest" | jq -r .created_at)."
        fi
        if [ -z "$done_run" ]; then
            note "$repo, $workflow: no finished run yet.$running"
            continue
        fi
        IFS='|' read -r conclusion sha created url <<< "$(printf '%s' "$done_run" \
            | jq -r '[(.conclusion // ""), .head_sha[0:8], .created_at, .html_url] | join("|")')"
        if [ "$conclusion" = "success" ]; then
            fine "$repo, $workflow: success on $sha, started $created, $(days_since "$created") days ago.$running"
        else
            not_successful "$conclusion" "$repo, $workflow: $conclusion on $sha, started $created. $url$running"
        fi
    done < <(printf '%s' "$runs" | jq -r '[.[].name] | unique | .[]')
done

# ---------------------------------------------------------------------------------------
say
say "## 4. Does the published snapshot belong to the head of main?"
say
for line in "${watched[@]}"; do
    # the name of the workflow has blanks in it, so it is the last field and takes the rest
    read -r repo group artifact workflow <<< "$line"
    head=$(gh api "repos/$repo/commits/main" --jq '[.sha, .commit.committer.date] | @tsv' 2>/dev/null)
    if [ -z "$head" ]; then
        not_answered "$repo: the head of main could not be read."
        continue
    fi
    IFS=$'\t' read -r head_sha head_at <<< "$head"
    version=$(read_pin "$repo" pom.xml project "")
    case "$version" in
        *-SNAPSHOT) ;;
        "")
            not_answered "$repo: the version of pom.xml could not be read."
            continue ;;
        *)
            note "$repo is at $version, which is no snapshot. Question 3 is all there is."
            continue ;;
    esac

    # the run of the publish workflow for exactly this commit
    runs_file="$out/runs-${repo//\//_}"
    publish=""
    [ ! -f "$runs_file" ] || publish=$(jq -c --arg s "$head_sha" --arg w "$workflow" \
        '[.[] | select(.name == $w and .head_sha == $s)] | .[0] // empty' \
        "$runs_file")
    if [ -z "$publish" ]; then
        found "$repo: the head of main, ${head_sha:0:8} of $head_at, has no publish run. The snapshot $version is older than main."
        continue
    fi
    # '|' and not a tab: a tab is white space to 'read', and an empty conclusion would
    # shift every field after it
    IFS='|' read -r p_status p_conclusion p_created p_url <<< "$(printf '%s' "$publish" \
        | jq -r '[.status, (.conclusion // ""), .created_at, .html_url] | join("|")')"
    if [ "$p_status" != "completed" ]; then
        note "$repo: the publish run of ${head_sha:0:8} is $p_status since $p_created."
        continue
    fi
    if [ "$p_conclusion" != "success" ]; then
        not_successful "$p_conclusion" "$repo: the publish run of ${head_sha:0:8} ended with $p_conclusion, so $version is older than main. $p_url"
        continue
    fi
    # The snapshot itself. The metadata of the version says when it was last written.
    path="${group//.//}/$artifact/$version/maven-metadata.xml"
    metadata=$(curl --silent --fail --max-time 30 \
        "https://central.sonatype.com/repository/maven-snapshots/$path") || {
        not_answered "$repo: $group:$artifact:$version could not be read from the snapshot repository of Maven Central."
        continue
    }
    stamp=$(printf '%s' "$metadata" | sed -n 's|.*<lastUpdated>\([0-9]\{14\}\)</lastUpdated>.*|\1|p' | tail -1)
    if [ -z "$stamp" ]; then
        not_answered "$repo: the metadata of $group:$artifact:$version names no time."
        continue
    fi
    snapshot_at=$(date -u -d "${stamp:0:8} ${stamp:8:2}:${stamp:10:2}:${stamp:12:2}" +%Y-%m-%dT%H:%M:%SZ)
    if [ "$(epoch "$snapshot_at")" -lt "$(epoch "$p_created")" ]; then
        found "$repo: $group:$artifact:$version was written on $snapshot_at, before the publish run of the head of main started on $p_created."
    else
        fine "$repo: $artifact:$version written on $snapshot_at, the head ${head_sha:0:8} was published by the run of $p_created"
    fi
done

# ---------------------------------------------------------------------------------------
say
say "## 5. What is not released yet?"
say
say "For planning a release: which repositories have something a release would bring."
say
released_repos=(vanillabp/adapter-platform-integration vanillabp/business-cockpit-spi-for-java "${repos[@]}")
for repo in "${released_repos[@]}"; do
    [ -z "$at" ] || { note "Not asked with --at."; break; }
    name=${repo#vanillabp/}
    if ! release=$(gh api "repos/$repo/releases/latest" --jq .tag_name 2>"$out/release-error"); then
        if grep -q 'HTTP 404' "$out/release-error"; then
            say "- $name: never released"
        else
            not_answered "$name: the latest release could not be read."
        fi
        continue
    fi
    if ! since=$(commits_since_release "$repo" "$release"); then
        not_answered "$name: the commits since the release $release could not be read."
        continue
    fi
    changes=$(count_kind "$since" change)
    updates=$(count_kind "$since" dependency)
    docs=$(count_kind "$since" documentation)
    test_only=$(count_kind "$since" test)
    tooling_only=$(count_kind "$since" tooling)
    if [ $((changes + updates + docs + test_only + tooling_only)) -eq 0 ]; then
        say "- $name: nothing since $release"
        continue
    fi
    say "- $name, since $release: $changes change(s), $updates dependency update(s), $test_only test commit(s), $tooling_only tooling commit(s), $docs documentation commit(s)"
    printf '%s\n' "$since" | awk -F'\t' '$1 != "documentation" { print "  - " $1 ": " $2 }'
done

# ---------------------------------------------------------------------------------------
say
if [ "$red_builds" -gt 0 ]; then
    say "$red_builds red build(s) are named above. They do not make this check red: the workers of vanillabp/ops go through the failed runs of these repositories."
    say
fi
if [ "$findings" -gt 0 ]; then
    say "Found $findings thing(s), and $unanswered question(s) were not answered. Asked at $asked_at, done at $(utc_now)."
    exit 1
fi
if [ "$unanswered" -gt 0 ]; then
    say "Nothing found, but $unanswered question(s) were not answered, so this is not green. Asked at $asked_at, done at $(utc_now)."
    exit 2
fi
say "Nothing found. Asked at $asked_at, done at $(utc_now)."
exit 0
