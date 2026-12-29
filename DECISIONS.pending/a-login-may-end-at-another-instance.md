### A login in progress travels in an encrypted cookie, so it may end at another instance

After the login every instance with the same signing key accepts the cookie `bc`. The login itself
did not work that way. Between the redirect to the OpenID Connect provider and the callback, Spring
Security keeps the `state`, the `nonce` and the PKCE verifier in the HTTP session, and that session
lives in the memory of one instance. With two instances the callback could reach the other one, and
the person ended at `/login?error` without a line in the log. Sticky sessions at the load balancer
avoid it, but not every ingress offers them.

#### What is decided

- The chain of `container` keeps the login in progress in the cookie `bc-login`.
  `KeepTheLoginInProgressInACookie` writes and reads it. It lives in `container`, because the
  library brings no login (decision 76).
- The cookie is a JWE (an encrypted token, `dir` with `A256GCM`). A signature alone would show the
  PKCE verifier to whoever reads the cookie. The key is derived from
  `business-cockpit.jwt.hmacSHA256-base64` with a label of its own. So there is no new key to
  configure, and the cookie and the login token never share one.
- It is `HttpOnly` and `SameSite=Lax`, lives ten minutes, and its path is `/login/oauth2/code`. It is
  `Secure` on the same terms as the cookie `bc`. The callback removes it.
- The page to open after the login is kept in a cookie too, by Spring Security's
  `CookieRequestCache`. Only a page a browser asks for as HTML is remembered, never a request of the
  GUI API or of the proxy.
- A callback which does not fit is refused, and the log says why.

#### What it costs

- A browser holds one login in progress, as it did with the HTTP session. Of two tabs which log in
  at the same time, only the one which started last can finish.
- Somebody who needs more than ten minutes at the provider starts again.
- An application with its own copy of the chain gets the fix only by changing that chain.

#### Where it applies

- `container/src/main/java/io/vanillabp/cockpit/security/KeepTheLoginInProgressInACookie.java`
- `container/src/main/java/io/vanillabp/cockpit/security/GuiSecurityConfiguration.java`
- `container/src/test/java/io/vanillabp/cockpit/itest/ALoginAtAnOpenIdConnectProviderTest.java`
- the wiki page `Security`

