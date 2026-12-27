### The chain check is red only for what nobody works on

Decided by the maintainer on 2026-12-27. This entry changes decision 35, which makes the chain check
red for every red run on main and for every difference of versions.

From October to December 2026 the check found something in about 35 nights. About 11 were about
different versions, because Renovate raises a version in each repository on its own and the last one
followed days later. 8 were the days after a release. Most others were one red build which had an
issue of its own. A check which is red most of the time is not read any more.

**A raise covers a difference.** When Renovate offers a version of the chain in one repository, a
worker of `vanillabp/ops` raises it in all repositories together and merges when all are green. While it
works, it keeps one issue open in this repository, with the label `chain-raise` and the pin and the
target in the first line of its text: `<!-- chain-raise: quarkus 4.0.3 -->`. The check reads that issue.
A repository which is at the target or behind it is covered. A repository which is ahead of the target
is a finding. A patch can be raised while a minor waits for its answer. Then two issues are open for one
version, and the higher target counts.

**Not every issue counts.** Anybody may open an issue in a public repository. So only issues of the app
`vanillabp-ops` count, and only for seven days. A raise which takes longer is stuck or waits for an
answer, and then the check says so by turning red.

**A failed run is named and does not count.** Question 3 still lists every run on main which failed, and
question 4 every publish which failed. The workers of `vanillabp/ops` go through the failed runs of every
repository, `phactum/mongodb-changesets` included. In most repositories the nightly workflow or
`main-build-issue.yaml` opens an issue as well. A run which was cancelled has neither a worker nor an
issue, so it stays a finding. So does a snapshot which is older than main without a failed run.

Places which rely on this entry:

- `bin/check-the-chain.sh`, the head comment and the questions 1 to 4
- `README.md`, the paragraph about the workflow `Chain check`

