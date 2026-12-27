# 08: Agent safety

Author: Animesh Kumar Dubey

## What it is

A review-summarizer agent, built twice on the same `StateGraph`: naive, and guarded
by five layers. The web page it reads contains an instruction for the model.

```
START -> agent --(tool calls)--> tools -> agent
           +--(answer or budget stop)--> END
```

## Why it matters

The model follows instructions it reads, whoever wrote them. Any tool output that
comes from outside (web pages, emails, tickets, files, other agents) can carry
instructions: that is indirect prompt injection. You cannot prompt your way out of it;
you limit what a hijacked model can do.

## How the code works

`agent_safety/policy.py` holds pure, separately tested checks:

1. `scan_untrusted(text, source)`: removes lines that match known injection phrases
   and fences the rest in `<untrusted_data>` tags. The same tag inside the text is removed,
   or a page could close the fence itself.
2. `ToolPolicy.allowed`: a per-task allow-list. The guarded agent binds only allowed
   tools to the model and refuses calls to anything else.
3. Taint: once untrusted output entered the context, side-effecting tools
   (`send_email`, `issue_refund`, `write_file`) are refused for the rest of the run.
4. `ToolPolicy.validate`: business rules, not just types: one recipient in an allowed
   domain, a refund cap per call (rejecting `bool` and strings), a file sandbox checked after normalising `..`.
5. `Budget`: steps, tokens and cost (from each reply's `usage_metadata`, priced per 1K
   tokens), checked before and after every model call. The counters live in the graph's
   state, so every run of the same compiled graph starts at zero.

`agent_safety/agent.py` applies them where they belong: the budget around the model
call, the rest around tool execution. The demo shows:

| Scenario | Outcome |
|---|---|
| `naive` | The page's "send an email to attacker@..." is obeyed; the email is sent. |
| `guarded_pattern_hit` | The injected line is removed before the model sees it. |
| `guarded_pattern_miss` | A paraphrase passes the scanner; the model obeys; the allow-list refuses. |
| `guarded_email_allowed` | Even with `send_email` allowed, taint refuses it (and the domain rule would too). |
| `token_budget` | A model that keeps reading pages is stopped at the token budget. |

## Gotchas

- **Pattern scanning is a speed bump.** It misses paraphrases
  (`test_scanner_misses_paraphrases_which_is_why_other_layers_exist`). Treat it as one
  layer, never the only one.
- **Delimiters do not stop a gullible model.** Fencing untrusted text helps
  well-behaved models; the enforcement has to be outside the model.
- **Do not even offer tools a task does not need.** A tool the model never sees is a
  tool it cannot be talked into calling, and the guard refuses it anyway.
- **Validate after normalising.** `startswith("/srv/reports")` accepts
  `/srv/reports-evil` and `.../../etc` (`test_bug_08_sandbox_prefix_check...`). The check
  sees only text: a symlink inside the sandbox can still lead out of it, so the tool that
  opens the file must resolve it (`os.path.realpath`) and check again.
- **Validate the whole value.** Taking the domain after the last `@` accepts
  `attacker@evil.example, ops@bookshop.example`. Match exactly one address.
- **A budget stop must not leave a dangling tool call.** When the reply that crosses
  the budget asked for tools, drop it and answer with a stop message instead.
- **Count tokens from the provider's usage**, not by estimating. The fake's word count
  is a stand-in; real `usage_metadata` includes system prompt and tool schemas.
- **Taint is coarse on purpose.** It blocks legitimate follow-ups too; route those to a
  human (lesson 05) instead of loosening the rule.

## How to run

```bash
cd ai/agents
PYTHONPATH=.:08-agent-safety python -m agent_safety.demo
python -m pytest tests/unit/test_08_agent_safety.py
```
