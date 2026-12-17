/**
 * Catalogue search, category and sort controls inside a next/form Form that
 * filters live and can submit the query as a shareable URL.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import Form from 'next/form';
import { useHydrated } from '@/layout/useHydrated';
import { CatalogQuery, SORT_OPTIONS, SortKey } from '@/logic/catalog';

/** Props: the current query, the categories to offer and a change callback. */
export interface CatalogControlsProps {
  query: CatalogQuery;
  categories: string[];
  onChange: (query: CatalogQuery) => void;
}

/**
 * Search box, category select and sort select, inside a next/form <Form>
 * (new in Next.js 15). The list still filters as you type, through
 * `onChange`; submitting the form (Enter, or "Update link") additionally
 * navigates to `/catalog?search=…&category=…&sort=…`, so the filtered view
 * becomes a shareable URL. <Form> turns that GET submission into a
 * client-side navigation (and prefetches the target's loading UI) instead of
 * a full page load. The controls are disabled until hydration: before that,
 * typing would change the DOM but not React's state.
 */
export function CatalogControls({ query, categories, onChange }: CatalogControlsProps) {
  const disabled = !useHydrated();
  return (
    <Form action="/catalog" className="row">
      <label>
        Search
        <input
          data-testid="search"
          type="search"
          name="search"
          disabled={disabled}
          value={query.search}
          onChange={(e) => onChange({ ...query, search: e.target.value })}
        />
      </label>
      <label>
        Category
        <select
          data-testid="category"
          name="category"
          disabled={disabled}
          value={query.category}
          onChange={(e) => onChange({ ...query, category: e.target.value })}
        >
          <option value="all">All categories</option>
          {categories.map((c) => (
            <option key={c} value={c}>
              {c}
            </option>
          ))}
        </select>
      </label>
      <label>
        Sort by
        <select
          data-testid="sort"
          name="sort"
          disabled={disabled}
          value={query.sort}
          onChange={(e) => onChange({ ...query, sort: e.target.value as SortKey })}
        >
          {SORT_OPTIONS.map((o) => (
            <option key={o.value} value={o.value}>
              {o.label}
            </option>
          ))}
        </select>
      </label>
      <button type="submit" disabled={disabled}>
        Update link
      </button>
    </Form>
  );
}
