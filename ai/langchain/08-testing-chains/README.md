# 08. Testing chains

Author: Animesh Kumar Dubey

## What it is

How to test LangChain code without a model provider, and how the rest of this section is
tested. Four tools: the right fake for the job, run-tree assertions, golden files, and a small
offline evaluation with a quality floor.

- `lc_testing/patterns.py`: which fake to choose, and `strict_script`, a scripted fake that
  fails with a clear `ScriptExhausted` when the code calls the model more often than expected.
- `lc_testing/tracing.py`: `RunTreeRecorder`, a callback handler that rebuilds the tree of runs
  (chain, prompt, model, retriever, parser) from `run_id` and `parent_run_id`.
- `lc_testing/golden.py`: canonical JSON, `check_golden` with an explicit `GOLDEN_UPDATE=1`
  flag, and prompt snapshots that render a template to plain role and text pairs.
- `lc_testing/evaluation.py`: ten handbook questions (two of them unanswerable), scored for
  retrieval hit rate, MRR, answer accuracy (abstaining counts as correct only when the answer
  is not in the handbook), citation precision and unsupported citations, run through
  `batch`, with `below_floor` to gate on a minimum quality.

## Why it matters

Chains fail in ways an output check does not see: the retriever runs twice, the reranker drops
out of the chain, a prompt edit removes the citation instruction, or a change of `k` quietly
lowers answer quality. Each of the four tools here catches one of those, offline and in
milliseconds, so it can run on every commit.

## How the code works

The demo runs lesson 05's cited-answer chain under `RunTreeRecorder` and prints the tree:
`cited_answer` at the root, with the retriever, the prompt, the model, the parser and the
`verify` step nested under it. Siblings
under a `RunnableParallel` are sorted before comparison, because parallel branches start on a
thread pool in any order.

`prompt_snapshot` renders a prompt with fixed inputs; the regression suite pins every prompt in
the section this way, so a wording change shows up as a reviewable diff.

`evaluate` runs the dataset through any chain that returns lesson 05's output shape. The demo
compares three configurations: vector search with `k=1` fails the floor (hit rate 0.75, answer
accuracy 0.8), vector search with `k=3` and multi-query with `k=3` pass.

## Gotchas

- `GenericFakeChatModel` raises a bare `StopIteration` when its script runs out. In async code
  that surfaces as a confusing `RuntimeError`. Use `strict_script`.
- `FakeListChatModel` and `FakeMessagesListChatModel` cycle forever, so an unexpected extra call
  silently gets the first answer again. Assert the number of calls.
- Scripted fakes are order-dependent and break under concurrency. Use a stand-in that computes
  the reply from the input (`RuleChatModel`) for batches and evaluation.
- Golden files must never update on a normal test run, or they pin whatever the code does
  today. A missing golden file is a failure, not an invitation to write one.
- Keep golden data canonical: sorted keys, no run ids, no timestamps, no message ids. LangChain
  gives every message an `lc_` id at runtime.
- An evaluation with a stand-in model measures retrieval and plumbing, not a real model's
  answer quality. Run the same `evaluate` against a real model in a separate, non-blocking job.

## How to run

```bash
make run L=08
python -m pytest tests/unit/test_08_testing_chains.py
make test-regression
GOLDEN_UPDATE=1 make test-regression   # rewrite golden files on purpose, then review the diff
```
