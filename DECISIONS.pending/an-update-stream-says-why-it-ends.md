### An update stream says why it ends, and a user has a limited number of them

This entry adds to decision 48. Before, a stream without an end of its sign-in stayed open as long
as the tab. It now ends earlier when its user logs out or opens too many.

A browser could not tell a stream which the cockpit ended from a
connection which broke. After the first it should connect again at once, after the second it should
wait.

Also, a user could open any number of streams, and a logout ended none of them.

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
- A user has at most `business-cockpit.gui-sse.max-streams-per-user` streams, 20 by default. If they
  open one more, the oldest ends with the reason `TOO_MANY_STREAMS`. Its tab connects again only when
  the user comes back to it, or the tabs would push each other out all the time. An `EventSource`
  connects again by itself, so this event also carries a `retry` of one minute.
- A logout ends the streams of its user with the reason `LOGOUT`, in every browser. The tab waits a
  second and connects again once. On 401 its login is over. In another browser the login still stands,
  and its stream goes on. The second is needed because the streams end before the browser has the
  answer which removes the cookie, and until then the cookie still opens a stream.
- `CloseUpdateStreamsAtLogout` does this. The library brings it as a bean and adds it to no chain,
  because the application writes the chains (decision 76). It reads the user from the login cookie:
  Spring Security answers a logout before the cookie has been read.
- The browser is told on a thread of its own. A write to a stalled browser can hang, and neither a
  logout nor a tab which opens a new stream may wait for it. The shutdown waits two seconds at most, for
  all streams together, before the web server goes on.

#### What it costs

- Both count per instance of the cockpit. With several instances a user can have the limit at each of
  them, and a logout ends the streams at the instance which answers it. The others end when their
  token expires.
- An application with chains of its own adds the bean to its logout. Without it a logout ends no
  stream, as before.

#### Where it applies

- `UpdateStreams`, `UpdateEmitter` and `LoginApiController` in `business-cockpit`
- `CloseUpdateStreamsAtLogout`, and `GuiSecurityConfiguration` of `container`, which adds it to both
  chains
- `AStreamTheServerEndsSaysWhyTest` and `TheUpdateStreamAsItsOpenApiFileSaysTest`
- the skill `business-cockpit-creator` in `vanillabp/skills`, `references/gui-api.md`, and the wiki pages
  `Security` and `Configuration`

