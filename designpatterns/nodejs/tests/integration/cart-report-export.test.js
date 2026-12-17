// Integration: Visitor totals exported through the Template Method exporters.
//
// The tax and shipping visitors produce one amount per item; the amounts
// become table rows, and the same rows go out as CSV and as a Markdown
// table. Neither pattern knows about the other.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CsvExporter, MarkdownTableExporter } from '../../behavioral/templatemethod/data-exporter.js';
import { Book, Electronics, Food, ShoppingCart, TaxVisitor, ShippingVisitor } from '../../behavioral/visitor/shopping-cart.js';

const COLUMNS = ['item', 'price_cents', 'tax_cents', 'shipping_cents'];

/** One row per item plus a TOTAL row, all cells as text. */
function cartReportRows(cart) {
  const tax = new TaxVisitor();
  const shipping = new ShippingVisitor();
  cart.accept(tax);
  cart.accept(shipping);
  const items = cart.items();
  const taxes = tax.perItemCents();
  const fees = shipping.perItemCents();
  const rows = items.map((item, i) => [item.name, String(item.priceCents), String(taxes[i]), String(fees[i])]);
  const totalPrice = items.reduce((sum, item) => sum + item.priceCents, 0);
  rows.push(['TOTAL', String(totalPrice), String(tax.totalCents()), String(shipping.totalCents())]);
  return rows;
}

const sampleCart = () =>
  new ShoppingCart().add(new Book('Dune', 1999, 400)).add(new Electronics('Headphones', 4999, 250)).add(new Food('Coffee beans', 1250, 1000));

test('cart report as CSV', () => {
  assert.deepEqual(new CsvExporter(COLUMNS).export(cartReportRows(sampleCart())).lines, [
    'item,price_cents,tax_cents,shipping_cents',
    'Dune,1999,0,199',
    'Headphones,4999,900,599',
    'Coffee beans,1250,63,250',
    'TOTAL,8248,963,1048',
  ]);
});

test('cart report as a Markdown table', () => {
  const result = new MarkdownTableExporter(COLUMNS).export(cartReportRows(sampleCart()));
  assert.deepEqual(result.lines, [
    '| item | price_cents | tax_cents | shipping_cents |',
    '| --- | --- | --- | --- |',
    '| Dune | 1999 | 0 | 199 |',
    '| Headphones | 4999 | 900 | 599 |',
    '| Coffee beans | 1250 | 63 | 250 |',
    '| TOTAL | 8248 | 963 | 1048 |',
    '',
    '_4 rows_',
  ]);
  assert.deepEqual(result.steps.slice(-2), ['footer', 'close']);
});

test('item names with commas survive the CSV export', () => {
  const cart = new ShoppingCart().add(new Food('Nuts, salted', 400, 200));
  assert.deepEqual(new CsvExporter(COLUMNS, { includeHeader: false }).export(cartReportRows(cart)).lines, [
    '"Nuts, salted",400,20,150',
    'TOTAL,400,20,150',
  ]);
});
