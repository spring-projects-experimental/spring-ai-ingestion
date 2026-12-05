# API overview

Everything you can do on the website, you can do with the API.
The command line tool uses the same API.

## Base address and versions

All calls go to one address, and the version is part of the path.
The current version is `v2`.
Version `v1` still works, and it will be switched off at the end of next year.

## Authentication

Create a token on the account page and send it in the `Authorization` header of every call.

```http
GET /v2/apps
Authorization: Bearer <your token>
```

Tokens can be limited to one team and to read-only access.
A token that was never used for ninety days is removed.

## Paging

Calls that return lists give twenty items by default.
Use the `limit` parameter to ask for more, up to a hundred, and use the `next` address in the answer to get the following page.

## Rate limits

Each token can make a thousand calls an hour.
The answer to every call tells you how many are left.
