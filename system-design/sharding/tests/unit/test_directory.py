"""Unit tests for example 4, directory-based sharding.

Author: Animesh Kumar Dubey
"""

import pytest

from sharding import DirectoryRouter, tenant_of

pytestmark = pytest.mark.unit


def test_tenant_partition_function():
    assert tenant_of("acme:order-1") == "acme"
    assert tenant_of("solo") == "solo"


def test_all_keys_of_a_tenant_stay_together():
    router = DirectoryRouter(["s1", "s2"])
    owners = {router.shard_for(f"acme:{i}") for i in range(50)}
    assert len(owners) == 1


def test_new_tenants_go_to_least_loaded_shard():
    router = DirectoryRouter(["s1", "s2", "s3"])
    placed = [router.shard_for(f"t{i}:x") for i in range(6)]
    assert placed == ["s1", "s2", "s3", "s1", "s2", "s3"]


def test_explicit_assignment_pins_a_whale_tenant():
    router = DirectoryRouter(["shared", "dedicated"])
    router.assign("bigcorp", "dedicated")
    assert router.shard_for("bigcorp:invoice-1") == "dedicated"
    assert router.lookup("bigcorp") == "dedicated"
    assert router.lookup("unknown") is None
    with pytest.raises(KeyError):
        router.assign("x", "missing")


def test_added_shard_receives_new_tenants_and_copy_is_independent():
    router = DirectoryRouter(["s1"])
    router.shard_for("a:1")
    router.add_shard("s2")
    assert router.shard_for("b:1") == "s2"
    clone = router.copy()
    clone.assign("a", "s2")
    assert router.lookup("a") == "s1" and clone.lookup("a") == "s2"
    with pytest.raises(ValueError):
        router.add_shard("s1")
    with pytest.raises(ValueError):
        DirectoryRouter([])
