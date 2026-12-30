### A stalled browser holds up nobody else, and its stream ends once it is too far behind

This entry adds to decision 48. The cockpit wrote the updates and the pings of all streams one after
the other on one thread. A write to a browser which reads nothing any more does not come back until
the web server gives up. Until then the browsers behind it got nothing.

#### What is decided

- Each stream is written to on a virtual thread of its own.
- Only one update or ping per stream is on its way at a time. While it is, the next tick skips the
  stream and its events wait. So the events keep their order, and a stalled browser keeps one thread.
- If more than 1,000 events wait behind such a write, the stream ends. The number is a constant. A
  stream whose browser reads may have more events waiting, for example after a mass change.
- The stream ends without `CLOSING`, because nothing can be written to it. Its browser takes that for a
  lost connection, connects again and gets a reload event for every list.

#### What it costs

- A browser which is only slow and gets a mass change loads its lists again instead of getting each
  change.

#### Where it applies

- `UpdateStreams` and `UpdateEmitter` in `business-cockpit`
- `AStalledBrowserHoldsUpNobodyElseTest`

