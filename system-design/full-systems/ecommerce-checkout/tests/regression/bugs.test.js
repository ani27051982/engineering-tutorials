/**
 * One test per bug the README describes: each shows the bug with the
 * piece switched off and its absence with the piece on.
 *
 * Author: Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { cart, checkout, mk, partitioning, payments, pricing } from '../../scripts/scenarios.js';
import { SimClock } from '../../src/clock.js';
import { Inventory } from '../../src/inventory.js';
import { DAY, DAY_CONFIGS, FLASH, FLASH_CONFIGS, runDay, runFlash } from '../../src/simulation.js';
import { PartitionedStore, settle } from '../../src/store.js';

const C = checkout();
const K = cart();
const P = pricing();
const PAY = payments();
const PART = partitioning();
const byFlag = (rows, flag) => [rows.find((r) => !r[flag]), rows.find((r) => r[flag])];

describe('regression: checkout', () => {
  it('bug_retried_submit_without_idempotency_key_creates_two_orders', () => {
    const [off, on] = byFlag(C.retriedSubmit, 'idempotency');
    assert.equal(off.ordersFor2Buyers, 4);
    assert.equal(on.ordersFor2Buyers, 2);
    assert.deepEqual(on.doubleClickAnswers, ['order', 'IN_PROGRESS']);
  });

  it('bug_check_then_decrement_oversells_under_concurrency', () => {
    const naive = C.oversell.find((r) => r.inventoryMode === 'naive');
    const holds = C.oversell.find((r) => r.inventoryMode === 'holds');
    assert.ok(naive.oversold > 0 && naive.orders > naive.stock);
    assert.equal(holds.oversold, 0);
    assert.equal(holds.orders, 2);
  });

  it('bug_reservation_without_ttl_leaks_stock_on_abandoned_checkout', () => {
    const [noTtl, ttl] = C.abandonedReservations;
    assert.deepEqual([noTtl.after20MinAvailable, noTtl.nextShopper], [0, 'OUT_OF_STOCK']);
    assert.deepEqual([ttl.after20MinAvailable, ttl.nextShopper], [80, 'reserved']);
  });

  it('bug_failed_checkout_without_compensation_never_voids_authorization', () => {
    const [off, on] = byFlag(C.crashAfterAuthorize, 'compensate');
    assert.equal(off.openAuths, 1);
    assert.equal(off.heldCaps, 2);
    assert.equal(on.openAuths, 0);
    assert.equal(on.heldCaps, 0);
  });

  it('bug_order_and_event_dual_write_loses_event_on_crash', () => {
    const [off, on] = byFlag(C.orderEvent, 'outbox');
    assert.deepEqual([off.lostEvents, off.shipped, off.openAuths], [1, 0, 1]);
    assert.deepEqual([on.lostEvents, on.shipped, on.openAuths], [0, 1, 0]);
  });

  it('bug_duplicate_outbox_event_ships_order_twice', () => {
    const run = (inbox) => {
      const e = mk({ inbox, dupRate: 1, shipDelayMs: 1000 });
      e.s((cb) => e.shop.carts.add({ userId: 'u' }, 'sku-mug', 1, cb));
      const st = e.t((cb) => e.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-dup001', address: { region: 'NY', zip: '10001' } }, cb));
      e.t((cb) => e.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, cb));
      e.later(10_000);
      return e.shop.fulfilment.stats.shippedTwice;
    };
    assert.ok(run(false) > 0);
    assert.equal(run(true), 0);
  });
});

describe('regression: payments', () => {
  it('bug_retry_after_payment_timeout_without_status_query_double_authorizes', () => {
    const blind = PAY.authorize.find((r) => r.case.includes('blind retry'));
    const query = PAY.authorize.find((r) => r.case === 'response lost at A, status query');
    assert.equal(blind.openHolds, 2);
    assert.equal(query.openHolds, 1);
  });

  it('bug_payment_unknown_without_void_leaves_hold_behind', () => {
    const voided = PAY.authorize.find((r) => r.case.includes('void by key'));
    const left = PAY.authorize.find((r) => r.case.includes('hold left behind'));
    assert.deepEqual([voided.result, voided.openHolds], ['PAYMENT_UNKNOWN', 0]);
    assert.deepEqual([left.result, left.openHolds], ['PAYMENT_UNKNOWN', 1]);
  });
});

describe('regression: carts and pricing', () => {
  it('bug_stale_cart_price_charged_without_revalidation', () => {
    const [off, on] = byFlag(K.stalePrice, 'revalidate');
    assert.equal(off.staleCents, 1000);
    assert.equal(on.firstAnswer, 'PRICE_CHANGED');
    assert.equal(on.staleCents, 0);
  });

  it('bug_promo_per_user_limit_check_then_increment_allows_double_use', () => {
    const [off, on] = byFlag(P.perUserLimit, 'promoAtomic');
    assert.equal(off.ordersWithWelcome5, 2);
    assert.equal(on.ordersWithWelcome5, 1);
    assert.equal(on.uses, 1);
  });

  it('bug_cart_merge_retried_login_doubles_quantities', () => {
    const [off, on] = byFlag(K.retriedLogin, 'mergeMarker');
    assert.ok(off.mugQty > off.expected);
    assert.equal(on.mugQty, on.expected);
  });

  it('bug_cart_lost_update_without_version_check', () => {
    const [off, on] = byFlag(K.concurrentAdds, 'casWrites');
    assert.equal(off.lines.length, 1);
    assert.equal(on.lines.length, 2);
  });

  it('bug_greedy_promotion_picks_worse_combination', () => {
    assert.ok(P.best.totalDiscountCents > P.greedy.totalDiscountCents);
  });

  it('bug_discount_allocation_floor_loses_cents', () => {
    assert.ok(P.taxAllocation.floor.lostCents > 0);
    assert.equal(P.taxAllocation.exact.allocated, P.taxAllocation.orderDiscountCents);
  });
});

describe('regression: partitioning and reads', () => {
  it('bug_my_orders_missing_new_order_without_read_your_writes', () => {
    const r = PART.readYourWrites;
    assert.equal(r.rightAfter.sees, 0);
    assert.deepEqual(r.rightAfterWithLastOrderId, { sees: 1, source: 'index+primary' });
  });

  it('bug_modulo_partitioning_moves_most_carts_on_resize', () => {
    assert.ok(PART.addNinthPartition.moduloMovedPct > 80);
    assert.ok(PART.addNinthPartition.ringMovedPct < 15);
  });

  it('bug_bucket_empty_reports_sold_out_while_other_buckets_have_stock', () => {
    const run = (probe) => {
      const clock = new SimClock();
      const inv = new Inventory({ store: new PartitionedStore({ clock, partitions: 8 }), clock, probe });
      inv.stock('sku-x', 'w-east', 8, 8); // one unit per bucket
      let ok = 0;
      for (let i = 0; i < 8; i++) if (settle(clock, (cb) => inv.reserve(`r${i}`, [{ wh: 'w-east', lines: [{ sku: 'sku-x', qty: 1 }] }], cb)).ok) ok++;
      return ok;
    };
    assert.ok(run(false) < 8, 'without probing, a reservation that lands on an empty bucket fails');
    assert.equal(run(true), 8);
  });
});

describe('regression: load', () => {
  const smallDay = { ...DAY, durationSec: 150, tailSec: 200, brownout: { ...DAY.brownout, fromSec: 40, toSec: 120 } };

  it('bug_recommendations_starve_checkout_during_payment_brownout', () => {
    // Processor A only: with B behind a working breaker the slots hardly fill.
    const without = runDay(DAY_CONFIGS[2].options, smallDay).row;
    const withDeg = runDay(DAY_CONFIGS[3].options, smallDay).row;
    assert.ok(without.serverErrorPct > 2 * withDeg.serverErrorPct, `${without.serverErrorPct}% vs ${withDeg.serverErrorPct}%`);
    assert.ok(withDeg.recsServedPct < without.recsServedPct, 'recommendations are what gives');
  });

  it('bug_flash_sale_without_waiting_room_lets_bots_take_most_units', () => {
    const w = { ...FLASH, units: 500, humans: 9500, bots: 100, durationSec: 300 };
    const open = runFlash(FLASH_CONFIGS[1], w);
    const room = runFlash(FLASH_CONFIGS[2], w);
    assert.ok(open.botSharePct > 30, `bots got ${open.botSharePct}%`);
    assert.ok(room.botSharePct < 10, `bots got ${room.botSharePct}%`);
    assert.equal(open.oversold + room.oversold, 0);
  });

  it('bug_hot_sku_single_counter_sheds_checkouts', () => {
    // 40,000 shoppers in 10 s is about 4,000 starts a second: more than one partition serves.
    const w = { ...FLASH, units: 2000, humans: 38000, bots: 2000, durationSec: 300 };
    const one = runFlash(FLASH_CONFIGS[0], w);
    const sixteen = runFlash(FLASH_CONFIGS[1], w);
    assert.ok(one.startErrorPct > 10 && sixteen.startErrorPct === 0, `${one.startErrorPct}% vs ${sixteen.startErrorPct}%`);
    assert.equal(one.hottestPartitionPct, 100);
  });
});
