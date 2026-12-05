# API errors

When a call fails, the answer has a status code and a short message that says why.

## Status codes

- 400: the request was not understood.
Check the body and the parameters.
- 401: the token is missing, wrong or expired.
- 403: the token is valid but is not allowed to do this.
- 404: the app, database or team does not exist, or you cannot see it.
- 409: the change conflicts with another change made at the same time.
Read the item again and retry.
- 429: too many calls.
Wait for the number of seconds in the `Retry-After` header.
- 500: something went wrong on our side.
Retry after a short pause.

## Retrying

It is safe to retry a call that read something.
A call that changed something may have worked even if the answer did not arrive, so read the item again before you try the change a second time.

## Getting help

When you write to support about an error, include the request id.
It is in the `X-Request-Id` header of every answer, and it lets us find the call in our logs.
