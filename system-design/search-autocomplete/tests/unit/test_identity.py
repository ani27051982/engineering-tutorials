"""Unit tests for the signed user token.

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete.identity import SECRET_VARIABLE, UserTokens

pytestmark = pytest.mark.unit

SECRET = b"0123456789abcdef"


def test_a_token_proves_one_user_under_one_secret():
    tokens = UserTokens(SECRET)
    ana = tokens.issue("ana")
    assert tokens.valid("ana", ana)
    assert UserTokens(SECRET).valid("ana", ana)  # another server process with the same secret
    assert not tokens.valid("bo", ana)
    assert not UserTokens.random().valid("ana", ana)
    assert not any(tokens.valid("ana", t) for t in ("", ana[:-1], ana + "0", "\u00e9\ud800"))


def test_an_empty_secret_variable_is_no_secret_and_a_short_one_is_refused():
    assert UserTokens.from_env({}) is None and UserTokens.from_env({SECRET_VARIABLE: ""}) is None
    assert UserTokens.from_env({SECRET_VARIABLE: SECRET.decode()}).valid("ana", UserTokens(SECRET).issue("ana"))
    for short in (b"", b"secret"):
        with pytest.raises(ValueError):
            UserTokens(short)
