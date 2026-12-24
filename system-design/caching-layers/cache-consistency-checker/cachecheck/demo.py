"""``python -m cachecheck.demo``: print the worked examples (``make run-all`` runs it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

from cachecheck.examples import blind_checker, cheap_checks, core_check, finding_cause, planted_bugs, slow_vs_wrong
from cachecheck.tracing import CAUSES


def nines_text(row: dict[str, Any]) -> str:
    """``1.91`` when measured, ``>=3.77`` when no sample was wrong, ``unknown`` when nobody can say."""
    if row["nines"] is None:
        return "unknown"
    return f"{'>=' if row['bound'] == 'at least' else ''}{row['nines']:.2f}"


def print_core_check(d: dict[str, Any]) -> None:
    """Example 1."""
    print("1. The core check: the stream says x is at version 4")
    print(f"   {'a replica answers':<28}{'verdict':<12}by version only")
    for r in d["verdicts"]:
        print(f"   {r['answer']:<28}{r['by_value']:<12}{r['by_version_only']}")
    for look in d["fleet"]:
        answers = ", ".join(f"{r['replica']} {r['state']}{'' if r['version'] is None else ' v' + str(r['version'])} "
                            f"({r['verdict']}, {'processed' if r['processed'] else 'not processed'})"
                            for r in look["replicas"])
        print(f"   {look['when']}: {answers}")


def print_slow_vs_wrong(d: dict[str, Any]) -> None:
    """Example 2."""
    print(f"\n2. Slow or wrong: looks at {', '.join(f'{a:g}' for a in d['look_ages_s'])} s after the write")
    for r in d["replicas"]:
        ages = ", ".join(f"{a:g}" for a in r["wrong_at_min"]) or "never"
        end = "" if r["cleared_s"] is None else f", cleared at {r['cleared_s']:g} s"
        kind = f"{r['kind']}, {r['cause']}" if r["kind"] else "no finding"
        print(f"   {r['replica']:<10} {len(r['looks']):>2} looks, reported wrong at minute: {ages} ({kind}{end})")
    for a in d["ages"]:
        print(f"   at {a['age_min']:>2g} min: {a['wrong']} of {a['samples']} samples wrong, {nines_text(a)} nines")


def print_cheap_checks(d: dict[str, Any]) -> None:
    """Example 3."""
    print(f"\n3. Checking cheaply: {d['writes']:,} writes, 3 replicas, one of them 15 s late, 1 delete in 50 lost")
    print(f"   {'database asked':<16}{'db reads':>9}{'per 1,000 writes':>18}{'cache reads':>13}{'suspects':>10}"
          f"{'findings':>10}")
    names = {"always": "at every look", "on_suspect": "for a suspect", "at_age": "at an age"}
    for r in d["modes"]:
        print(f"   {names[r['ask_database']]:<16}{r['database_reads']:>9,}{r['per_1000_writes']:>18,}"
              f"{r['cache_reads']:>13,}{r['suspects']:>10,}{r['findings']:>10,}")
    n = d["not_found"]
    f = n["findings"][0]
    print(f"   cached 'not found' has no version: {n['suspects']} suspects, {n['database_reads']} database reads, "
          f"{len(n['findings'])} finding ({f['key']} on {f['replica']} says {f['seen']}, version "
          f"{f['expected_version']} exists)")


def print_planted_bugs(d: dict[str, Any]) -> None:
    """Example 4."""
    print("\n4. Planted bugs: 10 minutes each, 10 writes/s, every key checked")
    print(f"   {'bug':<18}{'findings':>9}{'missed':>8}{'false':>7}{'suspect':>9}{'report':>8}{'1 min':>8}{'5 min':>8}"
          f"{'10 min':>8}{'look at once':>14}{'version only':>14}")
    for r in d["runs"]:
        soon = [f"{r[k]:.1f} s" if r[k] is not None else "-" for k in ("suspect_after_s", "reported_after_s")]
        print(f"   {r['bug']:<18}{r['findings']:>9,}{r['missed']:>8}{r['false_alarms']:>7}{soon[0]:>9}{soon[1]:>8}"
              + "".join(f"{nines_text(a):>8}" for a in r["ages"])
              + f"{r['findings_when_looking_at_once']:>14,}{r['findings_by_version_only']:>14,}")
    print("   clean samples needed to claim nines: "
          + ", ".join(f"{p['samples']:,} for {p['nines']:g}" for p in d["proof"]))


def print_finding_cause(d: dict[str, Any]) -> None:
    """Example 5."""
    print("\n5. Finding the cause: a trace kept only for 10 s after each write")
    for r in d["runs"]:
        causes = ", ".join(f"{cause} {n:,}" for cause, n in r["causes"].items())
        print(f"   {r['bug']:<18}{r['findings']:>6,} findings, trace says: {causes}")
    s = d["story"]
    print(f"   {s['key']} on {s['replica']} answers {s['seen']} instead of version {s['version']}: {CAUSES[s['cause']]}")
    for r in s["records"]:
        print(f"      +{r['after_ms']:>6.1f} ms  {r['where']:<9} {r['action']:<9} version {r['version']}")
    w, v = d["short_window"], d["volume"]
    print(f"   the same bug with a window of {w['window_ms']} ms: "
          + ", ".join(f"{cause} {n}" for cause, n in w["causes"].items()))
    print(f"   log volume at {v['reads_per_write']} reads per write: {v['records_kept']:,} records instead of "
          f"{v['records_if_everything_is_logged']:,} ({v['share_kept']:.1%})")


def print_blind_checker(d: dict[str, Any]) -> None:
    """The failure timeline: one letter per minute."""
    print("\n6. The checker in trouble: its state at minutes 1 to 20 (o = ok, X = inconsistent, ? = unknown)")
    letters = {"ok": "o", "inconsistent": "X", "unknown": "?"}
    for name, run in d.items():
        mine = "".join(letters[m["state"]] for m in run["minutes"])
        naive = "".join(letters[m["naive_state"]] for m in run["minutes"])
        worst = max(m["delay_s"] for m in run["minutes"])
        print(f"   {name:<18}{mine}   counting wrong answers only: {naive}   worst delay {worst:.0f} s, missed events "
              f"{run['events_missed']}, wrong entries never reported {run['never_reported']}")


def main() -> None:
    """Run and print every example."""
    print_core_check(core_check())
    print_slow_vs_wrong(slow_vs_wrong())
    print_cheap_checks(cheap_checks())
    print_planted_bugs(planted_bugs())
    print_finding_cause(finding_cause())
    print_blind_checker(blind_checker())


if __name__ == "__main__":
    main()
