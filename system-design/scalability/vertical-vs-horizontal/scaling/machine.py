"""One machine as four resources (cores, memory, disk IOPS, network) and which one runs out first.

Scaling up means buying a bigger box, and a bigger box has more of everything,
but not in the proportions the workload needs. :func:`capacity` takes one
instance type from the price table (:mod:`scaling.cost`) and a workload, and
returns the requests per second each resource could carry on its own:

* **cores**: the USL fit of example 1 (global lock or striped locks) for the
  workload's own share of orders, so 64 cores are not 64 times one core and a
  mix with more orders, which cost more CPU and hold the lock longer, does less.
  Above the 32 cores that were measured this is an upper bound: the model
  itself gets slower there, which the fit does not show;
* **memory**: decides the cache hit rate (a Zipf workload, so the first
  gigabytes of cache are worth far more than the last), which decides how
  many reads reach the disk;
* **disk IOPS**: cache misses cost one read each, an order costs
  ``iops_per_order`` (log write with fsync, data page, index page);
* **network**: request plus response bytes against the NIC's sustained rate.

The smallest of the four is the box's capacity and names its bottleneck. The
box here runs the whole service (app and database), which is what "scale up"
means at the start.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

from scaling.cores import CoreModel, fitted


@dataclass(frozen=True)
class Instance:
    """An instance type: size, resources and an illustrative on-demand price."""

    name: str
    vcpus: int
    memory_gb: int
    disk_iops: int
    nic_gbps: float
    usd_per_hour: float
    family: str = "general purpose"

    @property
    def usd_per_month(self) -> float:
        """730 hours a month."""
        return self.usd_per_hour * 730

    @property
    def usd_per_vcpu_hour(self) -> float:
        """Price of one vCPU for one hour (flat within a family, steep at the top)."""
        return self.usd_per_hour / self.vcpus


@dataclass(frozen=True)
class Workload:
    """What the catalogue asks of one box."""

    write_share: float = 0.10
    products: int = 100_000_000
    item_kb: float = 2.0
    zipf_s: float = 0.9
    cache_share_of_memory: float = 0.6  # the rest is the OS, the app, the database's own buffers
    reserved_gb: float = 4.0
    iops_per_order: float = 3.0
    bytes_per_request: int = 10_000  # request + response + replication, on the wire
    nic_usable: float = 0.7


def zipf_hit_rate(cached: float, items: float, s: float) -> float:
    """Share of requests for the ``cached`` most popular of ``items`` (Zipf(s), integral approximation).

    ``H(k) ~ (k^(1-s) - 1) / (1 - s) + 0.5772`` (generalised harmonic number,
    Euler-Maclaurin, s < 1); the hit rate of a cache holding the top ``k`` is
    ``H(k) / H(n)``.
    """
    if cached <= 0:
        return 0.0
    if cached >= items:
        return 1.0

    def h(k: float) -> float:
        return (k ** (1.0 - s) - 1.0) / (1.0 - s) + 0.5772

    return h(cached) / h(items)


def capacity(box: Instance, work: Workload = Workload(), stripes: int = 64) -> dict:
    """Requests/s each resource of ``box`` allows, the minimum, and the bottleneck."""
    cpu = fitted(stripes, CoreModel(write_share=work.write_share)).predict(box.vcpus)
    cache_gb = max(0.0, (box.memory_gb - work.reserved_gb) * work.cache_share_of_memory)
    cached_items = cache_gb * 1024 * 1024 / work.item_kb
    hit = zipf_hit_rate(cached_items, work.products, work.zipf_s)
    iops_per_request = (1 - work.write_share) * (1 - hit) + work.write_share * work.iops_per_order
    disk = box.disk_iops / iops_per_request
    nic = box.nic_gbps * 1e9 / 8 * work.nic_usable / work.bytes_per_request
    limits = {"cores": cpu, "disk": disk, "network": nic}
    bottleneck = min(limits, key=limits.get)
    return {
        "box": box.name,
        "vcpus": box.vcpus,
        "memory_gb": box.memory_gb,
        "cache_hit_rate": round(hit, 4),
        "limits_per_s": {k: round(v, 0) for k, v in limits.items()},
        "capacity_per_s": round(limits[bottleneck], 0),
        "bottleneck": bottleneck,
        "usd_per_month": round(box.usd_per_month, 2),
        "usd_per_month_per_1k_rps": round(box.usd_per_month / (limits[bottleneck] / 1000), 2),
    }
