# Conventions for this repo

This file is the contract every language folder follows. If you add a topic or a
language, follow it so that a learner can switch languages and find the same
thing in the same place.

## 1. Layout

```
tutorials/
├── dsa/
│   ├── fixtures/regression/*.json        shared golden cases, read by all six languages
│   ├── java/ python/ nodejs/ go/ rust/ r/
│   │   ├── datastructures/<topic>/        code + README.md for one topic
│   │   ├── algorithms/<topic>/
│   │   ├── tests/ (unit, integration, regression)   see section 4 for Go and Rust
│   │   ├── Makefile                       same four targets everywhere
│   │   └── README.md
├── designpatterns/
│   ├── fixtures/regression/*.json
│   └── java/ python/ nodejs/ go/ rust/ r/
│       ├── creational/<pattern>/  structural/<pattern>/  behavioral/<pattern>/  microservices/<pattern>/
│       └── tests/  Makefile  README.md
├── system-design/<pattern>/               one folder per pattern, language chosen per pattern
└── tools/generate_fixtures.py             reference implementations that produce the fixtures
```

Folder names are lower case with no separators and are **identical in every
language**, so `dsa/go/datastructures/linkedlist` and
`dsa/python/datastructures/linkedlist` hold the same lesson.

| Area | Topics |
|---|---|
| `dsa/*/datastructures` | `array` (dynamic array), `linkedlist`, `stack`, `queue` (circular buffer), `binarysearchtree` |
| `dsa/*/algorithms` | `sorting`, `searching`, `graph`, `dynamicprogramming`, `twopointers` |
| `designpatterns/*/creational` | `singleton`, `factorymethod`, `builder`, `prototype` |
| `designpatterns/*/structural` | `adapter`, `decorator`, `facade`, `proxy` |
| `designpatterns/*/behavioral` | `strategy`, `observer`, `command`, `state` |
| `designpatterns/*/microservices` | `apigateway`, `circuitbreaker`, `retry`, `saga`, `outbox` |

## 2. Every language folder has the same Makefile targets

```
make test-unit          # fast, one topic at a time
make test-integration   # several topics working together
make test-regression    # shared JSON fixtures + named bug regressions
make test               # all three
```

## 3. Three kinds of tests

* **Unit**: one topic in isolation, including edge cases and error paths.
* **Integration**: two or more topics used together (for example a graph BFS
  that runs on the tutorial queue, or an API gateway that calls a service
  through a retry policy and a circuit breaker). Where the language's standard
  library has an HTTP server (Java, Python, Node.js, Go) the API gateway test
  also runs over real HTTP on localhost.
* **Regression**: two parts.
  1. Every case in the shared `fixtures/regression/*.json` files. All six
     languages must produce exactly what the reference in
     `tools/generate_fixtures.py` produces.
  2. Named tests for bugs that are easy to reintroduce (for example quick sort
     overflowing the stack on already sorted input). The test name says which
     bug it guards against.

### Fixture encoding

* `null` means the operation returns nothing (a mutator such as `push`).
* `"error"` means the operation must fail: an exception, an `Err`, an error
  value or `stop()`, whatever is idiomatic.
* Data-structure fixtures are *operation scripts*: `ops` is a list of
  `[operation, ...args]` applied to one fresh object, and `expected[i]` is the
  result of `ops[i]`. Operation names are snake_case in the JSON; map them to
  the language's own naming (`index_of` → `indexOf` in Java).
* All numbers are integers (money in cents, time in milliseconds).

## 4. Test locations per language

| Language | Unit | Integration | Regression |
|---|---|---|---|
| Java (Maven, JUnit 5) | `tests/unit/...` tagged `unit` | `tests/integration/...` tagged `integration` | `tests/regression/...` tagged `regression` |
| Python (pytest) | `tests/unit/` marker `unit` | `tests/integration/` marker `integration` | `tests/regression/` marker `regression` |
| Node.js (`node:test`, no dependencies) | `tests/unit/*.test.js` | `tests/integration/*.test.js` | `tests/regression/*.test.js` |
| Go | `*_test.go` next to the code (Go idiom) | `tests/integration`, build tag `integration` | `tests/regression`, build tag `regression` |
| Rust | `#[cfg(test)] mod tests` inside each file (Rust idiom) | `tests/integration/main.rs` | `tests/regression/main.rs` |
| R (testthat, R6) | `tests/unit/test-*.R` | `tests/integration/test-*.R` | `tests/regression/test-*.R` |

## 5. Documentation

* Every topic folder has a `README.md`: what it is, when to use it, the
  complexity (DSA) or the trade-offs (patterns), the public API, a short
  usage example and common mistakes.
* Every public type and function has a doc comment in the language's own
  style (Javadoc, docstrings, JSDoc, Go doc, rustdoc, roxygen-style comments).
* Comments inside the code explain *why* and the invariants, not what each
  line does.

## 6. Toolchain versions used by CI

Java 21 (Maven), Python 3.12, Node.js 22, Go 1.22+, Rust stable, R 4.x with
`testthat`, `jsonlite` and `R6`.
