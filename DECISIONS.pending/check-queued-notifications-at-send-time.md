### A queued notification is checked again before it is sent - supersedes one point of decision 129

Decision 129 says under "What stays as it was" that a queued notification is sent with the task as
it is at the time of sending. The recipients and what they may see were not checked again.

A notification waits in the outbox until a cycle sends it, and a failed delivery waits longer. In
that time the task may have changed and so may the recipient. Right before the poller sends, it now
checks each waiting notification against the task and the recipient as they are now
(`NotificationScanner.isStillDue`). The rules are the ones of the planning:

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

A notification which no longer fits is dropped like one whose task is gone. It is marked as sent, so
it is neither sent nor retried. The poller logs it at DEBUG.

The recipients are read once per drain of the outbox, the same way the planning reads them once per
cycle.

Where this decision is referred to:

- `NotificationPoller` and `NotificationScanner`, which say it in their own words.
- decision 129, whose point "A queued notification is sent with the task as it is at the time of
  sending" gets "superseded by decision <n>" when this entry is numbered.

