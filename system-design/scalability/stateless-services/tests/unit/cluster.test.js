/**
 * The balancer and the fleet: round robin, sticky sessions, health-check
 * windows, the three ways to shut down, scaling and rolling deploys.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { STATEFUL, STATELESS } from '../../src/app.js';
import { world } from '../helpers.js';

const fleet = (o = {}, options = STATELESS) => world(options, { cluster: { hcIntervalMs: 1000, hcOffsetMs: 500, unhealthyThreshold: 2, preStopMs: 3000, bootMs: 2000, ...o } });

/** Steady traffic: one GET every `everyMs`; counts outcomes. */
function traffic(w, everyMs, untilMs) {
  const st = { ok: 0, refused: 0, cut: 0, by: {} };
  const t0 = w.clock.now();
  let i = 0;
  const send = () => {
    w.cluster.submit({ method: 'GET', path: `/products/sku-${i % 50}`, ip: `10.0.${(i >> 8) & 255}.${i++ & 255}` }, (out) => {
      if (out.status === 200) {
        st.ok++;
        st.by[out.instance] = (st.by[out.instance] ?? 0) + 1;
      } else if (out.lbError === 'refused') st.refused++;
      else if (out.lbError === 'cut') st.cut++;
    });
    if (w.clock.now() - t0 < untilMs) w.clock.after(everyMs, send);
  };
  w.clock.after(0, send);
  return st;
}

describe('Cluster', () => {
  it('round robin spreads requests evenly', () => {
    const w = fleet();
    const st = traffic(w, 10, 4000);
    w.clock.run(w.clock.now() + 5000);
    w.cluster.close();
    const counts = Object.values(st.by);
    assert.equal(counts.length, 4);
    assert.ok(Math.max(...counts) - Math.min(...counts) <= 1, JSON.stringify(st.by));
  });

  it('sticky: the balancer cookie pins a client until its instance leaves', () => {
    const w = world(STATEFUL, { cluster: { balancer: 'sticky' } });
    const login = w.call({ method: 'POST', path: '/login', body: { user: 'ann' } });
    for (let i = 0; i < 5; i++) {
      const r = w.call({ method: 'GET', path: '/whoami', session: login.session, lb: login.lb });
      assert.equal(r.status, 200);
      assert.equal(r.instance, login.lb);
    }
  });

  it('hard kill: refused until two failed checks take it out; in-flight work is cut', () => {
    const w = fleet({ cpu: () => 25 }); // longer than the 20 ms between two requests: one is always in flight
    const st = traffic(w, 5, 6000);
    w.clock.after(2000, () => w.cluster.remove('i-1', 'hard'));
    w.clock.run(w.clock.now() + 8000);
    w.cluster.close();
    assert.ok(st.refused > 50, `${st.refused}`);
    assert.ok(st.cut >= 1, `${st.cut}`);
    assert.equal(st.cut, w.cluster.stats.killedInFlight);
    assert.equal(w.cluster.rotation.includes('i-1'), false);
  });

  it('graceful: readiness first, serve through the pre-stop, nothing refused or cut', () => {
    const w = fleet();
    const st = traffic(w, 5, 8000);
    w.clock.after(2000, () => w.cluster.remove('i-1', 'graceful'));
    w.clock.run(w.clock.now() + 10_000);
    w.cluster.close();
    assert.equal(st.refused, 0);
    assert.equal(st.cut, 0);
    const ev = w.cluster.events.filter((e) => e.id === 'i-1').map((e) => e.event);
    assert.deepEqual(ev, ['stop-graceful', 'stopped']);
  });

  it('close-first: the listener closes before the balancer knows, so requests are refused', () => {
    const w = fleet();
    const st = traffic(w, 5, 6000);
    w.clock.after(2000, () => w.cluster.remove('i-1', 'close-first'));
    w.clock.run(w.clock.now() + 8000);
    w.cluster.close();
    assert.ok(st.refused > 50);
    assert.equal(st.cut, 0);
  });

  it('scaleTo boots and drains; rollingDeploy replaces every instance', () => {
    const w = fleet();
    w.cluster.scaleTo(6);
    w.clock.run(w.clock.now() + 5000);
    assert.equal(w.cluster.rotation.length, 6);
    w.cluster.scaleTo(2);
    w.clock.run(w.clock.now() + 10_000);
    assert.equal(w.cluster.rotation.length, 2);
    let done = false;
    w.cluster.rollingDeploy({ onDone: () => { done = true; } });
    w.clock.run(w.clock.now() + 60_000);
    w.cluster.close();
    assert.equal(done, true);
    assert.deepEqual(w.cluster.rotation.sort(), ['i-7', 'i-8']);
  });

  it('two checkouts at once (a double click) end in one order', () => {
    const orders = [];
    const w = world(STATELESS, { shared: { paymentMs: 80, onOrder: (o) => orders.push(o) } });
    const session = w.call({ method: 'POST', path: '/login', body: { user: 'ann' } }).session;
    w.call({ method: 'POST', path: '/cart/items', body: { sku: 'sku-1' }, session });
    const answers = [];
    for (let i = 0; i < 2; i++) w.cluster.submit({ method: 'POST', path: '/checkout', session, ip: '198.51.100.7' }, (out) => answers.push(out));
    w.clock.run(w.clock.now() + 200);
    assert.deepEqual(answers.map((a) => a.body), [{ ordered: ['sku-1'], order: orders[0].id }, { ordered: ['sku-1'], order: orders[0].id }]);
    assert.equal(orders.length, 1);
  });

  it('a stateful instance that stops takes its sessions with it', () => {
    const w = world(STATEFUL);
    const s = w.call({ method: 'POST', path: '/login', body: { user: 'ann' } });
    w.cluster.remove(s.instance, 'hard');
    assert.equal(w.cluster.stats.lost.sessions, 1);
  });
});
