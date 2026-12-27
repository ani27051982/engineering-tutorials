/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { MoverDied } from '../../src/mover.js';
import { CLEAN, Judge, refused, world } from '../helpers.js';

/** acme with some invoices on s1, a judge who knows them, and a hook that can be set later. */
async function scene({ rows = 30, ...options } = {}) {
  const hook = { after: () => {} };
  const w = await world({ mover: { pageSize: 10, fewLeft: 3, after: (step) => hook.after(step) }, store: { leaseMs: 1000 }, ...options });
  const judge = new Judge();
  w.platform.signUp('acme', { server: 's1', copy: 's2' });
  await w.go(() => w.gateway.router.refresh());
  let n = 0;
  const write = async (branch = ['berlin', 'rome'][n % 2]) => {
    const invoice = { branch, customer: `c${++n}`, cents: n };
    judge.sent('acme', invoice);
    const a = await w.ask('acme', 'POST', '/invoices', { body: invoice, key: `k${n}` });
    if (a.status === 201) judge.acknowledged('acme', invoice.customer);
    return a;
  };
  const need = w.platform.store.map.units.acme.need;
  await w.go(async () => {
    // Below the limit of the plan, which would refuse more at once.
    for (let i = 0; i < rows; i++) {
      await write();
      await w.timers.sleep(100);
    }
  });
  const proposal = (o = {}) => ({ start: [], unit: 'acme', targets: [{ unit: 'acme', server: 's3', copy: 's2', need, gb: 1 }], branches: null, reason: 'test', ...o });
  const open = (p = proposal()) => w.platform.store.openMove(p, w.platform.store.map.version).id;
  const states = () => ['s1', 's2', 's3'].map((id) => w.platform.servers.get(id).db.stateOf('acme')).join(' ');
  return { ...w, hook, judge, write, proposal, open, states, need, store: w.platform.store, mover: w.platform.mover };
}

describe('a move', () => {
  it('brings rows, numbers and keys, and leaves an address', async () => {
    const s = await scene();
    assert.equal((await s.go(() => s.platform.carryOut(s.proposal()))).outcome, 'done');
    assert.deepEqual([s.states(), s.platform.servers.get('s1').db.rows, s.platform.servers.get('s3').db.rows], ['left absent open', 0, 30]);
    assert.equal((await s.go(() => s.write('rome'))).body.id, 'rome-16');
    const again = await s.go(() => s.ask('acme', 'POST', '/invoices', { body: { branch: 'berlin', customer: 'c1', cents: 1 }, key: 'k1' }));
    assert.deepEqual([again.status, again.body.id], [200, 'berlin-1'], 'a repeat after the move is still a repeat');
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('there and back again, at a later epoch', async () => {
    const s = await scene();
    const router = s.gateway.router;
    await s.go(() => s.platform.carryOut(s.proposal()));
    await s.go(() => s.platform.carryOut(s.proposal({ targets: [{ unit: 'acme', server: 's1', copy: 's2', need: s.need, gb: 1 }] })));
    assert.deepEqual([s.states(), s.store.map.units.acme.epoch, router.map.units.acme.epoch], ['open absent left', 3, 1]);
    assert.equal((await s.go(() => s.write())).status, 201, 'the router still believes in epoch 1');
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('writes that come in during the copy are followed', async () => {
    const s = await scene({ rows: 25 });
    let left = 12;
    s.hook.after = async (step) => {
      if (step === 'page' && left-- > 0) assert.equal((await s.write()).status, 201);
    };
    assert.equal((await s.go(() => s.platform.carryOut(s.proposal()))).outcome, 'done');
    assert.equal(s.platform.servers.get('s3').db.rows, 30);
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('a customer who writes faster than we copy is not moved now', async () => {
    const plans = { starter: { shared: { rate: 1e6, burst: 1e6 }, own: { rate: 1e6, burst: 1e6 } } };
    const s = await scene({ rows: 5, gateway: { plans }, mover: undefined });
    Object.assign(s.mover, { patience: 3, pageSize: 2, fewLeft: 0, after: async (step) => {
      if (step === 'page' || step === 'changes') await Promise.all([1, 2, 3].map(() => s.write()));
    } });
    assert.equal((await s.go(() => s.platform.carryOut(s.proposal()))).outcome, 'called_off');
    assert.match(s.store.moves.get(1).why, /faster/);
    assert.equal(s.states(), 'open absent absent');
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('a copy that is not the same is not used', async () => {
    const s = await scene();
    const { db } = s.platform.servers.get('s3');
    const imported = db.import.bind(db);
    db.import = (a) => imported({ ...a, changes: a.changes.filter((c) => c.row?.id !== 'rome-3') }); // one row gets lost on the way
    assert.equal((await s.go(() => s.platform.carryOut(s.proposal()))).outcome, 'called_off');
    assert.match(s.store.moves.get(1).why, /not the same/);
    assert.equal(s.states(), 'open absent absent');
  });

  it('a copy that takes longer than the lease stays with its mover, and a store that is away for a moment does not end it', async () => {
    const s = await scene({ rows: 25, mover: undefined });
    let pages = 0;
    Object.assign(s.mover, { pageSize: 5, after: async (step) => {
      if (step === 'page') {
        s.store.down = ++pages === 3;
        await s.timers.sleep(900); // the lease is one second, and 25 rows with 25 keys are ten pages
      }
    } });
    const outcomes = await s.go(async () => {
      const move = s.platform.carryOut(s.proposal());
      await s.timers.sleep(4000);
      const [sweep] = await s.platform.sweep();
      return [sweep, (await move).outcome];
    });
    assert.match(outcomes[0], /another mover works/);
    assert.deepEqual([outcomes[1], pages, s.store.moves.get(1).term], ['done', 10, 1]);
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('a split gives every part its branches, with their keys', async () => {
    const s = await scene();
    const start = ['a', 'b'].map((zone, i) => ({ server: `n${i}`, zone, kind: 'own', size: 'S' }));
    const targets = [0, 1].map((i) => ({ unit: `acme/${i + 1}`, server: `n${i}`, copy: null, need: s.need, gb: 1 }));
    assert.equal((await s.go(() => s.platform.carryOut(s.proposal({ start, targets, branches: { berlin: 0, rome: 1 } })))).outcome, 'done');
    const rows = ['s5', 's6'].map((id) => [...s.platform.servers.get(id).db.invoices.values()].flatMap((t) => [...t.values()]).map((r) => r.branch));
    assert.deepEqual(rows.map((r) => [r.length, new Set(r).size]), [[15, 1], [15, 1]]);
    assert.equal((await s.go(() => s.ask('acme', 'POST', '/invoices', { body: { branch: 'rome', customer: 'c2', cents: 2 }, key: 'k2' }))).status, 200);
    assert.deepEqual((await s.go(() => s.ask('acme', 'GET', '/totals'))).body, { invoices: 30, cents: 465 });
    assert.equal((await s.go(() => s.write('oslo'))).status, 201, 'a branch that opened after the split');
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });
});

describe('when something fails', () => {
  it('the target dies: the customer stays, and what is left there is cleared later', async () => {
    for (const at of ['stage', 'import', 'journal: switching', 'fence']) {
      const s = await scene();
      s.hook.after = (step) => {
        if (step === at) s.platform.servers.get('s3').crash();
      };
      assert.equal((await s.go(() => s.platform.carryOut(s.proposal()))).outcome, 'called_off', at);
      s.hook.after = () => {};
      assert.equal((await s.go(() => s.write())).status, 201);
      s.platform.servers.get('s3').restart();
      assert.deepEqual(await s.go(() => s.platform.sweep()), ['s3: cleared acme']);
      assert.equal(s.states(), 'open absent absent');
      assert.equal((await s.go(() => s.platform.carryOut(s.proposal()))).outcome, 'done', 'and the next attempt works');
      assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
    }
  });

  it('the source dies after the switch: the new place serves, the old one is told later', async () => {
    const s = await scene();
    s.hook.after = (step) => {
      if (step === 'open') s.platform.servers.get('s1').crash();
    };
    assert.equal((await s.go(() => s.platform.carryOut(s.proposal()))).outcome, 'done');
    assert.equal((await s.go(() => s.write())).status, 201);
    s.platform.servers.get('s1').restart();
    assert.equal(s.states(), 'fenced absent open');
    await s.go(() => s.platform.sweep());
    assert.equal(s.states(), 'absent absent open');
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('the source dies before it: nobody goes back to it before it can be opened', async () => {
    const s = await scene();
    s.hook.after = (step) => {
      if (step === 'fence') s.platform.servers.get('s1').crash();
    };
    await s.go(() => s.platform.carryOut(s.proposal()).catch((e) => assert.match(e.message, /does not take connections/)));
    assert.equal(s.store.unfinished()[0].state, 'calling_off');
    s.hook.after = () => {};
    assert.match((await s.go(() => s.platform.sweep()))[0], /another mover/, 'the lease has to end first');
    s.platform.servers.get('s1').restart();
    await s.go(() => s.timers.sleep(1000));
    assert.deepEqual(await s.go(() => s.platform.sweep()), ['move 1: called_off']);
    assert.equal(s.states(), 'open absent absent');
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('the map store is away at the switch: the customer waits until it is back', async () => {
    const s = await scene();
    s.hook.after = (step) => {
      if (step === 'digest') s.store.down = true;
    };
    await s.go(() => s.platform.carryOut(s.proposal()).catch((e) => assert.equal(e.code, 'store_down')));
    assert.equal(s.states(), 'fenced absent staged');
    s.hook.after = () => {};
    s.store.down = false;
    await s.go(() => s.timers.sleep(1000));
    await s.go(() => s.platform.sweep());
    assert.equal(s.states(), 'open absent absent');
    assert.deepEqual(s.judge.verdict(s.platform), CLEAN);
  });

  it('a mover that wakes up after somebody else has taken over does no harm, wherever it slept', async () => {
    for (const at of ['stage', 'follow', 'import', 'changes', 'journal: switching', 'fence', 'digest', 'switch', 'open']) {
      const s = await scene();
      let slept = false;
      s.hook.after = async (step) => {
        if (step !== at || slept) return;
        slept = true;
        await s.timers.sleep(5000);
      };
      const outcomes = await s.go(async () => {
        const sleeper = s.platform.carryOut(s.proposal()).then((r) => r.outcome, (e) => e.code);
        await s.timers.sleep(2000);
        const other = await s.platform.sweep();
        assert.equal((await s.write()).status, 201, `${at}: after the take-over the customer works again`);
        return [await sleeper, other[0]];
      });
      assert.ok(['taken_over', 'old_command'].includes(outcomes[0]), `${at}: ${outcomes}`);
      assert.match(outcomes[1], /done|called_off/);
      await s.go(() => s.platform.sweep());
      assert.deepEqual(s.judge.verdict(s.platform), CLEAN, at);
    }
  });

  it('a mover that dies in the sweep leaves its journal for the next one', async () => {
    const s = await scene();
    s.open();
    s.hook.after = () => {
      throw new MoverDied('on purpose');
    };
    await assert.rejects(s.go(() => s.platform.sweep()), MoverDied);
    s.hook.after = () => {};
    await s.go(() => s.timers.sleep(1000));
    assert.deepEqual(await s.go(() => s.platform.sweep()), ['move 1: done']);
  });

  it('what looks left over is not cleared while a move is at work on it', async () => {
    const s = await scene();
    s.open();
    s.store.claim(1); // a mover is busy with it
    s.platform.servers.get('s3').db.stage({ unit: 'acme', tenant: 'acme', token: [1, 1, 1] });
    assert.match((await s.go(() => s.platform.sweep())).join(), /another mover/);
    assert.equal(s.states(), 'open absent staged');
    await refused('busy', () => s.store.claim(1));
  });
});
