# Getting started with Pebble Cloud

Pebble Cloud is a small hosting service for apps and databases.
This page takes you from nothing to a running app in about ten minutes.

## Before you begin

You need an account and a credit card.
The first thirty days are free, and nothing is charged until you pick a paid plan.

- Create an account on the sign-up page.
- Confirm your email address using the link we send you.
- Install the command line tool, which is called `pebble`.

## Deploy your first app

Log in from the command line, then deploy the folder that holds your app.

```bash
pebble login
pebble deploy ./my-app
```

The tool uploads your files, builds them, and starts the app.
When it finishes it prints the address where your app is running.

## What happens next

Your app keeps running until you stop it.
If it crashes, Pebble Cloud restarts it for you, up to five times in ten minutes.
After that the app is marked as failed and you get an email.
