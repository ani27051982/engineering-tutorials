/**
 * Unit tests for catalog.
 *
 * @author Animesh Kumar Dubey
 */
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { CartSummary } from '@/catalog/CartSummary';
import { CatalogControls } from '@/catalog/CatalogControls';
import { CatalogView } from '@/catalog/CatalogView';
import { ProductList } from '@/catalog/ProductList';
import { DEFAULT_QUERY, Product } from '@/logic/catalog';

const products: Product[] = [
  { id: 1, name: 'Kite', category: 'toys', priceCents: 1999, stock: 1, rating: 42 },
  { id: 2, name: 'Skillet', category: 'kitchen', priceCents: 3999, stock: 0, rating: 48 },
];

describe('ProductList', () => {
  it('shows names, prices and disables products out of stock', () => {
    render(<ProductList shown={products} all={products} cart={{ lines: [] }} onAdd={jest.fn()} />);
    const items = screen.getAllByTestId('product');
    expect(within(items[0]).getByTestId('product-price')).toHaveTextContent('$19.99');
    expect(items[1]).toHaveTextContent('Out of stock');
    expect(screen.getByRole('button', { name: 'Add Skillet to cart' })).toBeDisabled();
  });

  it('disables a product once the cart holds all its stock', () => {
    render(<ProductList shown={products} all={products} cart={{ lines: [{ productId: 1, qty: 1 }] }} onAdd={jest.fn()} />);
    expect(screen.getByRole('button', { name: 'Add Kite to cart' })).toBeDisabled();
  });

  it('reports which product to add', () => {
    const onAdd = jest.fn();
    render(<ProductList shown={products} all={products} cart={{ lines: [] }} onAdd={onAdd} />);
    fireEvent.click(screen.getByRole('button', { name: 'Add Kite to cart' }));
    expect(onAdd).toHaveBeenCalledWith(1);
  });

  it('says when nothing matches', () => {
    render(<ProductList shown={[]} all={products} cart={{ lines: [] }} onAdd={jest.fn()} />);
    expect(screen.getByTestId('no-products')).toHaveTextContent('No products match');
  });
});

describe('CatalogControls', () => {
  it('offers All categories first, then each category, and the three sorts', () => {
    render(<CatalogControls query={DEFAULT_QUERY} categories={['kitchen', 'toys']} onChange={jest.fn()} />);
    const category = screen.getByLabelText('Category');
    expect(within(category).getAllByRole('option').map((o) => (o as HTMLOptionElement).value)).toEqual(['all', 'kitchen', 'toys']);
    expect(within(category).getAllByRole('option')[0]).toHaveTextContent('All categories');
    const sort = screen.getByLabelText('Sort by');
    expect(within(sort).getAllByRole('option').map((o) => o.textContent)).toEqual([
      'Name',
      'Price: low to high',
      'Price: high to low',
    ]);
  });

  it('reports a new query on every change', () => {
    const onChange = jest.fn();
    render(<CatalogControls query={DEFAULT_QUERY} categories={['toys']} onChange={onChange} />);
    fireEvent.change(screen.getByLabelText('Search'), { target: { value: 'kit' } });
    expect(onChange).toHaveBeenLastCalledWith({ ...DEFAULT_QUERY, search: 'kit' });
    fireEvent.change(screen.getByLabelText('Sort by'), { target: { value: 'price-desc' } });
    expect(onChange).toHaveBeenLastCalledWith({ ...DEFAULT_QUERY, sort: 'price-desc' });
  });
});

describe('CartSummary', () => {
  it('shows count and total and clears', () => {
    const onClear = jest.fn();
    render(<CartSummary cart={{ lines: [{ productId: 1, qty: 2 }] }} products={products} onClear={onClear} />);
    expect(screen.getByTestId('cart-count')).toHaveTextContent('2');
    expect(screen.getByTestId('cart-total')).toHaveTextContent('$39.98');
    fireEvent.click(screen.getByRole('button', { name: 'Clear cart' }));
    expect(onClear).toHaveBeenCalled();
  });
});

describe('CatalogView', () => {
  it('two adds in one batch never exceed the stock', () => {
    render(<CatalogView products={products} />);
    const add = screen.getByRole('button', { name: 'Add Kite to cart' });
    // Both clicks land before React has rendered (and disabled) the button.
    act(() => {
      add.click();
      add.click();
    });
    expect(screen.getByTestId('cart-count')).toHaveTextContent('1');
    expect(add).toBeDisabled();
  });
});
