/**
 * Blue/green deployment: two identical environments, one live, and an atomic
 * switch between them.
 *
 * `blue` and `green` run side by side. One takes all traffic; the other is
 * idle. A release goes like this:
 *
 * 1. `deploy` the new version to the idle environment (users see nothing);
 * 2. `beginSwitch` health-checks it and refuses an empty or unhealthy one;
 * 3. `completeSwitch` flips the router in one assignment, so no request ever
 *    sees a half-switched state;
 * 4. if anything looks wrong, `rollback` flips straight back: the old version
 *    is still running on the other side, so rollback is instant and needs no
 *    health check.
 *
 * The switch has two phases so that the in-between state is visible and
 * guarded: while a switch is in progress, deploying to the target, starting a
 * second switch or rolling back is an error. Behaviour matches
 * `fixtures/regression/bluegreen.json`.
 *
 * @module microservices/bluegreen/blue-green
 *
 * @author Animesh Kumar Dubey
 */

/** Name of the environment that is live at the start. */
export const BLUE = 'blue';
/** Name of the environment that is idle at the start. */
export const GREEN = 'green';

const OTHER = Object.freeze({ [BLUE]: GREEN, [GREEN]: BLUE });

/** A deploy, switch or rollback that is not allowed right now. */
export class DeploymentError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'DeploymentError';
  }
}

/**
 * @callback Handler
 * @param {{method?: string, path: string, headers?: Record<string, string>, body?: string}} request
 * @returns {{status: number, headers?: Record<string, string>, body?: string}
 *   | Promise<{status: number, headers?: Record<string, string>, body?: string}>}
 */

/** Two environments behind one router. */
export class BlueGreenDeployment {
  /** @type {Map<string, {version: string, handler: Handler} | null>} */
  #envs = new Map();
  #live = BLUE;
  /** @type {string | null} where `rollback` goes; null = nowhere */
  #rollbackTarget = null;
  #switching = false;
  #verified = false; // the reserved switch has passed its health check
  #healthPath;

  /**
   * Starts with `initialVersion` live on blue and green empty.
   * @param {string} initialVersion
   * @param {Handler} initialHandler
   * @param {{healthPath?: string}} [options] path answered with 200 by a healthy version
   */
  constructor(initialVersion, initialHandler, { healthPath = '/health' } = {}) {
    this.#envs.set(BLUE, { version: initialVersion, handler: initialHandler });
    this.#envs.set(GREEN, null);
    this.#healthPath = healthPath;
  }

  /** @returns {string} the environment taking traffic */
  live() {
    return this.#live;
  }

  /** @returns {string} the other environment */
  idle() {
    return OTHER[this.#live];
  }

  /**
   * @param {string} env "blue" or "green"
   * @returns {string} the version deployed there, or "" when empty
   * @throws {DeploymentError} for an unknown environment name
   */
  versionOf(env) {
    if (!this.#envs.has(env)) throw new DeploymentError(`unknown environment ${JSON.stringify(env)}`);
    return this.#envs.get(env)?.version ?? '';
  }

  /** @returns {boolean} true between `beginSwitch` and `completeSwitch` / `abortSwitch` */
  isSwitching() {
    return this.#switching;
  }

  /**
   * Installs a version on the idle environment.
   * @param {string} version
   * @param {Handler} handler
   * @returns {string} the idle environment's name
   * @throws {DeploymentError} while a switch is in progress
   */
  deploy(version, handler) {
    if (this.#switching) throw new DeploymentError('a switch is in progress');
    const target = this.idle();
    this.#envs.set(target, { version, handler });
    // The idle side *was* the rollback target; it now runs something untested.
    this.#rollbackTarget = null;
    return target;
  }

  /**
   * Health-checks the idle environment and reserves the switch.
   *
   * The reservation is taken *before* the (possibly slow) health check, so a
   * deploy or a second switch cannot sneak in while it runs, and it is
   * released again if the check fails: a failed check changes nothing.
   *
   * @returns {Promise<string>} the target environment's name
   * @throws {DeploymentError} switch already in progress, idle side empty or unhealthy
   */
  async beginSwitch() {
    if (this.#switching) throw new DeploymentError('a switch is already in progress');
    const target = this.idle();
    const deployment = this.#envs.get(target);
    if (deployment === null) throw new DeploymentError(`${target} has nothing deployed`);
    this.#switching = true;
    if (!(await this.#healthy(deployment))) {
      this.#switching = false;
      throw new DeploymentError(`${target} (${deployment.version}) failed its health check`);
    }
    this.#verified = true;
    return target;
  }

  /**
   * @param {{handler: Handler}} deployment
   * @returns {Promise<boolean>} true when GET <healthPath> answers 200
   */
  async #healthy(deployment) {
    try {
      const response = await deployment.handler({ method: 'GET', path: this.#healthPath, headers: {} });
      return response.status === 200;
    } catch {
      // A crashing health check means unhealthy, not a crashed deployment tool.
      return false;
    }
  }

  /**
   * Flips traffic to the reserved target.
   * @returns {string} the new live name
   * @throws {DeploymentError} when no switch is in progress, or its health check is still running
   */
  completeSwitch() {
    this.#requireVerifiedSwitch();
    // One assignment is the atomic step: every later request sees the new side.
    [this.#rollbackTarget, this.#live] = [this.#live, this.idle()];
    this.#switching = false;
    this.#verified = false;
    return this.#live;
  }

  /**
   * Cancels a reserved switch; the live side never changed.
   * @throws {DeploymentError} when no switch is in progress, or its health check is still running
   */
  abortSwitch() {
    this.#requireVerifiedSwitch();
    this.#switching = false;
    this.#verified = false;
  }

  /** While beginSwitch() awaits the health check, others may call in between. */
  #requireVerifiedSwitch() {
    if (!this.#switching) throw new DeploymentError('no switch in progress');
    if (!this.#verified) throw new DeploymentError('the health check is still running');
  }

  /**
   * `beginSwitch` then `completeSwitch`.
   * @returns {Promise<string>} the new live name
   */
  async switchOver() {
    await this.beginSwitch();
    return this.completeSwitch();
  }

  /**
   * Sends traffic back to the previous environment at once, without a health
   * check (it was serving a moment ago). A second rollback rolls forward.
   * @returns {string} the new live name
   * @throws {DeploymentError} while switching, or with nothing to roll back to
   */
  rollback() {
    if (this.#switching) throw new DeploymentError('a switch is in progress');
    if (this.#rollbackTarget === null) throw new DeploymentError('nothing to roll back to');
    [this.#rollbackTarget, this.#live] = [this.#live, this.#rollbackTarget];
    return this.#live;
  }

  /**
   * Serves a request from the live environment (the old side while a switch is in progress).
   * @param {{method?: string, path: string, headers?: Record<string, string>, body?: string}} request
   * @returns {Promise<{status: number, headers?: Record<string, string>, body?: string}>}
   */
  async handle(request) {
    // The live side always has a deployment: only the idle side is ever empty.
    return this.#envs.get(this.#live).handler(request);
  }
}

/**
 * Runnable demo: v1 runs on blue. v2 is deployed to the idle green side
 * while users keep hitting v1, passes its health check and becomes live in
 * one switch; `rollback()` flips back instantly because blue was never
 * stopped. A broken v3 fails its health check, so the switch is refused and
 * v2 keeps serving. Also shows the two-phase switch with abort and the
 * errors for rolling back with nothing to return to.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/bluegreen/blue-green.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Blue/Green Deployment: two environments, one switch ==');
  const version = (name, healthy = true) => ({ path }) =>
    path === '/health' ? { status: healthy ? 200 : 500, body: healthy ? 'ok' : 'db migration missing' } : { status: 200, body: name };
  const bg = new BlueGreenDeployment('v1', version('v1'));
  const serve = async () => (await bg.handle({ method: 'GET', path: '/orders' })).body;
  const state = () => `live ${bg.live()} (${bg.versionOf(bg.live())}), idle ${bg.idle()} (${bg.versionOf(bg.idle()) || 'empty'})`;
  console.log(`start -> ${state()}; GET /orders -> ${await serve()}`);
  try {
    bg.rollback();
  } catch (err) {
    console.log(`rollback() before any switch -> error: ${err.name}: ${err.message}`);
  }
  console.log(`deploy('v2') -> ${bg.deploy('v2', version('v2'))}; users still get ${await serve()}`);
  console.log(`switchOver() -> ${await bg.switchOver()}; ${state()}; GET /orders -> ${await serve()}`);
  // Blue still runs v1, so going back is one flip with no redeploy.
  console.log(`rollback() -> ${bg.rollback()}; GET /orders -> ${await serve()}`);
  console.log(`switchOver() again -> ${await bg.switchOver()}; GET /orders -> ${await serve()}`);
  bg.deploy('v3', version('v3', false));
  try {
    await bg.switchOver();
  } catch (err) {
    console.log(`deploy broken v3, switchOver() -> error: ${err.name}: ${err.message}; GET /orders -> ${await serve()}`);
  }
  bg.deploy('v3.1', version('v3.1'));
  console.log(`deploy v3.1, beginSwitch() -> ${await bg.beginSwitch()}; isSwitching ${bg.isSwitching()}`);
  try {
    bg.deploy('v4', version('v4'));
  } catch (err) {
    console.log(`deploy during a switch -> error: ${err.name}: ${err.message}`);
  }
  bg.abortSwitch();
  console.log(`abortSwitch() -> ${state()}`);
  try {
    bg.versionOf('red');
  } catch (err) {
    console.log(`versionOf('red') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
