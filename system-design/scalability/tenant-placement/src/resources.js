/**
 * What a customer needs and what a server has: four numbers that cannot be traded for each other. A server is full
 * when the first of them is used up.
 * @module resources
 *
 * @author Animesh Kumar Dubey
 */

/** The four resources: cores, GB of memory, GB of disk, database connections. */
export const RESOURCES = Object.freeze(['cpu', 'memory', 'disk', 'connections']);

/**
 * The servers that can be rented. The prices are inputs: put in your own and run the examples again. `price` is per
 * month for the machine, and every server also costs `UPKEEP` for what does not depend on its size: backups,
 * monitoring, updates, a share of the person on call.
 */
export const SIZES = Object.freeze({
  S: Object.freeze({ cpu: 2, memory: 8, disk: 200, connections: 200, price: 90 }),
  M: Object.freeze({ cpu: 4, memory: 16, disk: 400, connections: 400, price: 170 }),
  L: Object.freeze({ cpu: 8, memory: 32, disk: 800, connections: 800, price: 330 }),
  XL: Object.freeze({ cpu: 16, memory: 64, disk: 1600, connections: 1600, price: 650 }),
});

/** Money per server and month, whatever its size. */
export const UPKEEP = 40;

/** @param {string} size @returns {number} money per month for one server */
export const monthly = (size) => SIZES[size].price + UPKEEP;

/** Nothing of anything. */
export const none = () => ({ cpu: 0, memory: 0, disk: 0, connections: 0 });

/** @returns {object} a + b * times, as a new vector */
export function plus(a, b, times = 1) {
  return { cpu: a.cpu + b.cpu * times, memory: a.memory + b.memory * times, disk: a.disk + b.disk * times, connections: a.connections + b.connections * times };
}

/** @returns {object} the larger one of each resource */
export function larger(a, b) {
  return { cpu: Math.max(a.cpu, b.cpu), memory: Math.max(a.memory, b.memory), disk: Math.max(a.disk, b.disk), connections: Math.max(a.connections, b.connections) };
}

/** @returns {object} every resource times a number */
export const times = (a, factor) => plus(none(), a, factor);

/** Which resource is used most, as a share of what is there. @returns {{resource: string, share: number}} */
export function fullest(need, capacity) {
  let best = { resource: RESOURCES[0], share: 0 };
  for (const resource of RESOURCES) {
    const share = need[resource] / capacity[resource];
    if (share > best.share) best = { resource, share };
  }
  return best;
}

/** Whether a need fits into a share of a capacity. The tiny allowance is for sums of floating point numbers. */
export function fits(need, capacity, share = 1) {
  return RESOURCES.every((r) => need[r] <= capacity[r] * share + 1e-9);
}

/** The smallest size that holds the need at this share, or null. @param {object} need @param {number} [share] */
export function smallestSize(need, share = 1) {
  return Object.keys(SIZES).find((size) => fits(need, SIZES[size], share)) ?? null;
}
