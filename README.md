# Tutorials: data structures, algorithms, design patterns and system design

A hands-on study repo. Every lesson is small, commented and tested, and the
DSA and design-pattern lessons exist in **six languages with identical folder
names**, so you can read one idea in Java, then open the same folder in Go or
Rust and compare.

| Section | What is inside | Organised by |
|---|---|---|
| [`dsa/`](dsa/) | 5 data structures and 5 algorithm topics | language, then `datastructures/` or `algorithms/`, then topic |
| [`designpatterns/`](designpatterns/) | 12 GoF patterns and 5 microservices patterns | language, then category, then pattern |
| [`system-design/`](system-design/) | 6 system-design patterns with diagrams and real-world examples | pattern (each uses the language that fits it) |

Languages: **Java 21, Python 3, Node.js 22, Go, Rust, R**.

## Layout

```
tutorials/
├── dsa/
│   ├── README.md                     concepts and complexity cheat sheet
│   ├── fixtures/regression/          golden cases shared by all six languages
│   └── java/ python/ nodejs/ go/ rust/ r/
│       ├── datastructures/
│       │   ├── array/  linkedlist/  stack/  queue/  binarysearchtree/
│       ├── algorithms/
│       │   ├── sorting/  searching/  graph/  dynamicprogramming/  twopointers/
│       └── tests/  (unit, integration, regression)
├── designpatterns/
│   ├── README.md                     pattern catalogue
│   ├── fixtures/regression/
│   └── java/ python/ nodejs/ go/ rust/ r/
│       ├── creational/     singleton  factorymethod  builder  prototype
│       ├── structural/     adapter  decorator  facade  proxy
│       ├── behavioral/     strategy  observer  command  state
│       ├── microservices/  apigateway  circuitbreaker  retry  saga  outbox
│       └── tests/
├── system-design/
│   ├── load-balancing/  (Go)        rate-limiting/  (Go)        url-shortener/  (Node.js)
│   ├── caching/  (Python)           sharding/  (Python)         event-sourcing-cqrs/  (Java)
│   └── tools/render_diagrams.py      regenerates every diagram image
├── tools/generate_fixtures.py        reference implementations behind the shared fixtures
├── CONTRIBUTING.md                   the conventions every folder follows
└── Makefile                          run everything from the root
```

Every topic folder has its own `README.md` (concept, when to use it,
complexity or trade-offs, API, a usage snippet and common mistakes), and every
public function and type has a doc comment.

## Three kinds of tests, everywhere

| Suite | What it proves |
|---|---|
| **Unit** | One topic on its own, including edge cases and error paths. |
| **Integration** | Topics working together: graph BFS running on the tutorial queue, an API gateway calling a flaky service through retry and a circuit breaker (over real localhost HTTP in Java, Python, Node.js and Go), a saga that compensates through a facade, an outbox feeding an event bus. |
| **Regression** | The shared JSON fixtures, which every language must match exactly, plus named tests for bugs that are easy to reintroduce (quick sort on sorted input, a circular queue that wraps and then grows, and so on). |

The shared fixtures are the interesting part: `tools/generate_fixtures.py`
holds a plain reference implementation, writes the expected results to
`dsa/fixtures/regression` and `designpatterns/fixtures/regression`, and all six
languages replay them. If any language drifts from the others, its regression
suite fails.

## Running the tests

Every project has the same four targets:

```bash
cd dsa/python            # or any language folder, or any system-design/<pattern>
make test-unit
make test-integration
make test-regression
make test                # all three
```

From the repo root:

```bash
make test                # every project
make test LANG=rust      # dsa/rust and designpatterns/rust only
make test-unit           # unit suites everywhere
make fixtures            # regenerate the shared fixtures after changing the reference
```

### Prerequisites

| Language | Needs | Notes |
|---|---|---|
| Java | JDK 21, Maven 3.9 | JUnit 5 and Jackson are downloaded by Maven |
| Python | Python 3.11+, `pip install pytest` | |
| Node.js | Node 22 | no npm packages at all (`node:test`) |
| Go | Go 1.22+ | standard library only |
| Rust | stable toolchain | `serde_json` is a test-only dependency |
| R | R 4.x with `testthat`, `jsonlite`, `R6` | `install.packages(c("testthat", "jsonlite", "R6"))` |

## Continuous integration

GitHub Actions runs one workflow per language
([`.github/workflows`](.github/workflows)). Each workflow tests that language's
DSA and design-pattern projects and the system-design patterns written in it,
running unit, integration and regression as separate steps. A seventh workflow
checks that the shared fixtures still match `tools/generate_fixtures.py`.

## Adding a topic

Read [CONTRIBUTING.md](CONTRIBUTING.md). In short: use the same lower-case
folder name in every language, add a topic README, unit tests, and if the
behaviour can be pinned down, a case in `tools/generate_fixtures.py` so all six
languages are held to it.
