# Provider SDKs: Anthropic and OpenAI, tested offline

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--extras-provider-sdks.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

Frameworks (Spring AI, LangChain, LlamaIndex, Pydantic AI) hide the provider SDKs,
until something goes wrong: a stream that stops half way, a tool loop that never
ends, a cache that never hits, a batch that comes back out of order, a retry storm.
These four lessons use the **official Python SDKs** directly, side by side, so you
can see the wire shapes the frameworks are built on.

Every test and every demo runs **offline**. HTTP is answered by a `respx` router
with hand-written JSON in the exact shape the real APIs return (`fakes/recordings/`),
and the regression suite validates each recording against the SDK's own pydantic
models. A socket guard in `tests/conftest.py` makes any escaped request fail.

## Lessons

| Lesson | What it teaches | Tests |
|---|---|---|
| [01-messages-and-streaming](01-messages-and-streaming/README.md) | `messages.create` / `messages.stream` and the Responses API (`responses.create`, `stream=True`); event order, deltas, final usage, mid-stream errors | `unit/test_messages_streaming.py`, `regression/test_golden.py`, `regression/test_named_bugs.py` |
| [02-tool-use](02-tool-use/README.md) | The hand-written tool loop in both SDKs: `tool_use` / `tool_result` vs `function_call` / `function_call_output`, parallel calls, errors back to the model, stop reasons | `unit/test_tool_use.py`, `integration/...`, `regression/test_golden.py` |
| [03-prompt-caching](03-prompt-caching/README.md) | Anthropic `cache_control` breakpoints (4 max, TTL order, automatic caching) and usage fields; OpenAI `prompt_cache_key` and `cached_tokens`; detecting silent cache busters | `unit/test_prompt_caching.py`, `integration/...`, `regression/...` |
| [04-batches-and-retries](04-batches-and-retries/README.md) | Message Batches and the OpenAI Batch API (JSONL, polling, error files); SDK retries, backoff, `retry-after`, `x-should-retry`, timeouts, error classification | `unit/test_batches_retries.py`, `integration/...`, `regression/...` |

Shared code: `fakes/` (the respx bridge, recordings, offline clients, all clearly
stand-ins) and `provider_models.py` (the two model ids, checked against the SDKs'
literal types by a regression test).

## Versions

| Package | Version | Why |
|---|---|---|
| anthropic | 2.22.0 | official SDK, latest on PyPI; API version header `2026-10-21` |
| openai | 3.73.0 | official SDK, latest on PyPI |
| httpx2 | 2.18.1 (pulled in by both SDKs) | the HTTP client both current SDK majors use (a fork of httpx) |
| respx | 0.23.1 | route matching and call recording for mocked HTTP |
| httpx | 0.29.0 | respx's own request/response types |
| pytest | 9.2.0 | test runner |
| Python | 3.12 (CI) and 3.13 | |

Model ids used: `claude-sonnet-5-5` (from `anthropic.types.ModelParam`) and `gpt-5.5`
(from `openai.types.shared.ChatModel`). They are never sent anywhere real.

## The one big gotcha: respx no longer sees SDK traffic

Both SDKs moved from `httpx` to its fork `httpx2`. `respx` patches `httpx`, so the
classic `with respx.mock: client.messages.create(...)` silently lets the request go
to the network. `fakes/bridge.py` fixes it with a 50-line httpx2 transport that asks a
`respx.Router` for each response; you keep respx routes, `side_effect` sequences and
`router.calls`. The named regression `test_respx_mock_alone_does_not_intercept_the_httpx2_based_sdks`
pins the problem.

## How to run

```bash
python3 -m venv /home/claude/venvs/extras-provider-sdks   # any path works
/home/claude/venvs/extras-provider-sdks/bin/pip install -r requirements.txt
make test PYTHON=/home/claude/venvs/extras-provider-sdks/bin/python
make run-all PYTHON=/home/claude/venvs/extras-provider-sdks/bin/python
```

One lesson by hand: `PYTHONPATH=.:01-messages-and-streaming python -m messages_streaming`.
Golden files: `GOLDEN_UPDATE=1 make test-regression`, then review the diff.

## Using a real provider

Every lesson function takes a client. Pass `anthropic.Anthropic()` (credentials from
`ANTHROPIC_API_KEY` or `ant auth login`) or `openai.OpenAI()` (`OPENAI_API_KEY`)
instead of the offline clients. No test needs this.
