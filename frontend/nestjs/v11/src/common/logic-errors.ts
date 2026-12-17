/**
 * Helper that runs a call into the shared logic and turns any plain Error it
 * throws into a 400 Bad Request.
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
    if (error instanceof Error) throw new BadRequestException(error.message);
    throw error;
  }
}
