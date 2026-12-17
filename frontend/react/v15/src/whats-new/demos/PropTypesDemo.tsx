/**
 * Demo of the prop-types package that runs checkPropTypes on an invalid Badge
 * prop and displays the captured warning.
 *
 * @author Animesh Kumar Dubey
 */
import PropTypes from 'prop-types';
import React, { Component } from 'react';

interface BadgeProps {
  label: string;
  count: number;
}

/** A component that declares its props for runtime checking. */
export class Badge extends Component<BadgeProps, {}> {
  // React 15.5 moved PropTypes out of React: `React.PropTypes` still worked
  // but warned; `import PropTypes from 'prop-types'` is the replacement.
  static propTypes = {
    label: PropTypes.string.isRequired,
    count: PropTypes.number.isRequired,
  };

  render() {
    return (
      <span className="badge">
        {this.props.label}: {this.props.count}
      </span>
    );
  }
}

/**
 * React 15.5: `prop-types` becomes its own package.
 *
 * PropTypes check props at *runtime*, in development builds only, and log a
 * warning; they never throw and production builds skip them. (TypeScript
 * checks the same props at compile time; PropTypes still help callers
 * that are plain JavaScript.) The button runs the check by hand, with
 * `PropTypes.checkPropTypes`, on `count="three"`, and shows the warning
 * React would print to the console.
 */
export class PropTypesDemo extends Component<{}, { warning: string | null; checked: boolean }> {
  state = { warning: null as string | null, checked: false };

  check = () => {
    const logged: string[] = [];
    const original = console.error;
    // checkPropTypes reports through console.error; capture it for display.
    console.error = (...args: unknown[]) => logged.push(args.map(String).join(' '));
    try {
      PropTypes.checkPropTypes(Badge.propTypes, { label: 'Inbox', count: 'three' }, 'prop', 'Badge');
    } finally {
      console.error = original;
    }
    // prop-types reports each distinct failure once per page load.
    this.setState((prev) => ({ warning: logged[0] || prev.warning, checked: true }));
  };

  render() {
    const { warning, checked } = this.state;
    return (
      <div>
        <p>
          <Badge label="Inbox" count={3} />
        </p>
        <button type="button" onClick={this.check}>
          Check count="three"
        </button>
        {checked && (
          <pre data-testid="proptypes-warning">
            {warning || 'No warning: this is a production build, where prop type checks are skipped.'}
          </pre>
        )}
      </div>
    );
  }
}
