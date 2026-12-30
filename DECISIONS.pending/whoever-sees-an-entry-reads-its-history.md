### Whoever sees a user task or a case reads its history, at a path of its own

The history says who changed what. This entry says who may read it, and how.

#### What is decided

- `GET /usertask/{userTaskId}/history` and `GET /workflow/{workflowId}/history` answer the entries, the
  newest first. The history grows without a limit, so it is no field of `UserTask` or `Workflow`, and
  no list loads it. It comes in pages of 100 entries, or of the number in `pageSize`, up to 1,000.
- There is no role for it. The controllers read the user task or the case first, with the visibility
  of the list. Who does not see the entry gets 404, the answer an unknown id gets. So a derived
  cockpit has the right rule without a change.
- The history of a case also holds the entries of its user tasks, unless the request says
  `includeUserTasks=false`. Only those tasks count which the user could work on, as in
  `POST /workflow/{workflowId}/usertasks` with `llatcup=true`. An entry of any other task would tell
  that the task exists and what somebody wrote about it. The page and its totals are built after
  that, so a number tells nothing either.
- An entry names people by their id. The user interface looks up the name, as it does for the
  assignee. The word `system`, which a workflow module sends where no user caused something, is no id,
  so it is left out.
- `what` is an enum in the OpenAPI file, so a generated user interface can name every value. The
  file says that later versions may add one.
- `at` is exact to the microsecond. A user interface keeps the order of the answer and does not sort
  again: a date in JavaScript holds milliseconds, so its own sorting would mix entries which are in
  the right order already.
- The update stream has no event for a new entry. It reports the change the entry is about, and a page
  which reloads the record then loads the history with it.
- The history is deleted with its record and not before. The old text of a note stays readable for
  everybody who sees the record. That is the point of a history, and the wiki tells the users of the
  database how to delete it by hand.

The limits of `pageNumber` and `pageSize` are in the descriptions of the OpenAPI file and not in
`minimum` and `maximum`. For a query parameter, the generated interface would throw a
`ConstraintViolationException`, which decision 39 answers with 500. So `HistoryService` checks them and
the answer is 400 with the field.

#### Where it applies

- `apis/official-gui-api/openapi/v1.yaml`, `AbstractUserTaskListGuiApiController` and
  `AbstractWorkflowListGuiApiController`
- `MadeUpHistory` in the dev shell simulator, which answers the same paths with made-up entries
- `TheHistoryOfATaskAndACaseTest` and `TheSimulatorAnswersAHistoryTest`
- the skill `business-cockpit-creator` in `vanillabp/skills`, and the wiki page `Architecture`

