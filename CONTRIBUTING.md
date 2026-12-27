# Conventions for this repo

This file is the contract every language folder follows. If you add a topic or a
language, follow it so that a learner can switch languages and find the same
thing in the same place.

## 1. Layout

```
tutorials/
├── dsa/
│   ├── contracts/*.md                    exact behaviour of every DSA fixture (names, tie-breaks, errors)
│   ├── fixtures/regression/
│   │   ├── datastructures/<topic>.json    shared golden cases, read by all six languages
│   │   └── algorithms/<category>.json
│   ├── java/ python/ nodejs/ go/ rust/ r/
│   │   ├── datastructures/<topic>/        code + README.md for one topic (variants = extra files)
│   │   ├── algorithms/<category>/         README.md indexing the category
│   │   │   └── <algorithm>/               code + README.md for one algorithm
│   │   ├── algorithms/graphutil/          support code for the graph lessons (not a lesson)
│   │   ├── tests/ (unit, integration, regression)   see section 4 for Go and Rust
│   │   ├── Makefile                       same four targets everywhere
│   │   └── README.md
├── designpatterns/
│   ├── contracts/*.md                    exact behaviour of every design-pattern fixture, one file per group
│   ├── fixtures/regression/*.json
│   └── java/ python/ nodejs/ go/ rust/ r/
│       ├── creational/<pattern>/  structural/<pattern>/  behavioral/<pattern>/  microservices/<pattern>/
│       └── tests/  Makefile  README.md
├── system-design/<pattern>/               one folder per core pattern, language chosen per pattern
├── system-design/<section>/<lesson>/      one folder per lesson in a section (patterns, caching-layers,
│                                          databases, architectures, messaging, scalability, full-systems);
│                                          each section has its own README.md
└── tools/
    ├── generate_fixtures.py               writes every fixture file (python3 tools/generate_fixtures.py)
    └── reference/*.py                     reference implementations for the DSA catalogue and the
                                           newer design-pattern groups (designpatterns_<group>.py)
```

Folder names are lower case with no separators and are **identical in every
language**, so `dsa/go/datastructures/linkedlist` and
`dsa/python/datastructures/linkedlist` hold the same lesson, and
`dsa/<lang>/algorithms/shortestpath/dijkstra` is Dijkstra in every language.

| Area | Topics |
|---|---|
| `dsa/*/datastructures` | `array`, `linkedlist`, `stack`, `queue`, `binarysearchtree`, `hashtable`, `heap`, `binarytree`, `balancedtree`, `trie`, `graph`, `disjointset`, `rangequery`, `string`, `matrix` (variants such as the doubly linked list, deque, AVL / red-black tree are files inside their topic) |
| `dsa/*/algorithms/sorting` | `bubblesort`, `selectionsort`, `insertionsort`, `mergesort`, `quicksort`, `heapsort`, `countingsort`, `radixsort`, `bucketsort`, `shellsort`, `timsort` |
| `dsa/*/algorithms/searching` | `linearsearch`, `binarysearch`, `jumpsearch`, `interpolationsearch`, `exponentialsearch`, `ternarysearch`, `binarysearchonanswer` |
| `dsa/*/algorithms/graphtraversal` | `bfs`, `dfs`, `cycledetection`, `connectedcomponents`, `bipartitecheck` |
| `dsa/*/algorithms/shortestpath` | `dijkstra`, `bellmanford`, `floydwarshall`, `astar` |
| `dsa/*/algorithms/minimumspanningtree` | `kruskal`, `prim` |
| `dsa/*/algorithms/graphordering` | `topologicalsortkahn`, `topologicalsortdfs`, `kosaraju`, `tarjan` |
| `dsa/*/algorithms/dynamicprogramming` | `fibonacci`, `knapsack`, `longestcommonsubsequence`, `longestincreasingsubsequence`, `editdistance`, `coinchange`, `matrixchainmultiplication` |
| `dsa/*/algorithms/greedy` | `activityselection`, `fractionalknapsack`, `huffmancoding`, `jobsequencing` |
| `dsa/*/algorithms/backtracking` | `nqueens`, `sudokusolver`, `permutations`, `subsets`, `ratinamaze` |
| `dsa/*/algorithms/divideandconquer` | `mergesort`, `quickselect`, `closestpair`, `strassen` |
| `dsa/*/algorithms/twopointers` | `pairsum`, `removeduplicates`, `containerwithmostwater`, `threesum`, `validpalindrome` |
| `dsa/*/algorithms/slidingwindow` | `maxsumsubarray`, `longestsubstringwithoutrepeats`, `minimumwindowsubstring` |
| `dsa/*/algorithms/stringmatching` | `naive`, `kmp`, `rabinkarp`, `zalgorithm`, `manacher` |
| `dsa/*/algorithms/bitmanipulation` | `countsetbits`, `poweroftwo`, `singlenumber`, `bitmasksubsets` |
| `dsa/*/algorithms/math` | `gcdlcm`, `sieve`, `fastpower`, `modularinverse` |
| `designpatterns/*/creational` | `singleton`, `factorymethod`, `abstractfactory`, `builder`, `prototype` |
| `designpatterns/*/structural` | `adapter`, `decorator`, `facade`, `proxy`, `bridge`, `composite`, `flyweight` |
| `designpatterns/*/behavioral` | `strategy`, `observer`, `command`, `state`, `chainofresponsibility`, `iterator`, `mediator`, `memento`, `templatemethod`, `visitor`, `interpreter` |
| `designpatterns/*/microservices` | communication: `apigateway`, `servicediscovery`, `apicomposition`, `backendforfrontend`, `pubsub`; resilience: `circuitbreaker`, `retry`, `bulkhead`, `ratelimiter`, `timeout`, `fallback`, `healthcheck`; data: `saga`, `outbox`, `databaseperservice`, `cqrs`, `eventsourcing`, `idempotentconsumer`, `deadletterqueue`; deployment: `sidecar`, `stranglerfig`, `bluegreen`, `canary`, `featureflags`; observability: `distributedtracing`, `logaggregation`, `correlationid` |

## 2. Every language folder has the same Makefile targets

```
make test-unit          # fast, one topic at a time
make test-integration   # several topics working together
make test-regression    # shared JSON fixtures + named bug regressions
make test               # all three
```

Every system-design lesson folder (`system-design/<pattern>/` and
`system-design/<section>/<lesson>/`) has these four targets plus `make golden`,
`make run`, `make run-all` and `make load-test`, serves its metrics at
`GET /metrics`, and keeps three rendered images in `docs/`: `architecture.png`,
`algorithms.png` and `scaling.png` (each with an `.svg`; new lessons add
`deployment.png` and `lld.png`), written by
`system-design/tools/render_diagrams.py`.

## 3. Three kinds of tests

* **Unit**: one topic in isolation, including edge cases and error paths.
* **Integration**: two or more topics used together (for example a graph BFS
  that runs on the tutorial queue, or an API gateway that calls a service
  through a retry policy and a circuit breaker). Where the language's standard
  library has an HTTP server (Java, Python, Node.js, Go) the API gateway test
  also runs over real HTTP on localhost.
* **Regression**: two parts.
  1. Every case in the shared fixture files
     (`dsa/fixtures/regression/datastructures/<topic>.json`,
     `dsa/fixtures/regression/algorithms/<category>.json` and
     `designpatterns/fixtures/regression/*.json`). All six languages must
     produce exactly what the reference implementations produce.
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
* Some data-structure cases carry constructor arguments in `args`, and
  fixture files with several variants use one key per variant (`heap.json` has
  `minheap`, `maxheap`, `priorityqueue`). A few data-structure keys are
  function cases instead of scripts (`string.json`, `matrix.json`). Algorithm
  files have one key per algorithm or contract, mostly lists of
  `{name, <inputs>, <expected fields>}` cases.
* All numbers are integers (money in cents, time in milliseconds); the one
  exception is `fractional_knapsack`, compared with a tolerance.

### Fixtures, contracts and the reference

The fixtures are generated, never edited by hand. `tools/generate_fixtures.py`
holds the original reference implementations and merges in the modules in
`tools/reference/` (`datastructures.py`, `algorithms_core.py`,
`algorithms_more.py`), which cover the DSA catalogue. Each module has a
contract in `dsa/contracts/` (`datastructures.md`, `algorithms-core.md`,
`algorithms-more.md`) that states names, input shapes, tie-breaks and which
inputs are errors; when a contract and the generated fixture disagree, the
fixture wins.

The design-pattern fixtures work the same way. The original nine
(`decorator`, `strategy`, `observer`, `command`, `state`, `apigateway`,
`circuitbreaker`, `retry`, `saga`) come from `tools/generate_fixtures.py`
itself. Every later group of lessons has a module
`tools/reference/designpatterns_<group>.py`, picked up automatically, and a
contract `designpatterns/contracts/<group>.md`: `gof1` (abstract factory,
bridge, composite, flyweight), `gof2` (chain of responsibility, iterator,
mediator, memento), `gof3` (template method, visitor, interpreter),
`microservices_resilience`, `microservices_data`,
`microservices_communication`, `microservices_deployment` and
`microservices_observability`. A group module may only add fixtures, never
change an existing one. The microservice lessons are in-process and
deterministic (clocks and sleepers are injected); `canary` and `featureflags`
share one FNV-1a 32-bit stable hash, specified with known values in
`designpatterns/contracts/microservices_deployment.md`.

To add or change a case:

1. edit the reference (and the contract if the behaviour changes);
2. run `python3 tools/generate_fixtures.py` (or `make fixtures` from the root);
3. run `make test-regression` in every language and commit the regenerated
   JSON together with the change.

CI (`.github/workflows/fixtures.yml`) regenerates the fixtures and fails if the
checked-in files differ.

## 4. Test locations per language

| Language | Unit | Integration | Regression |
|---|---|---|---|
| Java (Maven, JUnit 5) | `tests/unit/...` tagged `unit` | `tests/integration/...` tagged `integration` | `tests/regression/...` tagged `regression` |
| Python (pytest) | `tests/unit/` marker `unit` | `tests/integration/` marker `integration` | `tests/regression/` marker `regression` |
| Node.js (`node:test`, no dependencies) | `tests/unit/**/*.test.js` | `tests/integration/**/*.test.js` | `tests/regression/**/*.test.js` |
| Go | `*_test.go` next to the code (Go idiom) | `tests/integration`, build tag `integration` | `tests/regression`, build tag `regression` |
| Rust | `#[cfg(test)] mod tests` inside each file (Rust idiom) | `tests/integration/main.rs` | `tests/regression/main.rs` |
| R (testthat, R6) | `tests/unit/test-*.R` | `tests/integration/test-*.R` | `tests/regression/test-*.R` |

## 5. Documentation

* Every topic, pattern and algorithm folder has a `README.md`: what it is,
  how it works, when to use it, the complexity (DSA) or the trade-offs
  (patterns), the public API, a short usage example and common mistakes.
  Every DSA category folder also has a `README.md` that indexes its algorithms.
* Each `dsa/<lang>/README.md` lists every lesson and has an "Adding a lesson"
  section with that language's file names, shared test helpers and the
  files a new lesson must not edit.
* Every lesson can be run on its own. Put the entry point in the lesson's own file:
  `public static void main` (Java), `if __name__ == "__main__":` (Python), a `main()` guarded by
  `process.argv[1] === import.meta.filename` (Node.js), an `if (sys.nframe() == 0L)` block (R).
  Go and Rust can't run `main` from a library file, so they use `<lesson>/demo/main.go` and
  `<lesson>/demo.rs` (an `[[example]]` in `Cargo.toml`). The demo is deterministic, prints one
  line per step and shows an error path; the lesson README's **How to run** section gives the
  exact command, and `make run-all` (run by CI) must stay green.
* Every public type and function has a doc comment in the language's own
  style (Javadoc, docstrings, JSDoc, Go doc, rustdoc, roxygen-style comments).
* Comments inside the code explain *why* and the invariants, not what each
  line does.

## 6. Toolchain versions used by CI

Java 21 (Maven), Python 3.12, Node.js 22, Go 1.22+, Rust stable, R 4.x with
`testthat`, `jsonlite` and `R6`.

## 7. Frontend

`frontend/` follows the same ideas with its own contracts: see
[`frontend/contracts/project.md`](frontend/contracts/project.md) for the layout
of every version folder, `app.md` for the screens and selectors the shared
Playwright suite relies on, `logic.md` for the shared logic and `api.md` for
the NestJS API. Edit shared logic in `frontend/shared/`, never in a project's
copy, then run `make -C frontend fixtures`; CI fails if any copy is stale.
Each version folder uses the Node.js major in its `.nvmrc`.

## 8. Java versions and Spring

`java/java-<N>` (8 to 26) and `spring/<product>/<product>-<major>` follow the same test
conventions as the Java projects above (Maven, JUnit 5 tags, `tests/unit|integration|regression`,
the four Makefile targets) with three additions:

* every folder has a `.java-version` with the Java major it needs, and CI installs exactly that
  JDK (`.github/workflows/java-versions.yml`, `.github/workflows/spring.yml`);
* every example class has a deterministic `demo(PrintStream)` and a `main`; the regression suite
  compares each demo, or each golden HTTP response, with `tests/regression/golden/` (`make golden`
  rewrites them; review the diff);
* a feature that is preview, incubator or JVM-only in that release says so in its Javadoc, its
  README row and its demo output, and lives in its own package. Never mark a feature as covered
  by code if the README only documents it.

Every file carries the author line (`@author Animesh Kumar Dubey` in Javadoc, `Author: Animesh
Kumar Dubey` in READMEs, poms, Makefiles and YAML), and the examples are commented as teaching
material: what each step does and why. Spring AI tests never call a real model: use the fake
`ChatModel` and `EmbeddingModel` beans.
