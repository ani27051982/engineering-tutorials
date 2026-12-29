/**
 * Helper that runs a call into the shared logic and turns a plain Error it
 * throws into a 400 Bad Request, leaving bugs such as a TypeError alone.
 *
 * @author Animesh Kumar Dubey
 */
import { BadRequestException } from '@nestjs/common';

/**
 * Runs a call into the shared logic and turns the `Error` it throws into a
 * `400 Bad Request` with the same message.
 *
 * The shared logic (src/logic) is framework-free, so it throws plain `Error`s
 * ("Unknown sort x", "Title is required"). We translate them here, at the
 * edge, instead of with a global exception filter that maps *every* `Error`
 * to 400: a bug such as a `TypeError` must stay a 500, not look like the
 * client's fault.
 */
export function asBadRequest<T>(fn: () => T): T {
  try {
    return fn();
  } catch (error) {
    // Exactly `Error`, not `instanceof`: a TypeError or RangeError is an Error too, but it is
    // our bug, and its text ("Cannot read properties of null") is not for the client.
    if (error instanceof Error && error.constructor === Error) throw new BadRequestException(error.message);
    throw error;
  }
}
