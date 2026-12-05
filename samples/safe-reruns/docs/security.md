# Security

This page describes how Pebble Cloud protects your apps and your data.

## Data at rest and in transit

All databases and file storage are encrypted on disk.
All traffic between you and Pebble Cloud, and between your apps and your databases, uses TLS.

## Secrets

Keep passwords and keys out of your code.
Store them as secrets instead.

```bash
pebble secret set DATABASE_PASSWORD
```

A secret is shown to your app as an environment variable.
It is never printed in logs, and it cannot be read back from the command line.

## Access

Staff at Pebble Cloud cannot log in to your apps.
In a rare emergency, support can ask for temporary access, and you decide whether to allow it.
Every access is recorded and shown on the audit page.

## Reporting a problem

If you find a security problem, write to the security address.
We answer within one working day and we do not take legal action against people who report problems in good faith.
