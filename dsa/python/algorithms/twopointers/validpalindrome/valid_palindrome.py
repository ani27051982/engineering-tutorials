"""Valid palindrome check with two pointers, skipping non-alphanumerics.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def _is_ascii_alnum(ch: str) -> bool:
    """``True`` for ``[A-Za-z0-9]`` only; ``str.isalnum`` alone also accepts 'é' or '٣'."""
    return ch.isascii() and ch.isalnum()


def is_palindrome(text: str) -> bool:
    """Return ``True`` if ``text`` reads the same both ways, ignoring case and non-alphanumerics.

    Only ASCII letters and digits count, so ``"No 'x' in Nixon"`` is a
    palindrome. An empty or all-punctuation string is a palindrome.
    Complexity: O(n) time, O(1) space (no cleaned copy is built).
    """
    i, j = 0, len(text) - 1
    while i < j:
        if not _is_ascii_alnum(text[i]):
            i += 1
        elif not _is_ascii_alnum(text[j]):
            j -= 1
        elif text[i].lower() != text[j].lower():
            return False
        else:
            i += 1
            j -= 1
    return True


def main() -> None:
    """Check palindromes from both ends, skipping punctuation and case, then a non-string input.

    Run from ``dsa/python``::

        python3 -m algorithms.twopointers.validpalindrome.valid_palindrome
    """
    print("== Valid palindrome ==")
    print(
        "is_palindrome('A man, a plan, a canal: Panama') -> "
        f"{is_palindrome('A man, a plan, a canal: Panama')}"
    )
    print(f"is_palindrome('race a car') -> {is_palindrome('race a car')}")
    # Edge case: nothing left after skipping punctuation reads the same both ways.
    print(f"is_palindrome('') -> {is_palindrome('')}, is_palindrome('.,!') -> {is_palindrome('.,!')}")
    try:
        is_palindrome(None)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"is_palindrome(None) -> error: {error}")


if __name__ == "__main__":
    main()
