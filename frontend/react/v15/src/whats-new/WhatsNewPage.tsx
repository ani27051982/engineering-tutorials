/**
 * React 15 what's-new page with a section per feature, each showing a live demo
 * such as DOM output, SVG and PropTypes.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component } from 'react';
import { CreateClassDemo } from './demos/CreateClassDemo';
import { DomOutputDemo } from './demos/DomOutputDemo';
import { PropTypesDemo } from './demos/PropTypesDemo';
import { SvgDemo } from './demos/SvgDemo';
import { TextNodesDemo } from './demos/TextNodesDemo';

/** Props for {@link Feature}. */
interface FeatureProps {
  title: string;
  demo: React.ReactNode;
  children?: React.ReactNode;
}

/** One feature: a title with the release that introduced it, a note and a live demo. */
class Feature extends Component<FeatureProps, {}> {
  render() {
    const { title, children, demo } = this.props;
    return (
      <section className="demo" data-testid="whatsnew-demo" aria-label={title}>
        <h2>{title}</h2>
        {children}
        {demo}
      </section>
    );
  }
}

/**
 * React 15.0 (April 2016) followed 0.14; the version jump from 0.14 to 15
 * said "this is stable, production-ready". The 15.x releases ran to 15.6
 * (June 2017), plus a maintenance 15.7 in October 2020.
 */
export class WhatsNewPage extends Component<{}, {}> {
  render() {
    return (
      <div>
        <h1>What's new in React 15</h1>
        <p>
          React 15 changed how React talks to the DOM: it creates elements directly instead of writing HTML strings,
          which made the output cleaner and SVG support complete. Later 15.x releases prepared the move to ES6 classes.
        </p>
        <Feature title="document.createElement, no data-reactid (15.0)" demo={<DomOutputDemo />}>
          <p>Client rendering builds real nodes; only the root carries an empty data-reactroot.</p>
        </Feature>
        <Feature title="Full SVG support (15.0)" demo={<SvgDemo />}>
          <p>Every SVG attribute browsers know is passed through, written camelCase in JSX.</p>
        </Feature>
        <Feature title="No extra spans around text (15.0)" demo={<TextNodesDemo />}>
          <p>Text pieces become plain text nodes marked by comments, not span elements.</p>
        </Feature>
        <Feature title="PropTypes in the prop-types package (15.5)" demo={<PropTypesDemo />}>
          <p>Runtime prop checking moves out of React; React.PropTypes starts warning.</p>
        </Feature>
        <Feature title="createReactClass vs ES6 classes (15.5)" demo={<CreateClassDemo />}>
          <p>React.createClass moves to create-react-class; classes become the default.</p>
        </Feature>
      </div>
    );
  }
}
