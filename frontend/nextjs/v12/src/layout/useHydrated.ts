/**
 * Hook that returns false during server rendering and hydration and true once
 * React has hydrated, used to enable JavaScript-only controls.
 *
 * @author Animesh Kumar Dubey
 */
import { useEffect, useState } from 'react';

/**
 * False during server rendering and the hydration render, true once React
 * has taken over the server HTML in the browser.
 *
 * Server-rendered pages are visible before they are interactive: until the
 * JavaScript has loaded and hydrated, clicking "Add" or typing in a
 * controlled input does nothing useful (a form would even submit natively,
 * reloading the page). Controls that only work with JavaScript are therefore
 * rendered disabled and enabled here; browsers, people and test robots all
 * wait for them.
 */
export function useHydrated(): boolean {
  const [hydrated, setHydrated] = useState(false);
  useEffect(() => setHydrated(true), []);
  return hydrated;
}
