# Backups

Pebble Cloud backs up every database for you, and you can also make backups yourself.

## Automatic backups

A full backup is taken every night, and changes are saved every five minutes between full backups.
Backups are kept for seven days on the free plan and thirty days on paid plans.

## Restoring

You can restore a database to any moment inside the retention period.
A restore always creates a new database.
Your current database is left as it is, so you can compare the two before you switch.

```bash
pebble db restore my-db --at 2026-03-14T09:30:00Z
```

## Your own backups

Download a copy of a database at any time from the database page.
Copies are kept until you delete them, and they count towards your storage.

## What is not backed up

Files that your app writes to its own disk are not backed up, because that disk is erased when the app restarts.
Put files that matter in file storage, which is backed up.
