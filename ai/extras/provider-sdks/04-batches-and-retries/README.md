# 04: Batches and retries

Author: Animesh Kumar Dubey

## What it is

`batches_retries.py` classifies support tickets through both batch APIs, and
shows exactly what the SDKs do when a request fails: which statuses they retry, how
long they wait, which headers change that, and how to classify what is left.

## Why it matters

Batches are the cheap path for anything that does not need an answer now
(evaluations, backfills, nightly classification). Retries decide whether a traffic
spike is absorbed or becomes an outage, and whether a bad request burns your rate
limit three times.

## How the code works

* **Anthropic Message Batches**: `anthropic_batch_requests` wraps ordinary
  `messages.create` bodies as `{custom_id, params}`; `anthropic_run_batch` creates the
  batch, polls `processing_status` until `ended` (sleep injected), and reads
  `batches.results(id)`, a JSONL stream of `succeeded` / `errored` / `canceled` /
  `expired` lines.
* **OpenAI Batch API**: `openai_batch_jsonl` writes `{custom_id, method, url, body}`
  lines; `openai_run_batch` uploads them (`purpose="batch"`), creates the batch for
  `/v1/responses`, polls `status`, then downloads **both** `output_file_id` and
  `error_file_id`. An `expired` or `cancelled` batch is read too: the requests that
  finished are in the output file, and you pay for them.
* **Retries**: both SDKs retry 408, 409, 429, 5xx and connection errors (default 2
  retries). Delay: `retry-after-ms`, else `retry-after`, else 0.5 s doubling to an 8 s
  cap, shortened by up to 25% jitter (`sdk_backoff_schedule`). `x-should-retry:
  true/false` from the server overrides the status. `with_retry_policy` sets a
  per-use-case budget and timeout with `with_options`; `classify_error` maps the SDK
  exception classes to an action (most specific first).
* OpenAI clients accept an `on_retry` observer that receives each planned wait
  (`RetryEvent`: attempt, status, delay, delay source): ideal for metrics.

## Gotchas

* **Batch results are unordered.** Key them by `custom_id`, never by position (the
  recordings are deliberately out of order).
* **OpenAI failures live in a separate file.** Reading only `output_file_id` loses
  every failed request silently.
* **"Succeeded" is not "answered".** `succeeded` (Anthropic) and `status_code: 200`
  (OpenAI) mean that the request ran. Check `stop_reason` / `status`: a reply cut off at
  the token limit or refused has no usable text. Thinking counts toward that limit, so a
  limit of 16 tokens for a one-word label can end before the word.
* **A long `retry-after` splits the two SDKs.** anthropic 2.22 sleeps for as long as the
  server asks, even an hour, while your thread waits. openai 3.73 gives up at once when
  the server asks for more than 120 s. Set `max_retries` with that in mind.
* `custom_id` must be unique and match `^[a-zA-Z0-9_-]{1,64}$`; check before upload.
* **Do not wrap SDK calls in your own retry loop on top of `max_retries`.** Retries
  multiply: 3 app retries x 3 SDK attempts is 9 calls per request under load.
* **Timeouts are retried too**, so worst-case wall time is about
  `timeout x (max_retries + 1)` plus the waits.
* `400` / `401` / `403` / `404` / `422` are never retried: fix the request.
* A rate limit error carries `request_id` and the response headers
  (`retry-after`, rate-limit headers): log them.
* Tests never really sleep: the `sleeps` fixture records the SDK's `time.sleep` calls
  and pins jitter, so delays are asserted exactly.

## Run it

```bash
PYTHONPATH=.:04-batches-and-retries python -m batches_retries
python -m pytest tests/unit/test_batches_retries.py
```
