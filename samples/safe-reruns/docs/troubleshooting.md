# Troubleshooting

Start here when something does not work.
Most problems have one of the causes below.

## The deploy fails

Read the build log first.
The most common causes are a missing file, a version of the language that is not supported, and a build that takes longer than fifteen minutes.

## The app starts and then stops

Look at the logs from the last start.
If the app ends within a few seconds, it usually cannot find a setting it needs, such as a secret that was never set.
If it ends after running for a while, check the memory graph: an app that runs out of memory is stopped.

## The app is slow

Look at the response time graph.
If the slowest responses are much slower than the median, one kind of request is the problem.
If everything is slow, the app may need more memory or a larger size.

## The database does not answer

Check that the app and the database are in the same region.
A database in another region works, but each call takes much longer.
Also check the connection limit on the database page.

## Still stuck

Write to support and include the request id of a call that failed.
Tell us what you expected and what happened instead.
