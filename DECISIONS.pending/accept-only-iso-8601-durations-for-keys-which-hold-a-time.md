### A key which holds a time takes an ISO-8601 duration only

Spring Boot and Quarkus read a time differently. A number without a unit means milliseconds to
Spring Boot and seconds to Quarkus, and neither says anything. Each of them also has a short form
of its own, such as `5s` or `300ms`. So the same line of configuration could mean a thousand times
more or less, depending on the platform. The docs showed several ways to write one value, and the
extension even took a number of milliseconds on purpose, because version 1 counted them.

Every key of this repository which holds a time now takes an ISO-8601 duration only, such as
`PT5S`, on every platform. The value is read as text and parsed with `Duration.parse`. Every other
form ends the start:

- A number without a unit gets the ISO form of that many milliseconds, because that is what
  version 1 counted and what Spring Boot reads. The message says that it assumes milliseconds.
- A short form gets its ISO form, `5s` becomes `PT5S`.
- Any other text gets an example of the ISO form.
- A negative value is refused, and so is zero where it would not work: a timeout of zero waits
  without end, a scheduler cannot run at an interval of zero, and a token without a lifetime would
  be fetched for every request. Zero stays allowed where it means something, for example to switch
  the cache of the user directory off.
- A duration which does not fit into a `long` of milliseconds is refused.

All wrong values are named at once, so one restart is enough. The message names the full key, so
the fix is a copy and paste. The defaults stay the same and are written in the ISO form.

The keys keep their names. This changes only the values they accept, so decision 14 still holds:
the keys of version 1 stay where they were. A version 1 application which wrote
`vanillabp.cockpit.rest.connect-timeout: 1500` gets a message which shows `PT1.5S`.

This is the rule the other VanillaBP repositories follow for their keys, so a developer writes one
form everywhere.

#### The keys

- The cockpit: `business-cockpit.notification.interval`, `.cleanup-interval`,
  `.cleanup-sent-older-than` and `.recipients-active-within`, `business-cockpit.follow-up.check-rate`,
  `business-cockpit.gui-sse.update-interval`, `.collecting-interval` and `.filtering-interval`,
  `business-cockpit.user-directory.cache-duration`, `business-cockpit.jwt.cookie.expires-duration`
  and `.max-login-duration`, `mongodb.use-timeout` and `mongodb.change-stream-max-await-time`.
- The extension: `vanillabp.cockpit.rest.connect-timeout` and `.read-timeout`, and the same two
  below `vanillabp.cockpit.rest.authentication.oauth`.
- An HTTP service group of `support` on Spring Boot and the REST clients of `support` on Quarkus:
  `connect-timeout`, `read-timeout`, `retry.period`, `retry.max-period`, `oauth.renew-before` and
  `oauth.lifetime-without-expires-in`.

A new key which holds a time follows the same rule and goes into one of the lists the places below
hold.

#### The places which refer to this decision

Once the decision has a number, these places cite it:

- `support/core`: `io.vanillabp.cockpit.support.configuration.IsoDuration`, which reads one value
  and words the messages.
- `extensions-commons/core`: `io.vanillabp.cockpit.extension.config.IsoDuration`, the copy of the
  extension, which compiles against no other module of the cockpit, and
  `BusinessCockpitConfiguration.duration`.
- `business-cockpit`: `TimeKeys` with its list of keys, `StartupConfigurationCheck` for the two
  lifetimes of the login token, and `UserDirectorySettings` for the cache of the user directory.
- `support/spring-boot`: `HttpServiceClientConventions.TIME_KEYS`.
- `support/quarkus`: `RestClientKeys.duration`.
- `UPGRADE.md`, section "Every key which holds a time takes an ISO-8601 duration".

