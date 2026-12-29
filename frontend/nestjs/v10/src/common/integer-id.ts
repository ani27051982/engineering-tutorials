/**
 * Range check for ids that arrive from a client, so an impossible id means
 * "not found" on every database.
 *
 * @author Animesh Kumar Dubey
 */

/** The largest value of the INTEGER / INT columns that hold our ids (2^31 - 1). */
export const MAX_ID = 2_147_483_647;

/**
 * Whether an id can exist at all: ids start at 1 and live in 32-bit columns.
 *
 * `ParseIntPipe` only checks that the text is an integer. PostgreSQL and SQL
 * Server do not answer "no rows" for `id = 2147483648`: they fail the query
 * (out of range for type integer), and the caller gets a 500 instead of a 404.
 */
export function isPossibleId(id: number): boolean {
  return Number.isInteger(id) && id >= 1 && id <= MAX_ID;
}
