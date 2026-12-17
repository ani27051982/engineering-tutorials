/**
 * Unit tests for catalog-boundaries.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useRouter } from 'next/navigation';
import CatalogError from '@/app/catalog/error';
import CatalogLayout from '@/app/catalog/layout';
import CatalogLoading from '@/app/catalog/loading';
import * as catalogRoute from '@/app/catalog/page';

jest.mock('next/navigation', () => ({ useRouter: jest.fn() }));

describe('catalog route files', () => {
  it('layout keeps the heading above whatever the segment renders', () => {
    render(<CatalogLayout>{<CatalogLoading />}</CatalogLayout>);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Catalog');
    expect(screen.getByRole('status')).toHaveTextContent('Loading products…');
  });

  it('error.tsx shows the alert and retries by refreshing, then resetting', async () => {
    const refresh = jest.fn();
    jest.mocked(useRouter).mockReturnValue({ refresh } as unknown as ReturnType<typeof useRouter>);
    const reset = jest.fn();
    render(<CatalogError error={new Error('ENOENT')} reset={reset} />);
    expect(screen.getByRole('alert')).toHaveTextContent('Could not load products');
    await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(refresh).toHaveBeenCalled();
    expect(reset).toHaveBeenCalled();
  });

  it('page has a title and no route config: awaiting searchParams already makes it dynamic', () => {
    expect(catalogRoute.metadata).toEqual({ title: 'Catalog' });
    expect('dynamic' in catalogRoute).toBe(false);
  });
});
