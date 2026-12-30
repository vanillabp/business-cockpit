package io.vanillabp.cockpit.history.model;

/**
 * What an entry of the history says happened to a user task or a case.
 * <p>
 * The names are stored, so none of them is renamed. The GUI API has the same values in its schema
 * {@code HistoryEvent}, so a new one is added there as well.
 */
public enum WhatHappened {

  /** A user took the task and is its assignee now. */
  CLAIMED,

  /** The assignee gave the task back. */
  UNCLAIMED,

  /** A user made somebody a candidate of the task. */
  ASSIGNED,

  /** A user took a candidate off the task. */
  UNASSIGNED,

  /** A user set, changed or cleared the follow-up date. */
  FOLLOW_UP_DATE_SET,

  /** A user wrote, changed or cleared the note. */
  NOTE_SET,

  /** The workflow module reported that the task or the case was created. */
  CREATED,

  /** The workflow module reported a change of the task or the case. */
  CHANGED,

  /** The workflow module reported that the task or the case ended. */
  ENDED,

  /** The workflow module reported that the process instance was suspended. */
  SUSPENDED,

  /** The workflow module reported that the process instance was activated again. */
  ACTIVATED,

  /** The workflow module added an entry of its own, with a text per language. */
  ADDED_BY_THE_WORKFLOW_MODULE

}
