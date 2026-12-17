/**
 * Client catalogue component that filters and sorts server-loaded products from
 * an initial URL query and manages cart state.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useMemo, useState } from 'react';
import { CartState, addToCart, clearCart, initialCart } from '@/logic/cart';
import { CatalogQuery, DEFAULT_QUERY, Product, categories, filterProducts } from '@/logic/catalog';
import { CartSummary } from './CartSummary';
import { CatalogControls } from './CatalogControls';
import { ProductList } from './ProductList';

/**
 * The interactive part of the catalogue, a Client Component. The products
 * arrive as props from the Server Component page, which read them from disk;
 * props crossing the server/client boundary must be serialisable (plain
 * objects, no functions). Searching, sorting and the cart are browser state;
 * the query starts from the URL (`initialQuery`) and then filters live as
 * you type.
 */
export function CatalogView({ products, initialQuery = DEFAULT_QUERY }: { products: Product[]; initialQuery?: CatalogQuery }) {
  const [query, setQuery] = useState<CatalogQuery>(initialQuery);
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
