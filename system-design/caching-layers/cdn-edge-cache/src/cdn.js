/**
 * A whole CDN on one clock: 3 regions, 12 edge PoPs (4 per region, each
 * with several cache servers on a consistent-hash ring), an optional
 * regional shield tier (one shield per region), and the origin in North
 * America. Links between tiers are modelled as a round trip time plus the
 * time to send the body:
 *
 *   client --(8-18 ms)--> edge PoP --(8-105 ms)--> regional shield --(12/85/160 ms)--> origin
 *
 * Without the shield tier every PoP goes straight to the origin (the PoP's
 * own path to the origin, about the shield hop plus the shield's). With it,
 * the 4 PoPs of a region share one shield, so the origin sees at most one
 * request per object per region instead of one per PoP (and with request
 * collapsing, one at a time). If a shield cannot be reached its PoPs fall
 * back to the origin directly.
 * @module cdn
 *
 * @author Animesh Kumar Dubey
 */

import { EdgeCache, bodyBytes } from './edge.js';
import { Pop } from './pop.js';

/** The default topology. RTTs in ms. */
export const REGIONS = Object.freeze([
  { name: 'na', country: 'US', clientShare: 0.45, shieldToOriginMs: 12, pops: [
    { id: 'iad', clientMs: 8, shieldMs: 8 }, { id: 'ord', clientMs: 12, shieldMs: 18 },
    { id: 'dfw', clientMs: 14, shieldMs: 25 }, { id: 'sjc', clientMs: 10, shieldMs: 62 }] },
  { name: 'eu', country: 'DE', clientShare: 0.35, shieldToOriginMs: 85, pops: [
    { id: 'fra', clientMs: 9, shieldMs: 8 }, { id: 'ams', clientMs: 11, shieldMs: 10 },
    { id: 'lhr', clientMs: 12, shieldMs: 14 }, { id: 'cdg', clientMs: 10, shieldMs: 12 }] },
  { name: 'ap', country: 'JP', clientShare: 0.20, shieldToOriginMs: 160, pops: [
    { id: 'nrt', clientMs: 12, shieldMs: 8 }, { id: 'sin', clientMs: 15, shieldMs: 70 },
    { id: 'syd', clientMs: 18, shieldMs: 105 }, { id: 'hkg', clientMs: 14, shieldMs: 50 }] },
]);

/** Bytes per ms: a client connection (50 Mbit/s) and a backbone flow between tiers (400 Mbit/s). */
export const CLIENT_BYTES_PER_MS = 6_250;
export const BACKBONE_BYTES_PER_MS = 50_000;

/**
 * A network link on the clock: half the RTT out, the target, half the RTT
 * back plus the body's transfer time.
 * @param {object} timers @param {(req: object) => Promise<object>} target @param {number} rttMs @param {number} bytesPerMs
 */
export function link(timers, target, rttMs, bytesPerMs = BACKBONE_BYTES_PER_MS) {
  return async (req) => {
    await timers.sleep(rttMs / 2);
    const res = await target(req);
    await timers.sleep(rttMs / 2 + bodyBytes(res.body) / bytesPerMs);
    return res;
  };
}

/**
 * @param {object} o
 * @param {object} o.timers
 * @param {{handle: Function}} o.origin
 * @param {'none'|'regional'|'single'} [o.shield] no shield, one per region, or one origin shield next to the origin for everyone
 * @param {boolean} [o.collapsing]
 * @param {boolean} [o.honourSie]
 * @param {number} [o.serversPerPop]
 * @param {number} [o.edgeServerBytes] cache size of one edge server
 * @param {number} [o.shieldBytes] cache size of one shield
 * @param {number} [o.upstreamTimeoutMs] of an edge server
 * @param {number} [o.shieldTimeoutMs] of a shield: shorter, or the edge gives up just before the shield can answer with its stale copy
 * @param {object|null} [o.functions] edge compute (edge tier only)
 * @param {object|null} [o.hotKeys] PoP hot-key spreading
 * @param {Record<string, string>} [o.upstreamHeaders] origin auth
 * @param {readonly object[]} [o.regions]
 * @param {'hash'|'random'} [o.routing] how a PoP picks a server
 * @param {() => number} [o.rand]
 * @param {readonly string[]} [o.forwardHeaders]
 */
export function buildCdn({
  timers, origin, shield = 'regional', collapsing = true, honourSie = true, serversPerPop = 4,
  edgeServerBytes = 256e6, shieldBytes = 4e9, upstreamTimeoutMs = 3_000, shieldTimeoutMs = 0.6 * upstreamTimeoutMs, functions = null, hotKeys = null,
  upstreamHeaders = {}, regions = REGIONS, routing = 'hash', rand = Math.random, forwardHeaders,
}) {
  const shields = new Map();
  const pops = [];
  const toOrigin = (ms) => link(timers, (req) => origin.handle(req), ms);
  for (const region of regions) {
    let sh = null;
    if (shield === 'single' && shields.size > 0) sh = shields.values().next().value;
    else if (shield === 'regional' || shield === 'single') {
      sh = new EdgeCache({
        name: shield === 'single' ? 'shield-origin' : `shield-${region.name}`, tier: 'shield', pop: shield === 'single' ? 'shield-origin' : `shield-${region.name}`, timers, maxBytes: shieldBytes,
        maxObjectBytes: shieldBytes / 8, collapsing, honourSie, upstreamTimeoutMs: shieldTimeoutMs, upstreamHeaders,
        upstream: toOrigin(region.shieldToOriginMs),
      });
      shields.set(shield === 'single' ? 'origin' : region.name, sh);
    }
    for (const p of region.pops) {
      // With one origin shield, PoPs of other regions reach it across the ocean.
      const shieldRtt = shield === 'single' && region !== regions[0] ? p.shieldMs + region.shieldToOriginMs : p.shieldMs;
      const viaShield = sh ? link(timers, (req) => sh.handle(req), shieldRtt) : null;
      const direct = toOrigin(p.shieldMs + region.shieldToOriginMs);
      const pop = new Pop({
        id: p.id, region: region.name, timers, servers: serversPerPop, hotKeys, routing, rand,
        makeServer: (id) => new EdgeCache({
          name: id, tier: 'edge', pop: p.id, timers, maxBytes: edgeServerBytes, maxObjectBytes: edgeServerBytes / 16,
          collapsing, honourSie, upstreamTimeoutMs, upstreamHeaders, functions, ...(forwardHeaders ? { forwardHeaders } : {}),
          upstream: viaShield ?? direct, fallbackUpstream: viaShield ? direct : null,
        }),
      });
      Object.assign(pop, { clientMs: p.clientMs, country: region.country });
      pops.push(pop);
    }
  }
  const popsById = new Map(pops.map((p) => [p.id, p]));
  return {
    pops, popsById, shields, regions,
    /** Every cache node: edge servers and shields. */
    nodes: () => [...pops.flatMap((p) => [...p.servers.values()]), ...shields.values()],
    /**
     * One client request through its PoP (the client's link included).
     * @param {string} popId @param {object} req
     */
    request(popId, req) {
      const pop = popsById.get(popId);
      req.headers['x-client-country'] ??= pop.country;
      return link(timers, (r) => pop.handle(r), pop.clientMs, CLIENT_BYTES_PER_MS)(req);
    },
  };
}
