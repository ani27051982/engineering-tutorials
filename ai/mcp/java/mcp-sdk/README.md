# mcp-sdk: MCP with the plain Java SDK

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--mcp-java-mcp-sdk.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

The six shared MCP lessons, written against the official MCP Java SDK 2.2.1 with no framework.
Each lesson is a package under `src/main/java/com/tutorials/mcp/` with its own README and a
`*Demo` class whose `main` prints a short, deterministic demo.

| Lesson | Package |
|---|---|
| 01-first-server | `lesson01_firstserver` |
| 02-client | `lesson02_client` |
| 03-transports | `lesson03_transports` |
| 04-advanced-features | `lesson04_advancedfeatures` |
| 05-security | `lesson05_security` |
| 06-mcp-with-agent | `lesson06_mcpwithagent` |

Shared code: `catalogue/` (the domain), `support/` (in-memory transport, canonical JSON, a bounded
wait helper, log silencing) and `fakes/` (the two deterministic stand-in models).

```bash
make test          # unit, integration, regression
make run-all       # every demo
make run DEMO=lesson02_client.ClientDemo
make golden        # rewrite tests/regression/golden/* after an intended change
```

Tests live in `tests/` (unit: in-memory transport; integration: a real child JVM on stdio and a
real HTTP server on 127.0.0.1; regression: golden JSON and text under `tests/regression/golden/`).
