/**
 * The catalogue's URL query (await searchParams) and the next/form <Form>
 * that writes it.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { CatalogControls } from '@/catalog/CatalogControls';
import { parseCatalogQuery } from '@/catalog/query';
import { DEFAULT_QUERY } from '@/logic/catalog';
import { AppRouterProvider, createMockAppRouter } from '../helpers/router';

describe('parseCatalogQuery', () => {
  it('falls back to the defaults', () => {
    expect(parseCatalogQuery({})).toEqual(DEFAULT_QUERY);
  });

  it('reads search, category and sort, taking the first of repeated params', () => {
    expect(parseCatalogQuery({ search: ['kite', 'x'], category: 'toys', sort: 'price-desc' })).toEqual({
      search: 'kite',
      category: 'toys',
      sort: 'price-desc',
    });
  });

  it('ignores an unknown sort and an empty category', () => {
    expect(parseCatalogQuery({ sort: 'cheapest', category: '' })).toEqual(DEFAULT_QUERY);
  });
});

describe('CatalogControls inside next/form', () => {
  it('filters live through onChange and submits as a client-side navigation', async () => {
    const router = createMockAppRouter();
    const onChange = jest.fn();
    render(
      <AppRouterProvider router={router}>
        <CatalogControls query={{ ...DEFAULT_QUERY, search: 'set' }} categories={['books', 'toys']} onChange={onChange} />
      </AppRouterProvider>,
    );
    await userEvent.type(screen.getByTestId('search'), 's');
    expect(onChange).toHaveBeenLastCalledWith({ ...DEFAULT_QUERY, search: 'sets' });

    await userEvent.click(screen.getByRole('button', { name: 'Update link' }));
    expect(router.push).toHaveBeenCalledWith('http://localhost/catalog?search=set&category=all&sort=name', { scroll: undefined });
  });
});
