/**
 * What the README says in words about the examples, as checks on the numbers. A changed number may be fine; a claim
 * that has become false is not.
 * @module claims
 *
 * @author Animesh Kumar Dubey
 */

const by = (rows, key, value) => rows.find((r) => r[key] === value);
const model = (g, name) => by(g.models, 'name', name);
const run = (g, name) => by(g.runs, 'name', name);
const phase = (r, name) => by(r.phases, 'phase', name);
const rule = (g, name) => by(g.rules, 'rule', name);
const way = (list, name) => by(list, 'way', name);

/** Golden file -> [claim, check][]. */
export const CLAIMS = Object.freeze({
  one_request: [
    ['nothing in this example asked the map store', (g) => g.storeCalls === 0],
    ['only a signed login decides who the customer is', (g) => g.rows.filter((r) => r.who === 'bolt' && r.status < 300).every((r) => !/Omar|Noor/.test(r.answer))],
    ['without row level security the forgotten filter shows other customers', (g) => g.withoutRowSecurity.includes('Omar')],
  ],
  three_models: [
    ['one server each costs more than ten times as much as the mix', (g) => model(g, 'one server each').monthly > 10 * model(g, 'mixed').monthly],
    ['the mix costs less than 10% more than all shared', (g) => model(g, 'mixed').monthly < 1.1 * model(g, 'all shared').monthly],
    ['up to a line of 40% nobody is one doubling away from trouble, above it some are', (g) => g.line.every((l) => (l.oneDoublingAway > 0) === l.linePct > 40)],
  ],
  packing: [
    ['matching the free room needs no more servers than the lower bound', (g) => rule(g, 'match the free room')['sorted by size'] === g.lowerBound],
    ['big ones first is worse here than first come, first served', (g) => rule(g, 'first fit, big ones first')['as they came'] > rule(g, 'first fit')['as they came']],
    ['a plan that looks at CPU only puts servers above 100% in another resource', (g) => g.onlyCpu.over100PctInAnother > 0],
    ['no rule beats the optimum', (g) => g.small.rules.every((r) => r.serversInAll >= g.small.optimumInAll)],
  ],
  sizing: [
    ['the average overloads servers, the other three do not', (g) => [...g.sameZone, ...g.threeZones].every((r) => (r.hoursOver > 0) === (r.way === 'average'))],
    ['profiles save servers when the busy hours differ', (g) => way(g.threeZones, 'profile, hour by hour').servers < way(g.threeZones, '95th percentile').servers],
    ['and none when they are the same', (g) => way(g.sameZone, 'profile, hour by hour').servers === way(g.sameZone, '95th percentile').servers],
  ],
  noisy_neighbour: [
    ['a fair queue keeps the quiet ones below half a second', (g) => run(g, 'fair queue').quiet.p99 < 500 && run(g, 'fair queue and cap').quiet.p99 < 500],
    ['without protection they wait for more than a minute', (g) => run(g, 'no protection').quiet.p99 > 60_000],
    ['no way refuses a quiet one', (g) => g.runs.every((r) => r.quiet.refused === 0)],
    ['a cap alone leaves workers idle', (g) => run(g, 'cap per customer').busyPct < run(g, 'fair queue and cap').busyPct],
  ],
  moving: [
    ['nothing is lost, doubled or refused, whenever the mover dies', (g) => g.crashes.groups.every((c) => c.lost + c.doubled + c.refused + c.owners === 0)],
    ['nothing is lost, doubled or refused in the move', (g) => g.move.lost + g.move.doubled + g.move.refused + g.move.owners === 0],
    ['at every step at most one server accepts writes', (g) => g.move.steps.every((s) => ['s1', 's3', 'nobody'].includes(s.accepts))],
    ['one threshold opens and closes a server every day', (g) => g.when[0].opened >= 14 && g.when[0].closed >= 14],
    ['with a gap, a second look and a day of rest nobody moves', (g) => g.when[2].moves === 0],
  ],
  repacking: [
    ['a few good moves end with as many servers as a new plan', (g) => g.runs.every((r) => r.steps.at(-1).servers === r.fromScratch.servers)],
    ['and copy less than a third', (g) => g.runs.every((r) => r.steps.at(-1).gbInAll * 3 < r.fromScratch.gb)],
  ],
  too_big: [
    ['with one place no total is ever wrong, with several some are', (g) => g.cuts.every((c) => (c.totalsWrong > 0) === c.parts > 1)],
    ['eight parts can do no more than four', (g) => by(g.cuts, 'parts', 8).timesTheWork === by(g.cuts, 'parts', 4).timesTheWork],
  ],
  spare_room: [
    ['spreading the copies needs far fewer servers than partners', (g) => way(g.ways, 'spread over all servers').servers * 1.5 < way(g.ways, 'one partner per server').servers],
    ['with room kept free nobody is left without a place', (g) => g.ways.every((w) => (w.homeless > 0) === (w.way === 'no copies'))],
  ],
  day: [
    ['with the planner no shared server is ever above 100%', (g) => g.runs.filter((r) => r.planner && r.name !== 'one server each').every((r) => r.overloadedServerHours === 0)],
    ['one server each feels growth first', (g) => g.runs.filter((r) => r.name === 'one server each').every((r) => r.overloadedServerHours > 0)],
  ],
  night: [
    ['without protection the neighbours fail as well', (g) => phase(run(g, 'all shared, no protection'), 'flooded').small.failedPct > 90],
    ['with a limit and a fair queue no neighbour is ever refused', (g) => g.runs.slice(1).every((r) => r.phases.every((p) => p.small.failedPct === 0))],
    ['without an own server the one that grew stays limited', (g) => phase(run(g, 'all shared, limit and fair queue'), 'limited').big.failedPct > 50],
    ['after the move it is served completely', (g) => g.runs.slice(2).every((r) => phase(r, 'after').big.failedPct === 0)],
  ],
});
