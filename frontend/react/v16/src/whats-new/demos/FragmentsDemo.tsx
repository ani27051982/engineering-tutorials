/**
 * Demo of Fragment and the short fragment syntax rendering term and definition
 * pairs inside a description list.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Fragment, useState } from 'react';

const TERMS = [
  { term: 'Fragment', definition: 'Groups children without adding a DOM node.' },
  { term: 'Portal', definition: 'Renders children into another DOM node.' },
];

/** A term and its definition: two siblings, no wrapper element. */
function Entry({ term, definition }: { term: string; definition: string }) {
  // Short syntax (16.2). A wrapping <div> here would be invalid inside <dl>.
  return (
    <>
      <dt>{term}</dt>
      <dd>{definition}</dd>
    </>
  );
}

/**
 * Fragments. React 16.0 let a component return an array or a string; 16.2
 * added `<Fragment>` and the `<>...</>` short syntax, so a component can
 * return several siblings without an extra `<div>` (which would break a
 * `<dl>`, `<tr>` or flexbox layout).
 */
export function FragmentsDemo() {
  const [showMore, setShowMore] = useState(false);
  const entries = showMore ? [...TERMS, { term: 'Hook', definition: 'A function that uses React state or effects.' }] : TERMS;
  return (
    <>
      <dl data-testid="fragments-list">
        {entries.map((e) => (
          // The long form is needed when the fragment itself takes a key.
          <Fragment key={e.term}>
            <Entry term={e.term} definition={e.definition} />
          </Fragment>
        ))}
      </dl>
      <button type="button" onClick={() => setShowMore((s) => !s)}>
        {showMore ? 'Show fewer terms' : 'Show one more term'}
      </button>
    </>
  );
}
