# Monitoring

Pebble Cloud collects numbers and logs from every app, so you can see how it is doing.

## Metrics

The app page shows four graphs by default.

- Requests per minute.
- Response time, as the median and as the slowest five percent.
- Memory in use.
- Processor time.

## Alerts

An alert watches one number and sends a message when it crosses a line you choose, for example when the slowest five percent of responses take more than two seconds.
Alerts can go to email, to a chat room, or to a web address.

## Logs

Everything your app prints is kept for seven days.
Search by words, by time, or by the id of a request.
Logs can also be streamed to the terminal.

```bash
pebble logs my-app --follow
```

## Health checks

Give your app a health address that answers quickly.
If it does not answer three times in a row, Pebble Cloud restarts the app.
