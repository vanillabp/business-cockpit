### The dev shell simulator answers 401 if nobody is signed in, as the cockpit does

Decided by the maintainer on 2026-12-23.

This entry replaces one half sentence of decision 112, "and 200 without a body if nobody is signed
in" in its point 3. Everything else in decision 112 stays as it is.

`GET /official-api/gui/api/v1/app/current-user` of the simulator now answers 401 if the request
carries no login. A user who is no longer in the configuration of the simulator counts as nobody, so
that request gets 401 too.

The cockpit answers 401 to `GET /gui/api/v1/app/current-user` without a login since it runs on Spring
MVC. Only its OpenAPI file, `apis/official-gui-api/openapi/v1.yaml`, still promised 200 without a
body, and decision 112 followed that file. The file is corrected and names the 401 now, so the
simulator follows the cockpit and the file again.

A user interface can take the empty answer for "nobody is signed in" and miss the 401. Such a mistake
should show up in the dev shell and not first at the cockpit.

The price: a dev shell asks before the developer has chosen a user. It has to take the 401 for
"nobody", and a browser writes a line about the 401 into its console. The simulator 1.0.0 still
answers 200 without a body, so a dev shell which runs with both versions has to know both answers.

The paths `/dev-shell/user/` and `/dev-shell/user/details`, which only the simulator has, still
answer 404 if nobody is signed in.

Where it shows: `OfficialApiCurrentUserController`,
`TheSimulatorAnswersTheUserSignedInLikeTheCockpitTest`, the README of
`development/dev-shell-simulator`, and `dev-shell-simulator-api.yaml`.
