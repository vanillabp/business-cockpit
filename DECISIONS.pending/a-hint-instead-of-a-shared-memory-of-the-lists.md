### A stream hints that somebody lost the sight of an entity, and the browser decides whether that concerns it

This entry adds to decision 48. An update stream remembers what the lists of its person showed, and so
it can tell a browser to drop a task which was taken away. That memory lives in one instance. With
several instances another one may answer the list, and then the stream did not know and said nothing.
The row stayed until the list loaded again for another reason.

#### What is decided

The instances exchange nothing. The browser always knows which rows it shows, and every instance sees
every change. So the browser decides.

- **The write is marked.** If somebody loses the sight of a user task or a case by a write, the same
  write stores a mark in the field `lostSight`. The change event of MongoDB carries it to every
  instance. Compared are the fields the visibility reads, before and after the change.
- **In doubt it counts as a loss.** Nobody knows at the write who belongs to a group. So a group
  which is no longer a candidate counts as a loss, although a member may have another reason left. An
  additional hint does no harm.
- **The hint goes to every stream whose person may not see the entity.** Its event is
  `NoLongerVisible`. A stream which may see the entity, or which knows that its browser shows it, gets
  the normal event and no hint.
- **The hint names no id.** Decision 48 wants that nobody learns the id of an entity they may not see.
  So the hint carries `rowHash`, a keyed hash, and each entry of a list carries the same value. The key
  is derived from the signing key of the login token, which all instances share. The id of the user is
  part of the hash, so two users cannot compare theirs.
- **A stream asks every list when it opens.** The lists say what they may show the user, through
  `UserTaskListView` and `WorkflowListView`. So a stream knows from its start about a list which shows
  more than the default view, whichever instance answers it.

The memory of shown ids stays. User interfaces which do not know the hint rely on it.

#### How the mark gets into the write

A save always changes an entity which was read before, and the version check makes sure that it
replaces exactly that state. So the entity remembers who could see it when it was read, and a callback
of Spring Data compares when it is saved (`LostSightCallbacks`). It costs no additional read and no
additional write, and `AWriteWhichTakesTheSightAwayIsMarkedTest` counts the commands. Giving a task back
is an update without the entity. It decides with the task its caller has just read.

The mark belongs to one write. A save drops the mark of an earlier write, because the entities do not
map the field. Every update clears it, through `LatestChange.recordIn`, and so does marking a task as
read. MongoDB would not need the clearing. Azure Cosmos DB sends the whole document after every update,
and there an old mark would look like a new one.

The mark is a new random value each time. MongoDB leaves a field which keeps its value out of the change
event.

#### What it does not do

- A list which reads something from its request cannot say what it shows when a stream opens. It is left
  out, with one warning in the log. Its browser misses new and changed entries outside the other views
  if another instance answered the list. An entry which is taken away still leaves the list.
- An entity which is deleted from the database sends no hint. The cockpit never deletes one.
- On Azure Cosmos DB a change event brings the document as it is when it is read. A second change right
  after the loss clears the mark, and the hint is not sent.
- The write only compares who the entity names. If a view of an application leaves out claimed tasks,
  "assigned to nobody" for example, a claim takes the task out of that view, and nobody it names loses
  the sight of it. So there is no hint. The browser still gets the normal event if the default view
  shows the task to its person.

#### Other ways

- The instances tell each other through MongoDB which ids a list showed: one write per list request.
- The browser names the instance of its stream, and the other instance forwards to it: it needs a
  directory of the instances and a protected interface between them.
- The state before a change from the change stream: it needs pre-images on every collection, and Azure
  Cosmos DB has none.
- Sticky sessions: not every ingress offers them.

#### Where it applies

- `LostSight`, `LostSightCallbacks`, `RemembersWhoSeesIt`, `LatestChange` in `mongo.changestreams`
- `UserTaskVisibility.TaskFacts`, `WorkflowVisibility.WorkflowFacts`, `UserTaskService.giveBack`
- `UpdateStreams`, `RowHash`, `ViewsOfTheLists` and the two audiences
- `rowHash` in `apis/official-gui-api/openapi/v1.yaml`, `NoLongerVisible` in
  `business-cockpit/src/main/resources/api/gui/v1.yaml`
- `UpdatesOfAListAnotherInstanceAnsweredTest`, `AWriteWhichTakesTheSightAwayIsMarkedTest`,
  `AHintNamesNoIdTest`
- the wiki pages `Security` and `Running-the-Business-Cockpit`, and the skill `business-cockpit-creator` in
  `vanillabp/skills`

