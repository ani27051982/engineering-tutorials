"""The control loop: read metrics, ask the policy, stabilise, rate-limit, clamp, write desired.

Every ``interval_s`` seconds (the Kubernetes HPA default sync period is
15 s) the controller

1. reads the windowed metrics; if there are none, or they are older than
   ``max_metric_age_s``, it **freezes** (keeps the current size) instead of
   guessing: missing data is not zero load (``on_missing="zero"`` is the bug,
   kept so the regression test can show what it does);
2. skips the decision inside a **cooldown** after its last scale event (AWS
   simple scaling; 0 disables it);
3. asks the policy for a recommendation and records it;
4. **stabilises** the way the HPA does: the scale-up candidate is the
   *lowest* recommendation of the last ``up_window_s`` seconds and the
   scale-down candidate the *highest* of the last ``down_window_s``; the
   size only moves past them. A long down window keeps a fleet up through a
   dip (no flapping) but pays for idle instances; a short one flaps;
5. **rate-limits**: at most ``max(n, share x current)`` instances up (or
   down) per decision, so a noisy spike does not launch fifty cold caches
   at once;
6. clamps to [min, max] and writes ``desired`` with compare-and-set on the
   generation it read in step 1, so a concurrent writer is never silently
   overwritten (:meth:`plan` and :meth:`commit` are separate so tests can
   interleave two controllers).

Each decision is kept (:attr:`decisions`) and handed to ``on_decision`` for
logs and metrics.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections import deque
from dataclasses import dataclass

from autoscaler.fleet import Conflict, Fleet
from autoscaler.policies import Policy, View
from autoscaler.signals import Aggregate, MetricsPipeline


@dataclass
class ControllerConfig:
    """Timing and safety settings of the control loop (defaults close to the HPA's)."""

    interval_s: float = 15.0
    up_window_s: float = 0.0
    down_window_s: float = 300.0
    cooldown_s: float = 0.0
    max_up: tuple[int, float] | None = (4, 1.0)     # per decision: +max(4, 100% of current)
    max_down: tuple[int, float] | None = None
    max_metric_age_s: float = 90.0
    on_missing: str = "freeze"                      # "freeze" or "zero" (the bug)

    def __post_init__(self) -> None:
        if self.on_missing not in ("freeze", "zero"):
            raise ValueError("on_missing is 'freeze' or 'zero'")


@dataclass
class Decision:
    """One run of the loop."""

    seq: int
    t: float
    action: str                 # scale_up, scale_down, hold, frozen, cooldown, conflict
    desired_before: int
    desired_after: int
    recommended: int | None = None
    stabilised: int | None = None
    metric: str | None = None
    value: float | None = None
    age_s: float | None = None
    reason: str = ""

    def view(self) -> dict:
        out = {"seq": self.seq, "t": round(self.t, 3), "action": self.action, "from": self.desired_before,
               "to": self.desired_after, "recommended": self.recommended, "stabilised": self.stabilised,
               "metric": self.metric, "reason": self.reason}
        out["value"] = None if self.value is None else round(self.value, 4)
        out["metric_age_s"] = None if self.age_s is None else round(self.age_s, 3)
        return out


@dataclass
class Plan:
    """What :meth:`Controller.plan` decided, not yet written."""

    generation: int
    decision: Decision


class Controller:
    """One autoscaler for one fleet."""

    def __init__(self, clock, fleet: Fleet, pipeline: MetricsPipeline, policy: Policy,
                 config: ControllerConfig | None = None, on_decision=None, keep: int = 2000) -> None:
        """Run every ``config.interval_s`` from now; keep the last ``keep`` decisions."""
        self.clock, self.fleet, self.pipeline, self.policy = clock, fleet, pipeline, policy
        self.config = config or ControllerConfig()
        self.on_decision = on_decision
        self.next_run = clock.now() + self.config.interval_s
        self.history: deque[tuple[float, int]] = deque()
        self.decisions: deque[Decision] = deque(maxlen=keep)
        self.counts: dict[str, int] = {}
        self.last_scale_t = -math.inf
        self._seq = 0

    def due(self, now: float) -> bool:
        return now >= self.next_run - 1e-9

    # -- the loop -------------------------------------------------------------
    def plan(self) -> Plan:
        """Steps 1 to 5: decide, without writing."""
        cfg, fleet = self.config, self.fleet
        now = self.clock.now()
        self.next_run = now + cfg.interval_s
        self._seq += 1
        gen, cur = fleet.generation, fleet.desired
        d = Decision(self._seq, now, "hold", cur, cur)
        agg = self.pipeline.read(now)
        if agg is not None:
            d.age_s = agg.age_s
        if agg is None or agg.age_s > cfg.max_metric_age_s:
            if cfg.on_missing == "freeze":
                d.action = "frozen"
                d.reason = "no metrics" if agg is None else f"metrics {agg.age_s:.0f} s old: hold the size"
                return Plan(gen, d)
            agg = Aggregate.zero(now, fleet.ready_count)  # the bug: no data read as no load
        if now < self.last_scale_t + cfg.cooldown_s:
            d.action, d.reason = "cooldown", f"cooldown until {self.last_scale_t + cfg.cooldown_s:.0f} s"
            return Plan(gen, d)
        active, ready = fleet.active, fleet.ready_count
        view = View(now, cur, active, ready, fleet.config.min_size, fleet.config.max_size, agg)
        rec = self.policy.recommend(view)
        d.recommended, d.metric, d.value, d.reason = rec.desired, rec.metric, rec.value, rec.reason
        self.history.append((now, rec.desired))
        keep_from = now - max(cfg.up_window_s, cfg.down_window_s) - 1e-6
        while self.history and self.history[0][0] < keep_from:
            self.history.popleft()
        up_rec = min(r for t, r in self.history if t >= now - cfg.up_window_s - 1e-6)
        down_rec = max(r for t, r in self.history if t >= now - cfg.down_window_s - 1e-6)
        new = cur
        if new < up_rec:
            new = up_rec
        if new > down_rec:
            new = down_rec
        d.stabilised = new
        if new > cur and cfg.max_up:
            new = min(new, cur + max(cfg.max_up[0], math.ceil(cur * cfg.max_up[1])))
        if new < cur and cfg.max_down:
            new = max(new, cur - max(cfg.max_down[0], math.ceil(cur * cfg.max_down[1])))
        new = max(fleet.config.min_size, min(fleet.config.max_size, new))
        d.desired_after = new
        d.action = "hold" if new == cur else ("scale_up" if new > cur else "scale_down")
        return Plan(gen, d)

    def commit(self, plan: Plan) -> Decision:
        """Step 6: write ``desired`` with compare-and-set; record the decision."""
        d = plan.decision
        if d.action in ("scale_up", "scale_down"):
            try:
                self.fleet.set_desired(d.desired_after, expected_generation=plan.generation,
                                       actor="controller", reason=d.reason)
                self.last_scale_t = d.t
            except Conflict as err:
                d.action, d.desired_after = "conflict", self.fleet.desired
                d.reason = f"{err}; re-read next interval"
        self.decisions.append(d)
        self.counts[d.action] = self.counts.get(d.action, 0) + 1
        if self.on_decision is not None:
            self.on_decision(d)
        return d

    def step(self) -> Decision:
        """One full run of the loop."""
        return self.commit(self.plan())
