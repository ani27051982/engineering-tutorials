"""Channel manager: the same rooms sold on the hotel's own site and on two online travel agencies.

A hotel rarely sells only on its own site. The same inventory is also on
online travel agencies (OTAs) and wholesalers, connected through a
**channel manager**. How each channel learns what is left decides whether
the hotel can sell a room twice:

* ``free sale, async sync``: every OTA keeps its own copy of availability,
  updated by pushes from the channel manager that arrive with a lag, and
  confirms a guest against that copy at once; the booking reaches the hotel
  later. Between the moment the hotel sells its last room and the moment an
  OTA hears about it, that OTA keeps selling: the **oversell window**
  (measured up to ``duration_s``, when the last request arrives). Each
  booking that lands on a full night is a guest who holds a confirmation
  but has no room (a walk).
* ``stop-sell buffer``: free sale, but the channel manager closes the OTAs
  when only a few rooms are left, and the hotel's own site sells those.
* ``allotments``: each channel gets a fixed number of rooms (an inventory
  row of its own) and can never sell more. No oversell, but rooms are
  stranded on a channel whose demand was lower than planned while another
  channel turns guests away.
* ``central holds``: every channel asks the central inventory for a hold
  (a synchronous call, as with real-time connectivity) before it confirms.
  No oversell and nothing stranded; the price is one synchronous call per
  sale, and no sales on that channel while the central system is down.

Everything runs on a virtual clock with seeded arrivals, against the real
:class:`~hotel.inventory.InventoryStore` (the central inventory, or one row
per channel for allotments).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import itertools
import random
from dataclasses import dataclass, field

from hotel.inventory import InventoryStore

NIGHT = "2027-05-01"
CHANNELS = ("direct", "ota_a", "ota_b")


@dataclass
class ChannelSetup:
    """One run: the mode, sync lags per OTA, delivery lag, demand and allotments."""

    name: str
    mode: str  # free_sale | stop_sell | allotments | central_holds
    sync_lag_s: dict = field(default_factory=lambda: {"ota_a": 5.0, "ota_b": 30.0})
    delivery_lag_s: float = 1.0
    capacity: int = 100
    duration_s: float = 120.0
    rate_per_s: float = 3.0
    demand_share: dict = field(default_factory=lambda: {"direct": 0.30, "ota_a": 0.45, "ota_b": 0.25})
    allotments: dict = field(default_factory=lambda: {"direct": 30, "ota_a": 45, "ota_b": 25})
    stop_sell_at: int = 0
    hold_rtt_s: float = 0.3
    seed: int = 21


def run(setup: ChannelSetup) -> dict:
    """Simulate one sell-out night; returns what each channel sold and what it cost."""
    rng = random.Random(setup.seed)
    store = InventoryStore(name="channels")
    if setup.mode == "allotments":
        rts = [{"room_type": f"std@{c}", "name": f"Standard ({c})", "max_guests": 2, "rooms": setup.allotments[c],
                "base_rate_cents": 20_000} for c in CHANNELS]
    else:
        rts = [{"room_type": "std", "name": "Standard", "max_guests": 2, "rooms": setup.capacity,
                "base_rate_cents": 20_000}]
    store.add_hotel("h", "lisbon", "Harbour Hotel", 4, rts, NIGHT, 1)

    def central_sellable() -> int:
        if setup.mode == "allotments":
            return sum(store.read_night("h", f"std@{c}", NIGHT)["total_inventory"]
                       - store.read_night("h", f"std@{c}", NIGHT)["total_reserved"] for c in CHANNELS)
        r = store.read_night("h", "std", NIGHT)
        return r["total_inventory"] + r["overbook_allowance"] - r["total_reserved"]

    view = {c: setup.capacity for c in ("ota_a", "ota_b")}  # what each OTA believes is left
    heap: list = []
    seq = itertools.count()
    t = 0.0
    while True:
        t += rng.expovariate(setup.rate_per_s)
        if t >= setup.duration_s:
            break
        x, acc, ch = rng.random(), 0.0, CHANNELS[-1]
        for c in CHANNELS:
            acc += setup.demand_share[c]
            if x < acc:
                ch = c
                break
        heapq.heappush(heap, (t, next(seq), "request", ch))

    stats = {c: {"requests": 0, "confirmed": 0, "turned_away": 0, "turned_away_with_rooms_left": 0, "walked": 0,
                 "sync_calls": 0} for c in CHANNELS}
    sold_out_at = None
    window_start: dict[str, float | None] = {"ota_a": None, "ota_b": None}
    window_total = {"ota_a": 0.0, "ota_b": 0.0}
    stopped = False

    def push_all(now: float) -> None:
        nonlocal stopped
        left = central_sellable()
        shown = 0 if (setup.mode == "stop_sell" and left <= setup.stop_sell_at) else left
        if setup.mode == "stop_sell" and shown == 0 and left > 0:
            stopped = True
        for ota, lag in setup.sync_lag_s.items():
            heapq.heappush(heap, (now + lag, next(seq), "push", (ota, shown)))

    def track_window(now: float) -> None:
        now = min(now, setup.duration_s)  # pushes still arrive after the last request, but nobody books any more
        left = central_sellable()
        for ota in ("ota_a", "ota_b"):
            open_ = left <= 0 and view[ota] > 0 and setup.mode in ("free_sale", "stop_sell")
            if open_ and window_start[ota] is None:
                window_start[ota] = now
            elif not open_ and window_start[ota] is not None:
                window_total[ota] += now - window_start[ota]
                window_start[ota] = None

    while heap:
        now, _, kind, arg = heapq.heappop(heap)
        if kind == "request":
            ch = arg
            s = stats[ch]
            s["requests"] += 1
            left_before = central_sellable()
            if setup.mode == "allotments":
                ok = store.increment_if_available("h", f"std@{ch}", NIGHT)
                if ok:
                    s["confirmed"] += 1
                else:
                    s["turned_away"] += 1
                    s["turned_away_with_rooms_left"] += left_before > 0
            elif ch == "direct" or setup.mode == "central_holds":
                if ch != "direct":
                    s["sync_calls"] += 1
                ok = store.increment_if_available("h", "std", NIGHT)
                if ok:
                    s["confirmed"] += 1
                    push_all(now)
                else:
                    s["turned_away"] += 1
            else:  # an OTA selling from its own copy
                if view[ch] > 0:
                    view[ch] -= 1
                    s["confirmed"] += 1
                    heapq.heappush(heap, (now + setup.delivery_lag_s, next(seq), "deliver", ch))
                else:
                    s["turned_away"] += 1
                    s["turned_away_with_rooms_left"] += left_before > 0
        elif kind == "deliver":
            if store.increment_if_available("h", "std", NIGHT):
                push_all(now)
            else:
                stats[arg]["walked"] += 1  # the OTA confirmed a room the hotel no longer had
        elif kind == "push":
            ota, shown = arg
            view[ota] = shown
        if sold_out_at is None and central_sellable() <= 0:  # also when an OTA's sale takes the last room
            sold_out_at = now
        track_window(now)
    for ota in ("ota_a", "ota_b"):
        if window_start[ota] is not None:
            window_total[ota] += setup.duration_s - window_start[ota]
    unsold = central_sellable()
    audit = store.audit()
    store.close()
    total = {k: sum(s[k] for s in stats.values()) for k in stats["direct"]}
    return {"name": setup.name, "mode": setup.mode, "sync_lag_s": setup.sync_lag_s,
            "capacity": setup.capacity, "per_channel": stats, "confirmed": total["confirmed"],
            "walked": total["walked"], "roomed": total["confirmed"] - total["walked"], "unsold_rooms": unsold,
            "turned_away": total["turned_away"], "turned_away_with_rooms_left": total["turned_away_with_rooms_left"],
            "sync_calls": total["sync_calls"], "sold_out_at_s": None if sold_out_at is None else round(sold_out_at, 2),
            "oversell_window_s": {k: round(v, 2) for k, v in window_total.items()},
            "stop_sell_triggered": stopped, "inventory_over_allowance": audit["over_allowance"]}


def channels_example() -> dict:
    """Worked example 5: the oversell window and its two fixes."""
    base = dict(capacity=100, duration_s=120.0, rate_per_s=1.2)
    runs = [
        ChannelSetup("free sale, OTA lags 1 s / 1 s", "free_sale", {"ota_a": 1.0, "ota_b": 1.0}, **base),
        ChannelSetup("free sale, OTA lags 5 s / 30 s", "free_sale", {"ota_a": 5.0, "ota_b": 30.0}, **base),
        ChannelSetup("free sale, OTA lags 30 s / 120 s", "free_sale", {"ota_a": 30.0, "ota_b": 120.0}, **base),
        ChannelSetup("stop-sell at 10 left, lags 5 s / 30 s", "stop_sell", {"ota_a": 5.0, "ota_b": 30.0},
                     stop_sell_at=10, **base),
        ChannelSetup("allotments 30/45/25, demand as planned", "allotments", **base),
        ChannelSetup("allotments 30/45/25, demand 20/60/20", "allotments",
                     demand_share={"direct": 0.20, "ota_a": 0.60, "ota_b": 0.20}, **base),
        ChannelSetup("central inventory with holds", "central_holds", **base),
    ]
    return {"setup": {"capacity": 100, "night": NIGHT, "arrivals_per_s": 1.2, "duration_s": 120.0,
                      "planned_demand_share": {"direct": 0.30, "ota_a": 0.45, "ota_b": 0.25},
                      "delivery_lag_s": 1.0},
            "runs": [run(s) for s in runs]}
