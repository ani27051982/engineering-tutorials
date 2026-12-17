/**
 * Controlled search box, category select and sort select for the catalogue,
 * disabled until hydration.
 *
 * @author Animesh Kumar Dubey
 */
import { useHydrated } from '@/layout/useHydrated';
import { CatalogQuery, SORT_OPTIONS, SortKey } from '@/logic/catalog';

/** Props: the current query, the categories to offer and a change callback. */
export interface CatalogControlsProps {
  query: CatalogQuery;
  categories: string[];
  onChange: (query: CatalogQuery) => void;
}

/**
 * Search box, category select and sort select. Controlled: the parent owns
 * the query. Disabled until hydration: before that, typing would change the
 * DOM but not React's state.
 */
export function CatalogControls({ query, categories, onChange }: CatalogControlsProps) {
  const disabled = !useHydrated();
  return (
    <div className="row">
      <label>
        Search
        <input
          data-testid="search"
          type="search"
          disabled={disabled}
          value={query.search}
          onChange={(e) => onChange({ ...query, search: e.target.value })}
        />
      </label>
      <label>
        Category
        <select
          data-testid="category"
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
    </div>
  );
}
