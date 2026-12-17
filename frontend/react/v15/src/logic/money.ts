/**
 * Money helpers. Prices are integer cents everywhere in these tutorials, so
 * adding two prices can never produce 0.30000000000000004.
 *
 * Generated from frontend/shared/logic: edit it there and run `make sync`.
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Formats integer cents as US dollars: 123456 -> "$1,234.56", -5 -> "-$0.05".
 *
 * Deliberately avoids Intl/toLocaleString: their output depends on the locale
 * data of the runtime, and the regression fixtures must match everywhere.
 */
export function formatCents(cents: number): string {
  const sign = cents < 0 ? '-' : '';
  const abs = Math.abs(Math.trunc(cents));
  const dollars = Math.floor(abs / 100).toString();
  const rest = (abs % 100).toString().padStart(2, '0');
  const grouped = dollars.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  return `${sign}$${grouped}.${rest}`;
}
