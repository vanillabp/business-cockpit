### A user picks the language of their mails, and only the cockpit knows the choice

The cockpit had a language per user in `User#locale`, and the notification e-mails were written in it.
Nothing ever set it, so every user got the mails in `business-cockpit.default-locale`.

#### What is decided

- `PUT /gui/api/v1/app/current-user/language` stores the language of the user signed in, as a language
  tag like `de` or `de-AT`. `null` takes the choice back. `GET /app/current-user` returns it in the
  field `language`, and leaves the field out if the user picked none.
- It is not one of the settings of decision 74. The cockpit does not look into a setting, but it has to
  read the language to write a mail.
- A value which is no language tag is answered with 400. The name of a language, like `german`, is
  refused as well, although Java takes it.
- The choice in the cockpit is the only source. An attribute of the user directory, for example `locale`
  of Keycloak, does not count.
- The cockpit does not guess from a request header. A user without a choice gets the default language
  until the user interface sends one.
- Both paths are in the official GUI API, because the dev shell simulator answers them too. It keeps
  the language in memory.
- The database holds the language tag, not the text Java writes for a locale. Spring cannot read that
  text back for a locale with a script, like `zh-Hant`.

#### Where it applies

- `apis/official-gui-api/openapi/v1.yaml`, `CurrentUserApiController` and `UserLanguage` in
  `business-cockpit`, `OfficialApiCurrentUserController` in `development/dev-shell-simulator`
- `AUserGetsMailsInTheLanguageTheyPickedTest`, `TheLanguageOfAUserTest` and
  `TheSimulatorAnswersTheUserSignedInLikeTheCockpitTest`
- the skill `business-cockpit-creator` in `vanillabp/skills`

