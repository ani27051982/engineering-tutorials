/**
 * The publishing state machine of a video.
 *
 *   uploaded   --transcode_started-->  processing
 *   processing --transcode_finished--> ready
 *   processing --transcode_failed-->   failed  --retry--> processing
 *   uploaded, processing, failed --policy_blocked--> blocked  (content match)
 *   ready      --takedown-->           blocked --reinstate--> ready
 *                                      blocked --retry-->     processing  (reinstated before its transcode was done)
 *
 * Every step is driven by a message (a worker finished, a policy check
 * matched, a moderator acted), and messages are delivered at least once
 * and sometimes late. Two rules keep the state right:
 *
 *   - **idempotent steps:** each message carries a `stepId`; a step already
 *     applied is acknowledged and changes nothing (a redelivered
 *     "transcode finished" does not publish twice, or emit a second
 *     notification to subscribers);
 *   - **only legal transitions:** a late "transcode finished" for a video
 *     that was taken down meanwhile is refused (409). A plain "status"
 *     column written last-writer-wins would flip it back to ready and
 *     republish removed content.
 *
 * Writers may also pass `expectedVersion` (compare-and-set), so two
 * moderators acting on stale screens cannot overwrite each other.
 * @module publish
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { VideoError } from './errors.js';

/** state -> event -> next state */
export const TRANSITIONS = Object.freeze({
  uploaded: Object.freeze({ transcode_started: 'processing', policy_blocked: 'blocked' }),
  processing: Object.freeze({ transcode_finished: 'ready', transcode_failed: 'failed', policy_blocked: 'blocked' }),
  ready: Object.freeze({ takedown: 'blocked' }),
  failed: Object.freeze({ retry: 'processing', policy_blocked: 'blocked' }),
  blocked: Object.freeze({ reinstate: 'ready', retry: 'processing' }),
});

/** All states. */
export const STATES = Object.freeze(Object.keys(TRANSITIONS));

/** Per-video state with idempotent, versioned transitions. */
export class PublishStateMachine {
  /** @type {Map<string, {state: string, version: number, steps: Set<string>, history: object[]}>} */
  #videos = new Map();

  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {(videoId: string, from: string, to: string, event: string) => void} [options.onTransition]
   *   called once per real transition (publish notifications, metrics)
   */
  constructor({ clock = systemClock, onTransition = () => {} } = {}) {
    Object.assign(this, { clock, onTransition });
    this.stats = { transitions: 0, duplicates: 0, refused: 0 };
  }

  /**
   * Registers a new video in state `uploaded`. Idempotent.
   * @param {string} videoId
   * @returns {{state: string, version: number}}
   */
  create(videoId) {
    if (!this.#videos.has(videoId)) this.#videos.set(videoId, { state: 'uploaded', version: 1, steps: new Set(), history: [] });
    return this.get(videoId);
  }

  /**
   * @param {string} videoId
   * @returns {{state: string, version: number, history: object[]}}
   * @throws {VideoError} 404
   */
  get(videoId) {
    const v = this.#videos.get(videoId);
    if (!v) throw new VideoError(404, 'video not found');
    return { state: v.state, version: v.version, history: v.history.map((h) => ({ ...h })) };
  }

  /** @param {string} videoId @returns {boolean} */
  has(videoId) {
    return this.#videos.has(videoId);
  }

  /**
   * Applies one step.
   * @param {string} videoId
   * @param {{event: string, stepId: string, expectedVersion?: number}} step
   * @returns {{state: string, version: number, changed: boolean, duplicate: boolean}}
   * @throws {VideoError} 404 unknown video, 409 illegal transition or version mismatch
   */
  apply(videoId, { event, stepId, expectedVersion }) {
    const v = this.#videos.get(videoId);
    if (!v) throw new VideoError(404, 'video not found');
    if (typeof stepId !== 'string' || stepId === '') throw new TypeError('stepId is required');
    if (v.steps.has(stepId)) {
      this.stats.duplicates++;
      return { state: v.state, version: v.version, changed: false, duplicate: true };
    }
    if (expectedVersion !== undefined && expectedVersion !== v.version) {
      this.stats.refused++;
      throw new VideoError(409, `version is ${v.version}, not ${expectedVersion}`);
    }
    const next = TRANSITIONS[v.state]?.[event];
    if (!next) {
      this.stats.refused++;
      throw new VideoError(409, `cannot ${event} a video that is ${v.state}`);
    }
    const from = v.state;
    v.state = next;
    v.version++;
    v.steps.add(stepId);
    v.history.push({ from, to: next, event, stepId, at: this.clock.now() });
    this.stats.transitions++;
    this.onTransition(videoId, from, next, event);
    return { state: v.state, version: v.version, changed: true, duplicate: false };
  }
}
