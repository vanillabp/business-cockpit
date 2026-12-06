### A queued notification is checked again before it is sent - supersedes one point of decision 129

Decision 129 says under "What stays as it was" that a queued notification is sent with the task as
it is at the time of sending. The recipients and what they may see were not checked again.

A notification waits in the outbox until a cycle sends it, and a failed delivery waits longer. In
that time the task may have changed and so may the recipient. Right before the poller sends, it now
checks each waiting notification against the task and the recipient as they are now
(`NotificationScanner.whyNoLongerDue`). The rules are the ones of the planning:

- The recipient is still one: the user directory knows them, and they used the cockpit within
  `business-cockpit.notification.recipients-active-within`.
- The task still lets the notification through this medium: `FORCE`, else not `SUPPRESS`, else the
  setting of the user.
- `CREATED` and `CANDIDATE_USER` need a task which has not ended. `CREATED` needs a recipient who
  still sees the task in the way the planning asks for. `CANDIDATE_USER` needs a recipient who is
  still a candidate by name and not excluded.
- `COMPLETED` and `CANCELED` need a recipient who is still the assignee.

What the planning reads from the moment of the change is not checked again: whether the change was
new since the last scan, and who caused it.

A notification which no longer fits is dropped, and so is one whose task no longer exists. A dropped
entry is neither sent nor retried. It is not marked as sent, because no mail went out. Instead it
gets two fields of its own: `droppedAt`, the time it was dropped, and `droppedBecause`, the check it
failed in words, like "the user no longer sees the task". So operations can tell a sent mail from a
dropped one in `notification_outbox`. The poller logs each drop at DEBUG.

The outbox now has three states: waiting (neither `sentAt` nor `droppedAt`), sent (`sentAt`) and
dropped (`droppedAt`). The query for waiting entries and the claim of an entry both ask for a
missing `droppedAt`. The cleanup removes dropped entries after the same time as sent ones,
`business-cockpit.notification.cleanup-sent-older-than`.

No changeset is needed. A document stored before has no `droppedAt`, and MongoDB matches a missing
field with `null`, so it counts as waiting or sent as before. The index for waiting entries starts
with `sentAt`, and a dropped entry stays in it until the cleanup, which costs only a filter on few
documents. The cleanup reads `droppedAt` without an index. The collection holds the entries of the
retention time only, 48 hours by default, so that scan stays small.

A cockpit before 1.0 does not know `droppedAt`. If it runs against a database with dropped entries,
next to a 1.0 node or after a rollback, it sends them as waiting entries, as long as their delivery
attempts are not used up. Nothing in this repository can change an older release, so this is a
price of the decision.

The recipients are read once per drain of the outbox, the same way the planning reads them once per
cycle.

Where this decision is referred to:

- `NotificationPoller` and `NotificationScanner`, which say it in their own words.
- decision 129, whose point "A queued notification is sent with the task as it is at the time of
  sending" gets "superseded by decision <n>" when this entry is numbered.

