/**
 * Demo of the createContext API with a theme toggle read by a render-prop
 * Consumer and a class using contextType.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component, createContext, useState } from 'react';

type Theme = 'light' | 'dark';

/** The new context API (16.3): createContext returns a Provider and a Consumer. */
export const ThemeContext = createContext<Theme>('light');

/** A deep child that reads the theme with the render-prop Consumer (16.3). */
function ThemedLabel() {
  return <ThemeContext.Consumer>{(theme) => <span data-testid="theme-consumer">Consumer sees {theme}</span>}</ThemeContext.Consumer>;
}

/** A class reading it with static contextType (16.6). */
class ThemedClass extends Component {
  static contextType = ThemeContext;
  declare context: Theme;
  render() {
    return <span data-testid="theme-class">contextType sees {this.context}</span>;
  }
}

/**
 * The new context API. The old one (childContextTypes / getChildContext,
 * see ../v15) was experimental and broke when a component in between
 * returned false from shouldComponentUpdate. createContext propagates
 * through any such component. Since 16.8 function components use
 * `useContext(ThemeContext)` (the app's session does).
 */
export function ContextDemo() {
  const [theme, setTheme] = useState<Theme>('light');
  return (
    <ThemeContext.Provider value={theme}>
      <button type="button" onClick={() => setTheme((t) => (t === 'light' ? 'dark' : 'light'))}>
        Toggle theme
      </button>
      <p>
        <ThemedLabel /> · <ThemedClass />
      </p>
    </ThemeContext.Provider>
  );
}
