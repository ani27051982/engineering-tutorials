/**
 * Interactive catalogue that filters and sorts server-loaded products and
 * manages cart state in the browser.
 *
 * @author Animesh Kumar Dubey
 */
import { useMemo, useState } from 'react';
import { CartState, addToCart, clearCart, initialCart } from '@/logic/cart';
import { CatalogQuery, DEFAULT_QUERY, Product, categories, filterProducts } from '@/logic/catalog';
import { CartSummary } from './CartSummary';
import { CatalogControls } from './CatalogControls';
import { ProductList } from './ProductList';

/**
 * The interactive part of the catalogue. The products arrive as props, already
 * loaded on the server by getServerSideProps; searching, sorting and the cart
 * are browser state, so typing in the search box never calls the server.
 */
export function CatalogView({ products }: { products: Product[] }) {
  const [query, setQuery] = useState<CatalogQuery>(DEFAULT_QUERY);
  const [cart, setCart] = useState<CartState>(initialCart);

  // Derived data: recomputed only when its inputs change.
  const allCategories = useMemo(() => categories(products), [products]);
  const shown = useMemo(() => filterProducts(products, query), [products, query]);

  return (
    <>
      <CatalogControls query={query} categories={allCategories} onChange={setQuery} />
      <ProductList shown={shown} all={products} cart={cart} onAdd={(id) => setCart((c) => addToCart(c, products, id))} />
      <CartSummary cart={cart} products={products} onClear={() => setCart(clearCart())} />
    </>
  );
}
