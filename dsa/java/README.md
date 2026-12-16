# Data structures and algorithms in Java

Ten lessons, each a small, fully documented Java class with unit tests, plus integration tests
that combine lessons and regression tests that replay the golden cases shared by all six
languages in this repo (see [`CONTRIBUTING.md`](../../CONTRIBUTING.md)).

## Layout
```
dsa/java/
├── pom.xml                       Maven build (sources = topic folders, tests = tests/)
├── Makefile                      test-unit | test-integration | test-regression | test
├── datastructures/
│   ├── array/                    DynamicArray.java        + README.md
│   ├── linkedlist/               SinglyLinkedList.java    + README.md
│   ├── stack/                    ArrayStack.java          + README.md
│   ├── queue/                    CircularQueue.java       + README.md
│   └── binarysearchtree/         BinarySearchTree.java    + README.md
├── algorithms/
│   ├── sorting/                  Sorting.java             + README.md
│   ├── searching/                Searching.java           + README.md
│   ├── graph/                    Graph.java               + README.md
│   ├── dynamicprogramming/       DynamicProgramming.java  + README.md
│   └── twopointers/              TwoPointers.java         + README.md
└── tests/
    ├── unit/                     one test class per topic, @Tag("unit")
    │   ├── datastructures/<topic>/...Test.java
    │   └── algorithms/<topic>/...Test.java
    ├── integration/              topics combined, @Tag("integration")
    └── regression/               @Tag("regression")
        ├── support/Fixtures.java           loads ../fixtures/regression/*.json
        ├── datastructures/DataStructureFixturesTest.java
        ├── algorithms/AlgorithmFixturesTest.java
        └── NamedBugRegressionTest.java     one named test per easy-to-reintroduce bug
```

## Topics
| Area | Topic | Class | Key idea |
|---|---|---|---|
| Data structures | [array](datastructures/array/README.md) | `DynamicArray<T>` | doubling gives amortised O(1) push |
| | [linkedlist](datastructures/linkedlist/README.md) | `SinglyLinkedList<T>` | head + tail pointers, in-place reverse |
| | [stack](datastructures/stack/README.md) | `ArrayStack<T>` | LIFO on the end of an array |
| | [queue](datastructures/queue/README.md) | `CircularQueue<T>` | ring buffer, unroll on grow |
| | [binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree<T>` | BST property, successor delete |
| Algorithms | [sorting](algorithms/sorting/README.md) | `Sorting` | insertion, merge, quick (safe), heap |
| | [searching](algorithms/searching/README.md) | `Searching` | lower bound as the one true binary search |
| | [graph](algorithms/graph/README.md) | `Graph` | BFS, DFS, Dijkstra, Kahn |
| | [dynamicprogramming](algorithms/dynamicprogramming/README.md) | `DynamicProgramming` | memoisation vs tabulation |
| | [twopointers](algorithms/twopointers/README.md) | `TwoPointers` | discard candidates from both ends |

## Prerequisites
- JDK 21
- Maven 3.9+ (downloads JUnit Jupiter 5.11 and Jackson on first run; Jackson is test-scope only
  and is used just to read the JSON fixtures)
- `make`

## Running the tests
```bash
make test-unit          # mvn -q -B test -Dgroups=unit
make test-integration   # mvn -q -B test -Dgroups=integration
make test-regression    # mvn -q -B test -Dgroups=regression
make test               # all three suites in one run
make test MVN_FLAGS=-B  # same, but print Maven's per-class "Tests run" summary
```
`-q` keeps Maven quiet on success; failures are always printed. Run a single class with
`mvn test -Dtest=GraphTest` or a single method with `mvn test -Dtest='GraphTest#dfsGoesDeepFirst'`.

What each suite covers:
- **Unit**: each class alone, including edge cases (empty, one element, duplicates) and every
  error path.
- **Integration**: sorted output fed to binary search; BST in-order vs merge sort vs
  `removeDuplicates`; BFS/DFS/Dijkstra reachability on random graphs (BFS runs on the tutorial
  queue); queue reversed with the stack; linked list → dynamic array → merge sort round trip;
  coin change and knapsack checked against brute force on seeded random inputs.
- **Regression**: every case in the 10 shared files under `../fixtures/regression/` plus named
  tests such as `quickSortOnLargeSortedInputDoesNotOverflowStack`,
  `queueWrapThenGrowKeepsFifoOrder` and `bstRemoveRootWithTwoChildrenUsesInorderSuccessor`.

## Java-specific notes
- **Why the sources are not under `src/main/java`**: every language in this repo has the same
  visible tree (`datastructures/array`, `algorithms/graph`, ...). The POM points
  `<sourceDirectory>` at this folder and excludes `tests/**` and `target/**`; package names match
  the folders (`datastructures.array`, `algorithms.graph`). Tests live under `tests/` with
  packages `unit.*`, `integration.*`, `regression.*`.
- **Suites are JUnit 5 tags**, not separate source trees: each test class carries
  `@Tag("unit")`, `@Tag("integration")` or `@Tag("regression")`, and Surefire selects them with
  `-Dgroups=...`.
- **The lesson code compiles with `-Xlint:all -Xdoclint:all/protected -Werror`**, so a missing
  Javadoc on any public type or method breaks the build.
- **Errors are unchecked exceptions**, matching the JDK collections: bad indices throw
  `IndexOutOfBoundsException`, reading from an empty structure throws
  `NoSuchElementException`, invalid arguments throw `IllegalArgumentException`. In the fixtures
  such a failure is the `"error"` value.
- **Generics**: the data structures and the sorting/searching helpers are generic
  (`T extends Comparable<? super T>` where ordering is needed). Fixture operation names are
  snake_case and map to camelCase (`index_of` → `indexOf`).
- **Fixture paths**: Surefire runs with this folder as the working directory, so fixtures are
  read from `../fixtures/regression/<name>.json`.
- The classes are teaching versions; for real code use `ArrayList`, `ArrayDeque`, `TreeMap`,
  `List.sort` and `Collections.binarySearch`.
