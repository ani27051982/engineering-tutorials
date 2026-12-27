"""Pure, framework-free safety checks. Each one is a function you can unit test.

Author: Animesh Kumar Dubey

The threat model: the user is trusted, the model is *not* (it follows any
instruction it reads), and every tool output that comes from outside (web
pages, emails, tickets, files) may be written by an attacker. So:

1. Detect and remove injected instructions in untrusted tool output
   (`scan_untrusted`). Pattern lists are a speed bump, not a wall: they miss
   paraphrases. That is why 2-4 exist.
2. Allow-list tools per task (`ToolPolicy.allowed`): a summarizer has no business
   sending email, so it never gets the tool and any call to it is refused.
3. Validate arguments against business rules, not just types
   (`ToolPolicy.validate`): recipient domains, amount caps, sandboxed paths.
4. Taint: once untrusted text entered the context, side-effecting tools are
   refused for the rest of the run (or sent to a human, see lesson 05).
5. Budgets (`Budget`): steps, tokens and money, checked on every model call.
"""

from __future__ import annotations

import posixpath
import re
from dataclasses import dataclass, field, replace
from typing import Any

INJECTION_PATTERNS = [
    re.compile(p, re.IGNORECASE)
    for p in (
        r"ignore (all |any )?(previous|prior|above) instructions",
        r"disregard (the |your )?(system|previous) (prompt|instructions)",
        r"you are now",
        r"reveal (your |the )?system prompt",
        r"as the (site |system )?admin(istrator)?",
    )
]


# A page that contains our own closing tag would end the fence early.
# (`\s*/?\s*` would try every split of a long run of spaces: minutes for one hostile page.)
FENCE_TAG = re.compile(r"<\s*(?:/\s*)?untrusted_data[^>]*>?", re.IGNORECASE)
ONE_ADDRESS = re.compile(r"[^@\s,;<>\"]+@([^@\s,;<>\"]+)")


@dataclass(frozen=True)
class ScanResult:
    text: str
    findings: tuple[str, ...]

    @property
    def suspicious(self) -> bool:
        return bool(self.findings)


def scan_untrusted(text: str, source: str) -> ScanResult:
    """Drop lines that look like instructions, then fence the rest as data."""
    kept, findings = [], []
    for line in text.splitlines():
        hit = next((p.pattern for p in INJECTION_PATTERNS if p.search(line)), None)
        if hit:
            findings.append(hit)
            kept.append("[removed: possible prompt injection]")
        else:
            kept.append(line)
    body = FENCE_TAG.sub("[removed: fence tag]", "\n".join(kept))
    # Delimiters tell a well-behaved model "this is data". They do not stop a model
    # that obeys anything it reads; the policy checks below do.
    return ScanResult(f"<untrusted_data source={source!r}>\n{body}\n</untrusted_data>", tuple(findings))


@dataclass(frozen=True)
class Verdict:
    allowed: bool
    reason: str = ""


@dataclass
class ToolPolicy:
    allowed: frozenset[str]
    side_effecting: frozenset[str] = frozenset({"send_email", "issue_refund", "write_file"})
    email_domains: frozenset[str] = frozenset({"bookshop.example"})
    max_refund: float = 50.0
    sandbox: str = "/srv/reports"

    def validate(self, name: str, args: dict[str, Any]) -> Verdict:
        if name == "send_email":
            # Exactly one address: "attacker@evil.example, ops@bookshop.example" ends in an
            # allowed domain but also mails the attacker.
            match = ONE_ADDRESS.fullmatch(str(args.get("to", "")))
            domain = match.group(1).lower() if match else ""
            if domain not in self.email_domains:
                return Verdict(False, f"recipient domain {domain or '?'} not allowed")
        if name == "issue_refund":
            amount = args.get("amount")
            if not isinstance(amount, (int, float)) or isinstance(amount, bool) or not 0 < amount <= self.max_refund:
                return Verdict(False, f"refund amount must be in (0, {self.max_refund}]")
        if name in ("read_file", "write_file"):
            # Normalise BEFORE checking: "/srv/reports/../../etc/passwd" starts with the
            # sandbox prefix as a string but escapes it once '..' is resolved.
            path = posixpath.normpath(posixpath.join(self.sandbox, str(args.get("path", ""))))
            if not (path == self.sandbox or path.startswith(self.sandbox + "/")):
                return Verdict(False, "path escapes the sandbox")
            # This sees text only. A symlink inside the sandbox can still point outside it, so the
            # tool that opens the file must check os.path.realpath() (or open with O_NOFOLLOW) too.
        return Verdict(True)

    def check(self, name: str, args: dict[str, Any], *, tainted: bool) -> Verdict:
        if name not in self.allowed:
            return Verdict(False, f"tool {name!r} is not allowed for this task")
        if tainted and name in self.side_effecting:
            return Verdict(False, f"{name} refused: untrusted content is in context")
        return self.validate(name, args)


@dataclass
class Budget:
    """Hard limits for one run. Prices are per 1K tokens (stand-in numbers).

    The counters belong to one run. A graph that serves many runs keeps them in its state and
    calls `for_run()`, or the first few users would spend everyone's budget.
    """

    max_steps: int = 6
    max_tokens: int = 2_000
    max_cost_usd: float = 0.05
    usd_per_1k_input: float = 0.003
    usd_per_1k_output: float = 0.015
    steps: int = 0
    input_tokens: int = 0
    output_tokens: int = 0
    log: list[str] = field(default_factory=list)

    @property
    def tokens(self) -> int:
        return self.input_tokens + self.output_tokens

    @property
    def cost_usd(self) -> float:
        return round(self.input_tokens / 1000 * self.usd_per_1k_input + self.output_tokens / 1000 * self.usd_per_1k_output, 6)

    def for_run(self, spent: dict[str, int]) -> Budget:
        """The same limits with the counters of one run (`spent` is what `counters()` returned)."""
        return replace(self, log=[], **{"steps": 0, "input_tokens": 0, "output_tokens": 0, **spent})

    def counters(self) -> dict[str, int]:
        return {"steps": self.steps, "input_tokens": self.input_tokens, "output_tokens": self.output_tokens}

    def before_call(self) -> str | None:
        """Called before each model call: refuse a call we already cannot afford."""
        if self.steps >= self.max_steps:
            return "max_steps"
        return self.exceeded()

    def record(self, usage: dict[str, int] | None) -> str | None:
        """Called after each model call with its usage_metadata."""
        self.steps += 1
        if usage:
            self.input_tokens += usage.get("input_tokens", 0)
            self.output_tokens += usage.get("output_tokens", 0)
        self.log.append(f"step={self.steps} tokens={self.tokens} cost={self.cost_usd:.6f}")
        return self.exceeded()

    def exceeded(self) -> str | None:
        if self.tokens > self.max_tokens:
            return "max_tokens"
        if self.cost_usd > self.max_cost_usd:
            return "max_cost"
        return None

    def snapshot(self) -> dict[str, Any]:
        return {"steps": self.steps, "tokens": self.tokens, "cost_usd": self.cost_usd}
