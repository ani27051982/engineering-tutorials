"""Unit tests for example 2: profiles, opt-outs per channel and category.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications import Channel, PreferenceStore, UserProfile

pytestmark = pytest.mark.unit


def test_addresses_per_channel():
    p = UserProfile("ana", email="a@example.com", push_token="tok")
    assert p.address(Channel.EMAIL) == "a@example.com"
    assert p.address(Channel.SMS) is None
    assert p.address(Channel.PUSH) == "tok"


def test_opt_out_of_a_whole_channel():
    s = PreferenceStore()
    s.opt_out("ana", channel=Channel.SMS)
    assert not s.allows("ana", Channel.SMS, "orders")
    assert s.allows("ana", Channel.EMAIL, "orders")


def test_opt_out_of_a_category_everywhere():
    s = PreferenceStore()
    s.opt_out("ana", category="marketing")
    assert not any(s.allows("ana", c, "marketing") for c in Channel)
    assert s.allows("ana", Channel.EMAIL, "orders")


def test_opt_out_of_one_category_on_one_channel():
    s = PreferenceStore()
    s.opt_out("ana", channel="push", category="social")
    assert not s.allows("ana", Channel.PUSH, "social")
    assert s.allows("ana", Channel.EMAIL, "social")
    assert s.allows("ana", Channel.PUSH, "orders")
    assert s.opt_outs("ana") == [{"channel": "push", "category": "social"}]


def test_mandatory_category_ignores_opt_outs():
    s = PreferenceStore()
    s.opt_out("ana", channel=Channel.SMS)
    s.opt_out("ana", category="security")
    assert s.allows("ana", Channel.SMS, "security")


def test_opt_in_removes_exactly_one_rule():
    s = PreferenceStore()
    s.opt_out("ana", channel=Channel.SMS)
    s.opt_out("ana", category="marketing")
    assert s.opt_in("ana", channel=Channel.SMS) is True
    assert s.opt_in("ana", channel=Channel.SMS) is False
    assert s.allows("ana", Channel.SMS, "orders")
    assert not s.allows("ana", Channel.SMS, "marketing")


def test_opt_out_needs_a_channel_or_category():
    with pytest.raises(ValueError):
        PreferenceStore().opt_out("ana")
    with pytest.raises(ValueError):
        PreferenceStore().opt_out("ana", channel="fax")


def test_unknown_profile_is_a_key_error():
    with pytest.raises(KeyError):
        PreferenceStore().profile("ghost")


@pytest.mark.parametrize("kwargs", [
    {"user_id": ""}, {"user_id": "a/b"},
    {"user_id": "a", "quiet_start_minute": 60},
    {"user_id": "a", "quiet_start_minute": 1440, "quiet_end_minute": 0},
    {"user_id": "a", "utc_offset_minutes": 15 * 60},
])
def test_profile_validation(kwargs):
    with pytest.raises(ValueError):
        UserProfile(**kwargs)
