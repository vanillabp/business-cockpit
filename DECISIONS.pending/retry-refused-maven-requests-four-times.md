### A refused request to Maven Central is repeated up to four times

This entry changes one value of decision 85. Everything else in decision 85 stays as it is.

`.mvn/maven.config` now sets `aether.connector.http.retryHandler.count` and
`aether.transport.http.retryHandler.count` to `4`, not `2`. So the resolver repeats a request
which Maven Central refused with 429 or 503 up to four times, each time after the pause Central
asks for, up to 35 minutes.

Two repeats were not always enough. A runner which Central blocked for half an hour could be
blocked again right after the pause, and the build failed. Four repeats let a build wait out more
than one block. A build which never meets a block costs nothing more. The other VanillaBP
repositories use the same values.

Where it shows: `.mvn/maven.config`, and the table of decision 85, which still names `2`.
