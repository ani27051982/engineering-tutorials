/**
 * The tables of the worked examples and of the load test, as Markdown. The examples print them, the README holds the
 * same text, and a regression test builds them again from the golden files.
 * @module tables
 *
 * @author Animesh Kumar Dubey
 */

/** Numbers with thousands separators, everything else as it is. */
export function show(value) {
  return typeof value === 'number' ? value.toLocaleString('en-US', { maximumFractionDigits: 2 }) : String(value);
}

const pct = (n) => `${show(n)}%`;
const ms = (n) => `${show(n)} ms`;
const money = (n) => `$${show(n)}`;

/** @param {object[]} rows @param {[string, (row: object) => any][]} columns @returns {string} */
export function table(rows, columns) {
  const line = (cells) => `| ${cells.join(' | ')} |`;
  return [line(columns.map(([title]) => title)), `|${'---|'.repeat(columns.length)}`, ...rows.map((r) => line(columns.map(([, read]) => show(read(r)))))].join('\n');
}

const code = (text) => (text === '' ? '' : `\`${text}\``);
const flat = (steps) => steps.at(-1) ?? { moves: 0, gb: 0, movesInAll: 0, gbInAll: 0 };

/** Name of a table -> [golden file, how to build it]. The names are used by the test and nowhere else. */
export const TABLES = Object.freeze({
  requests: ['one_request', (g) => table(g.rows, [
    ['Who', (r) => r.who], ['Sends', (r) => r.what], ['Status', (r) => r.status], ['Answer', (r) => (r.answer.includes(' ') && !r.answer.startsWith('{') ? r.answer : code(r.answer))], ['The router asked', (r) => r.sentTo || 'nobody'],
  ])],
  models: ['three_models', (g) => table(g.models, [
    ['Model', (r) => r.name], ['Servers', (r) => r.servers], ['Money a month', (r) => money(r.monthly)], ['Per customer', (r) => money(r.perTenant)], ['CPU in use, mean', (r) => pct(r.usePct)],
    ['Customers hit when a server dies: worst, mean', (r) => `${show(r.hitWorst)}, ${show(r.hitMean)}`], ['The smallest customer costs', (r) => money(r.smallest)], ['The largest', (r) => money(r.largest)],
  ])],
  line: ['three_models', (g) => table(g.line, [
    ['Own server from', (r) => pct(r.linePct)], ['Own servers', (r) => r.own], ['Shared servers', (r) => r.shared], ['Money a month', (r) => money(r.monthly)], ['Customers one doubling away from trouble', (r) => r.oneDoublingAway],
  ])],
  rules: ['packing', (g) => table(g.rules, [
    ['Rule', (r) => r.rule], ['1,000 customers, as they came', (r) => r['as they came']], ['the same, sorted by size', (r) => r['sorted by size']],
    ['One case of 12', (r) => g.small.shown.rules.find((x) => x.rule === r.rule).servers],
    ['100 cases of 12: servers in all', (r) => g.small.rules.find((x) => x.rule === r.rule).serversInAll], ['Found the optimum', (r) => `${g.small.rules.find((x) => x.rule === r.rule).foundTheOptimum} times`],
  ])],
  blind: ['packing', (g) => table([{ name: 'the worst server of a plan that looks at CPU only', ...g.onlyCpu.worst }, { name: `${g.fullOnConnections.customers} customers with many connections`, ...g.fullOnConnections }], [
    ['Server', (r) => r.name], ['CPU', (r) => pct(r.cpu)], ['Memory', (r) => pct(r.memory)], ['Disk', (r) => pct(r.disk)], ['Connections', (r) => pct(r.connections)],
  ])],
  sizing: ['sizing', (g) => table(g.sameZone, [
    ['Planned with', (r) => r.way], ...[['one time zone', 'sameZone'], ['three time zones', 'threeZones']].flatMap(([name, key]) => {
      const of = (r) => g[key].find((x) => x.way === r.way);
      return [[`Servers, ${name}`, (r) => of(r).servers], ['Hours above 100%', (r) => of(r).hoursOver], ['Fullest hour', (r) => pct(of(r).worstPct)]];
    }),
  ])],
  noisy: ['noisy_neighbour', (g) => table(g.runs, [
    ['The server has', (r) => r.name], ['Quiet: p50', (r) => ms(r.quiet.p50)], ['p99', (r) => ms(r.quiet.p99)], ['refused', (r) => pct(r.quiet.refusedPct)],
    ['Noisy: p50', (r) => ms(r.noisy.p50)], ['p99', (r) => ms(r.noisy.p99)], ['refused', (r) => pct(r.noisy.refusedPct)], ['Workers busy', (r) => pct(r.busyPct)],
  ])],
  when: ['moving', (g) => table(g.when, [
    ['Rule', (r) => r.rule], ['Servers opened', (r) => r.opened], ['closed', (r) => r.closed], ['Moves in two weeks', (r) => r.moves], ['GB', (r) => r.gb], ['Moves of one customer, at most', (r) => r.oneCustomerAtMost],
  ])],
  whom: ['moving', (g) => table(g.whom, [
    ['The big one has', (r) => `${r.bigGb} GB`], ['Move the big one: GB, moves, cost', (r) => `${r.options[0].gb}, ${r.options[0].moves}, ${r.options[0].cost}`],
    ['Move four small ones', (r) => `${r.options[1].gb}, ${r.options[1].moves}, ${r.options[1].cost}`], ['The planner moves', (r) => r.planner.map((p) => p.replace(' to s2', '')).join(', ')],
  ])],
  move: ['moving', (g) => table(g.move.steps, [
    ['Time', (r) => ms(r.ms)], ['Step', (r) => r.what], ['The map says', (r) => r.map], ['Rows on s1', (r) => r.rowsOld], ['Rows on s3', (r) => r.rowsNew], ['Accepts writes', (r) => r.accepts], ['Acknowledged since the start', (r) => r.acknowledged],
  ])],
  crashes: ['moving', (g) => table(g.crashes.groups, [
    ['The journal says', (r) => r.journal], ['The mover died after', (r) => r.after.replaceAll('journal: ', 'writing ')], ['Runs', (r) => r.deaths], ['The next mover', (r) => (r.journal === 'finished' ? 'has nothing to do' : r.ends === 'done' ? 'finishes it' : 'calls it off')],
    ['Customer lives on', (r) => r.livesOn], ['Slowest request', (r) => ms(r.slowest)], ['Refused', (r) => r.refused], ['Lost', (r) => r.lost], ['Doubled', (r) => r.doubled],
  ])],
  repack: ['repacking', (g) => table(g.runs, [
    ['Customers who left', (r) => pct(r.leftPct)], ['Servers, fullest resource: min, mean, max', (r) => `${r.servers}: ${r.bookedPct.min}%, ${r.bookedPct.mean}%, ${r.bookedPct.max}%`],
    ['New plan for all: servers', (r) => r.fromScratch.servers], ['moves', (r) => r.fromScratch.moves], ['GB', (r) => r.fromScratch.gb], ['GB per server saved', (r) => Math.round(r.fromScratch.gb / (r.servers - r.fromScratch.servers))],
    ['One by one: servers', (r) => flat(r.steps).servers], ['moves', (r) => flat(r.steps).movesInAll], ['GB', (r) => flat(r.steps).gbInAll], ['GB per server saved', (r) => Math.round(flat(r.steps).gbInAll / r.steps.length)],
  ])],
  closing: ['repacking', (g) => table(g.runs.at(-1).steps, [
    ['Closed', (r) => r.closed], ['Moves', (r) => r.moves], ['GB', (r) => r.gb], ['Servers left', (r) => r.servers], ['GB in all', (r) => r.gbInAll],
  ])],
  cuts: ['too_big', (g) => table(g.cuts, [
    ['Parts', (r) => r.parts], ['Largest part', (r) => pct(r.largestPartPct)], ['Can do', (r) => `${show(r.timesTheWork)}x`], ['One invoice: p50, p99', (r) => `${ms(r.one.p50)}, ${ms(r.one.p99)}`], ['One total: calls', (r) => r.total.calls],
    ['p50, p95, p99', (r) => `${ms(r.total.p50)}, ${ms(r.total.p95)}, ${ms(r.total.p99)}`], ['Move to a branch on another server', (r) => (r.otherBranchMove === 201 ? 'one commit' : `409 ${code(r.otherBranchMove)}`)],
    ['Wrong totals while 100 invoices change branch', (r) => `${r.totalsWrong} of ${r.totalsRead}`],
  ])],
  copies: ['too_big', (g) => table([1, 2, 4, 8], [
    ['Read copies', (n) => n], ...[5, 30].map((w) => [`Can do, with ${w}% writes`, (n) => `${show(g.copies.find((c) => c.copies === n && c.writesPct === w).timesTheWork)}x`]),
  ])],
  spare: ['spare_room', (g) => table(g.ways, [
    ['Room for copies', (r) => r.way], ['Servers', (r) => r.servers], ['Money a month', (r) => money(r.monthly)], ['Booked, mean', (r) => pct(r.bookedPct)], ['Customers without a place after one death', (r) => r.homeless], ['CPU of the fullest survivor', (r) => pct(r.fullestSurvivorPct)],
  ])],
  survivors: ['spare_room', (g) => table(g.after, [
    ['Servers, filled to 70%', (r) => r.servers], ['Load of the others after one death', (r) => pct(r.loadPct)], ['p50', (r) => ms(r.p50)], ['p99', (r) => ms(r.p99)], ['Failed', (r) => pct(r.failedPct)],
  ])],
  day: ['day', (g) => table(g.runs, [
    ['Model', (r) => r.name], ['Planner', (r) => (r.planner ? 'on' : 'off')], ['Servers, morning and night', (r) => `${show(r.serversAtStart)}, ${show(r.serversAtEnd)}`], ['Money a month', (r) => money(r.monthly)],
    ...['small', 'medium', 'large'].map((s) => [`${s[0].toUpperCase()}${s.slice(1)}: p50, p95, p99`, (r) => `${show(r[s].p50)}, ${show(r[s].p95)}, ${show(r[s].p99)} ms`]),
    ['Failed, large', (r) => pct(r.large.failedPct)], ['Fullest server-hour', (r) => pct(r.busiestPct)], ['Moves', (r) => r.moves], ['GB', (r) => r.gbMoved],
  ])],
  night: ['night', (g) => table(g.runs.flatMap((r) => r.phases.map((p, i) => ({ ...p, run: i === 0 ? r.name : '' }))), [
    ['Model', (r) => r.run], ['Phase', (r) => r.phase], ['Small: p50, p99', (r) => `${ms(r.small.p50)}, ${ms(r.small.p99)}`], ['failed', (r) => pct(r.small.failedPct)],
    ['The one that grew: p50, p99', (r) => `${ms(r.big.p50)}, ${ms(r.big.p99)}`], ['failed', (r) => pct(r.big.failedPct)],
  ])],
  timeline: ['night', (g) => table(g.runs.find((r) => r.name.startsWith('the same')).events, [['Minute', (r) => r.minute], ['What happens', (r) => r.event]])],
  capacity: ['capacity', (g) => table([
    ['Customers', (p) => p.customers], ['Requests/s at the peak', (p) => p.peakRequestsPerSecond], ['Gateways', (p) => p.gateways], ['Shared servers, own servers', (p) => `${show(p.sharedServers)}, ${show(p.ownServers)}`], ['Money a month, mixed', (p) => money(p.monthly)],
    ['Money a month, one server each', (p) => money(p.oneEachMonthly)], ['Router map, MB', (p) => p.mapMb], ['The map to all gateways every 10 s, Mbit/s', (p) => p.mapMbitPerSecond], ['GB moved a day', (p) => p.movedGbPerDay], ['Hours of copying a day', (p) => p.copyHoursPerDay],
    ['Connections per server from the gateways', (p) => p.connectionsPerServer], ['Tables per server with a schema each', (p) => p.tablesPerServerWithSchemas], ['The same in all', (p) => p.tablesInAllWithSchemas],
  ], [['', ([name]) => name], ...g.plans.map((p) => [`${p.factor}x`, ([, read]) => read(p)])])],
});

/** @param {string} name @param {object} golden the content of its golden file */
export const build = (name, golden) => TABLES[name][1](golden);
