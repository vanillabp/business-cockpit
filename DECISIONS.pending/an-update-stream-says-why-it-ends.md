### An update stream says why it ends

This entry adds to decision 48. A browser could not tell a stream which the cockpit ended from a
connection which broke. After the first it should connect again at once, after the second it should
wait.

#### What is decided

- Before the cockpit ends a stream on purpose, it sends the event `CLOSING`. It is the last event of
  the stream, and its `reason` says what the browser does next. The reasons are the schema
  `ClosingReason` of `business-cockpit/src/main/resources/api/gui/v1.yaml`.
- A stream which ends without `CLOSING` was lost. The browser waits 1, 2, 4 and at most 15 seconds
  before it tries again. On 401 it logs in again. A reason it does not know counts as lost.
- The event is additive. A user interface which does not know it works as before.
- A request for a stream with an expired sign-in gets 401. The cockpit accepts a token for a minute
  after it expired, because clocks differ. In that minute a stream would end at once and ask its
  browser to connect again, over and over.

#### Where it applies

- `UpdateStreams`, `UpdateEmitter` and `LoginApiController` in `business-cockpit`
- `AStreamTheServerEndsSaysWhyTest`
- the skill `business-cockpit-creator` in `vanillabp/skills`, `references/gui-api.md`, and the wiki page
  `Security`

