/**
 * Demo rendering a context directly as a provider and reading the theme with
 * use after a conditional early return.
 *
 * @author Animesh Kumar Dubey
 */
import { createContext, use, useState } from 'react';

/** The theme for this demo. */
export const ThemeContext = createContext<'light' | 'dark'>('light');

/** Reads the context with `use`, which (unlike useContext) may sit after an early return. */
function Badge({ show }: { show: boolean }) {
  if (!show) return <span data-testid="theme-badge">hidden</span>;
  const theme = use(ThemeContext);
  return <span data-testid="theme-badge">theme: {theme}</span>;
}

/**
 * Context as a provider, and `use(Context)`.
 *
 * React 19 renders `<ThemeContext value="dark">` directly; `.Provider` is
 * no longer needed (and will be deprecated). `use(ThemeContext)` reads it
 * and, being `use`, is allowed inside conditions.
 */
export function ContextDemo() {
  const [dark, setDark] = useState(false);
  const [show, setShow] = useState(true);
  return (
    <ThemeContext value={dark ? 'dark' : 'light'}>
      <button type="button" onClick={() => setDark((d) => !d)}>
        Toggle theme
      </button>{' '}
      <button type="button" onClick={() => setShow((s) => !s)}>
        {show ? 'Hide badge' : 'Show badge'}
      </button>{' '}
      <Badge show={show} />
    </ThemeContext>
  );
}
