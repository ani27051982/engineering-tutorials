/**
 * Error types shared by the tutorial data structures.
 *
 * Why a custom class? Callers (and the regression tests) need to tell
 * "you used the structure wrongly" apart from genuine bugs such as a
 * `TypeError`. Index problems use the built-in {@link RangeError}; operations
 * that need at least one element throw {@link EmptyCollectionError}.
 *
 * @module datastructures/errors
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Thrown when an operation needs an element but the collection is empty
 * (for example `pop()` on an empty stack or `min()` on an empty tree).
 */
export class EmptyCollectionError extends Error {
  /**
   * @param {string} [message] human-readable explanation
   */
  constructor(message = 'collection is empty') {
    super(message);
    this.name = 'EmptyCollectionError';
  }
}
