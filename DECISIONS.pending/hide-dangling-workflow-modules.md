# A workflow module which names no group is hidden

**Status:** decided, 2026-12-02, story "Hide dangling workflow modules" of the Business Cockpit
project, agreed with Stephan Pelikan.

A workflow module names the groups which may see it in its `WorkflowModuleDetailsProvider` bean, and
its registration carries them as `accessibleToGroups`. Until now a module without that bean, or with
an empty list, was open to everybody. It was in the module list of every user, and every user could
fetch it by its id.

That default was wrong in both directions. A module which forgot the bean showed its parts to people
who should not see them, and nothing told its developer. And a list of all users is almost never
what a module wants: its user tasks and cases are addressed to certain groups.

So the default turns around. A module whose `accessibleToGroups` is missing or empty is called
dangling, and it is hidden unless a view asks for it explicitly:

- `WorkflowModuleVisibility` has a second component, `Boolean includeDanglingWorkflowModules`. Only
  `Boolean.TRUE` lets dangling modules through. `null` counts as `false`.
- `modulesAddressedTo(user)` leaves dangling modules out, and so does the module list of `container`.
  A dangling module cannot be fetched by its id either.
- `everyWorkflowModule()` still lets every module through, dangling ones included.
- The constructor which takes only the groups stays, so a derived cockpit which builds the record
  itself keeps compiling. It leaves dangling modules out.
- The list and the request for a single module are answered from one condition in
  `WorkflowModuleService`, so the two cannot drift apart.
- The dev shell simulator uses the same rule, so a test of a workflow module against the simulator
  shows who sees the module.

A module which forgets the bean now loses its forms in the user interface, because the loader of the
user interface fetches the module by its id and gets 404. So the cockpit logs a warning when it
stores a registration without groups. The warning names the bean `WorkflowModuleDetailsProvider` as
the fix. It is logged once for each stored change and not for a registration which repeats what is
stored, so a module which starts often does not fill the log. All three ways a registration comes
in, REST version 1, REST version 1.1 and Kafka, end in the same method of `WorkflowModuleService`,
so the warning is written there.

Tasks and cases of a dangling module keep their own visibility. Only the module list changes.

The places which rely on this:

- `WorkflowModuleVisibility`, `WorkflowModuleService#getWorkflowModules`,
  `WorkflowModuleService#getWorkflowModule(WorkflowModuleVisibility, String)` and
  `WorkflowModuleService#warnIfHiddenFromEveryUser`
- the Javadoc of `GuiApiController` (workflow modules) in `container` and of
  `WorkflowModuleDetailsProvider` in `spi-for-java`
- `WorkflowModuleService` of the dev shell simulator, its README and its OpenAPI file
- `WorkflowModulePermissionsTest`, `ADanglingWorkflowModuleIsHiddenUnlessAskedForTest`,
  `ARegistrationWithoutGroupsIsWarnedAboutTest` and `TheSimulatorShowsWhichWorkflowModulesAUserSeesTest`
- the wiki pages `Security` (section about `WorkflowModuleDetailsProvider`) and
  `Developing-UI-components-locally` ("Which workflow modules a user sees")

