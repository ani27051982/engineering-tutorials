/**
 * The capacity plan: the measured numbers of the thousand customers, for ten and a hundred times as many. Arithmetic,
 * with its assumptions in the open.
 * @module sim/capacity
 *
 * @author Animesh Kumar Dubey
 */

import { routerCopy } from '../placement-map.js';
import { monthly } from '../resources.js';
import { mapOf } from './fleet.js';
import { place } from './models.js';

/** What is assumed. Change it and run the examples again. */
export const ASSUMED = Object.freeze({
  requestsPerCustomerAndDay: 22_464, // 26 cores for 1,000 customers, 100 ms per request
  gatewayRequestsPerSecond: 2000, peakFactor: 2.5,
  tables: 20, // of the product, per schema
  poolPerGateway: 10, // connections from one gateway to one server
  moveGbPerCustomerAndDay: 0.134, // the simulated day: 134 GB for 1,000 customers
  copyMbPerSecond: 200,
});

/** @param {import('./tenants.js').Tenant[]} tenants */
export function capacityPlan(tenants) {
  const servers = place(tenants, 0.3);
  const shared = servers.filter((s) => s.kind === 'shared');
  const mapBytes = JSON.stringify(routerCopy(mapOf(servers))).length;
  const a = ASSUMED;
  const plans = [1, 10, 100].map((factor) => {
    const customers = tenants.length * factor;
    const peak = (customers * a.requestsPerCustomerAndDay * a.peakFactor) / 86_400;
    const gateways = Math.max(2, Math.ceil(peak / a.gatewayRequestsPerSecond));
    const gbPerDay = customers * a.moveGbPerCustomerAndDay;
    const nShared = shared.length * factor;
    return {
      factor, customers, peakRequestsPerSecond: Math.round(peak), gateways, sharedServers: nShared, ownServers: (servers.length - shared.length) * factor,
      monthly: servers.reduce((sum, s) => sum + monthly(s.size), 0) * factor, oneEachMonthly: place(tenants, 0).reduce((sum, s) => sum + monthly(s.size), 0) * factor,
      mapMb: Math.round((mapBytes * factor) / 1e4) / 100, mapMbitPerSecond: Math.round((mapBytes * factor * 8 * gateways) / 1e5 / 10) / 10, // the whole map, every 10 s
      movedGbPerDay: Math.round(gbPerDay), copyHoursPerDay: Math.round((gbPerDay * 1000) / a.copyMbPerSecond / 360) / 10,
      connectionsPerServer: gateways * a.poolPerGateway, tablesPerServerWithSchemas: Math.round((customers / nShared) * a.tables), tablesInAllWithSchemas: customers * a.tables,
    };
  });
  return { assumed: a, mapBytesPerCustomer: Math.round(mapBytes / tenants.length), plans };
}
