//! # Sieve of Eratosthenes
//!
//! All primes up to `n`: cross out the multiples of every prime, and what
//! is never crossed out is prime. O(n log log n) time, O(n) space.
//!
//! Author: Animesh Kumar Dubey

/// Every prime `<= n`, ascending. `n < 2` (including negative `n`) gives an
/// empty list without allocating anything.
///
/// 1. `is_prime[0..=n]` starts true except for 0 and 1.
/// 2. For each `p` with `p * p <= n` that is still marked prime, cross out
///    `p*p, p*p + p, p*p + 2p, …`. Starting at `p*p` is enough: a smaller
///    multiple `k·p` with `k < p` was already crossed out by the prime
///    factors of `k`. Stopping at `√n` is enough for the same reason.
/// 3. Collect the indices still marked. The table includes `n` itself
///    (`0..=n`): a `< n` bound would drop `n` when it is prime.
///
/// O(n log log n) time, O(n) space.
///
/// ```
/// use dsa::algorithms::math::sieve::sieve;
/// assert_eq!(sieve(30), vec![2, 3, 5, 7, 11, 13, 17, 19, 23, 29]);
/// assert!(sieve(-5).is_empty());
/// ```
pub fn sieve(n: i64) -> Vec<usize> {
    let Ok(n) = usize::try_from(n) else {
        return Vec::new(); // negative n: no primes, nothing allocated
    };
    if n < 2 {
        return Vec::new();
    }
    let mut is_prime = vec![true; n + 1];
    is_prime[0] = false;
    is_prime[1] = false;
    let mut p = 2;
    while p * p <= n {
        if is_prime[p] {
            for multiple in (p * p..=n).step_by(p) {
                is_prime[multiple] = false;
            }
        }
        p += 1;
    }
    is_prime
        .iter()
        .enumerate()
        .filter_map(|(i, &prime)| prime.then_some(i))
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn is_prime_slow(k: usize) -> bool {
        k >= 2 && (2..k).take_while(|d| d * d <= k).all(|d| k % d != 0)
    }

    #[test]
    fn small_limits() {
        assert!(sieve(-5).is_empty());
        assert!(sieve(0).is_empty());
        assert!(sieve(1).is_empty());
        assert_eq!(sieve(2), vec![2]);
        assert_eq!(sieve(3), vec![2, 3]);
        assert_eq!(sieve(10), vec![2, 3, 5, 7]);
    }

    #[test]
    fn includes_n_when_prime() {
        assert_eq!(sieve(97).last(), Some(&97));
        assert_eq!(sieve(100).last(), Some(&97));
        assert_eq!(sieve(97).len(), 25);
    }

    #[test]
    fn agrees_with_trial_division() {
        let expected: Vec<usize> = (0..=2000).filter(|&k| is_prime_slow(k)).collect();
        assert_eq!(sieve(2000), expected);
    }

    #[test]
    fn squares_of_primes_are_crossed_out() {
        let primes = sieve(121);
        assert!(!primes.contains(&4) && !primes.contains(&49) && !primes.contains(&121));
    }
}
