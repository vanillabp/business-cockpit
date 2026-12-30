### The key of the shell starts with `business-cockpit`, and its old name works

An addendum to decision 30, decided by the maintainer on 2026-12-29.

`application.spa-default-file` is from 2023 and older than decision 30. Its prefix says nothing, and it may
meet a section `application` of the application itself. It is `business-cockpit.spa-default-file` since 1.1.

- The old name is read where the new one is not set. An application changes nothing, and one line at INFO
  names the new key.
- If both hold different values, the start ends. One of them would be ignored without a word.
- The value `none` says that this application delivers no user interface, for example because an nginx
  behind a route of the cockpit does. The start warned about the missing key every time, and nothing
  could silence it.

`workerId`, `bpms-api.*` and `mongodb.*` do not start with the prefix either. They stay: more
applications use them, their names say what they are about, and a new name would bring little.

Where this is referred to: `SpaDefaultFile`, `StartupConfigurationCheck`, `UPGRADE.md`.
