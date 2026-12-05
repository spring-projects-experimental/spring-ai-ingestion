# Release notes

## Version 4.2

Apps can now be started from a saved copy of a database, which makes it easy to test a change on real data.
Builds are about twice as fast for apps written in Java, because the build cache is kept between deploys.

The command line tool prints clearer messages when a deploy fails, and it suggests the page of this handbook that matches the error.

## Version 4.1

Teams can now have viewers.
A viewer can read apps and logs and cannot change anything, which is handy for support staff and for auditors.

Alerts can be sent to a chat room.
Before, they could only be sent to email and to a web address.

Logs are now kept for seven days instead of three.

## Version 4.0

The API moved to version 2.
Lists are now paged, and every answer tells you how many calls are left in the hour.
Version 1 still works and will be switched off at the end of next year.

Databases are now backed up every five minutes between the nightly full backups, so a restore can go to any moment and not only to the night before.

The free plan now includes one database.

## Version 3.9

The website got a new look.
Nothing else changed, but the old pages stay available for a month under the old address, in case you bookmarked one.

## Version 3.8

Secrets can now be set from the command line.
Before, they could only be set on the website.

Invoices can be downloaded as PDF files.
Before, they were only sent by email.
