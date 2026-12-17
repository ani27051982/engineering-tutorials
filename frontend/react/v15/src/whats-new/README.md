# What's new in React 15

React 15.0 shipped on **7 April 2016**. 15.3 (July 2016) added
`PureComponent`; 15.5 (April 2017) split `PropTypes` and `createClass` out
of React; 15.6 (June 2017) was the last feature release. Each section on
`/whats-new` has a live demo (`data-testid="whatsnew-demo"`) from `demos/`.

| Demo | Feature | What it shows |
|---|---|---|
| `DomOutputDemo.tsx` | `document.createElement` rendering (15.0) | a small list mounted in a second root; its markup has `data-reactroot=""` and no `data-reactid` |
| `SvgDemo.tsx` | full SVG support (15.0) | `fillOpacity`, `strokeDasharray`, `textAnchor` arrive in the DOM as `fill-opacity`, `stroke-dasharray`, `text-anchor` |
| `TextNodesDemo.tsx` | no extra `<span>`s (15.0) | `Hello, {name}!` renders as text nodes between `<!-- react-text: N -->` comments; click to update one piece |
| `PropTypesDemo.tsx` | `prop-types` package (15.5) | `PropTypes.checkPropTypes` on `count="three"` shows "Failed prop type: …" (development builds only) |
| `CreateClassDemo.tsx` | `create-react-class` (15.5) | the same counter twice: `createReactClass` autobinds, the ES6 class uses an arrow property |

```tsx
// 15.5: the old React.createClass, now from its own package
const Counter = createReactClass({
  getInitialState() { return { count: 0 }; },
  increment() { this.setState((prev) => ({ count: prev.count + 1 })); }, // autobound
  render() { return <button onClick={this.increment}>{this.state.count}</button>; },
});
```

Other 15.x changes not demoed: `React.PropTypes` and `React.createClass`
print deprecation warnings from 15.5; `react-addons-*` packages
(`PureRenderMixin`, `LinkedStateMixin`, ...) were deprecated, `TestUtils` moved to `react-dom/test-utils`; 15.6
warned about more APIs removed in 16 (such as `React.DOM` factories).

**Common mistakes**

- Expecting `PropTypes` to protect production: the checks only run in
  development builds, and only warn.
- Converting `createReactClass` components to classes without binding the
  methods: they were autobound before.
- Relying on the old `data-reactid` attributes in CSS, tests or scripts:
  they are gone.
- Styling `p > span` and being surprised it no longer matches React text.
