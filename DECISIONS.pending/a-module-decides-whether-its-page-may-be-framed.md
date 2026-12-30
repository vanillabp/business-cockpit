### A workflow module decides whether its page may be shown in a frame

Spring Security writes its headers after the proxy has written the ones of the module. Each of its writers
leaves a value alone which is already there, except the one for `X-Frame-Options`. So in 1.0 the
`SAMEORIGIN` of a module became the `DENY` of the chain, and a frame with a page of a module stayed empty.
The reactive cockpit before 1.0 left the header alone.

A servlet filter around the chain keeps the first value of this header, for `/wm/*` only
(`AModuleDecidesAboutItsFrames`). Where the module sends none, the value of the chain counts.

**Why a filter and not a line in the chain.** The application writes the chains (decision 76). A line
there would reach only the applications whose authors read about it, and it would open the frames of the
whole cockpit. The filter works with every chain and touches nothing but the pages of the modules.

**What a module can do with it.** It may allow a frame of another site for its own pages. That is its
decision, as it is without the cockpit in front of it. An operator who wants `DENY` for every module cannot
get that from the chain any more, only from the modules or from a server in front of the cockpit.

Test: `ProxyGatewayTest`, with a module and the proxy.
