# Official GUI API

What a user interface reads from the cockpit: the two lists, one user task, one business case, the
history of both, and the workflow modules it may load components from. The interface of the user task forms as well.

The file also holds the user signed in, `GET /app/current-user`, because a workflow module asks
the cockpit for it with the user's cookie, for example to tell whether another user claimed a
task. `PUT /app/current-user/language` stores the language that user picked. The update stream, the
settings and rights of the user and the information about the application are in the cockpit's own file,
[`business-cockpit/src/main/resources/api/gui/v1.yaml`](../../business-cockpit/src/main/resources/api/gui/v1.yaml).
A user interface generates its client from both files.

`server` is what the cockpit implements. [`client`](./client) holds the Java clients a workflow
module calls the cockpit with, one module per platform. The TypeScript client, once published as
`@vanillabp/bc-official-gui-client`, is no longer built here. A user interface generates its own
from `openapi`, see decision 63 in the repository's [DECISIONS.md](../../DECISIONS.md).

Built as part of the reactor build described in the [root README](../../README.md#building-it).
