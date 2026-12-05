### The skill which generates a cockpit lives in vanillabp/skills - supersedes decision 27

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

Where this decision is referred to:

- `AGENTS.md`, the section "The skill which generates a cockpit lives elsewhere".
- decision 27, whose heading gets "superseded by decision <n>" when this entry is numbered.

