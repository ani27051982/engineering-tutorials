/**
 * Demo opening a modal rendered into document.body through a portal and
 * counting clicks that bubble through the React tree.
 *
 * @author Animesh Kumar Dubey
 */
import React, { useState } from 'react';
import ReactDOM from 'react-dom';

/** A minimal modal: its DOM goes to document.body via a portal. */
function Modal({ onClose }: { onClose: () => void }) {
  return ReactDOM.createPortal(
    <div role="dialog" aria-label="Portal modal" className="demo">
      <p>My DOM node is a child of &lt;body&gt;, outside the app's root.</p>
      <button type="button" onClick={onClose}>
        Close
      </button>
    </div>,
    document.body,
  );
}

/**
 * Portals (16.0): `ReactDOM.createPortal(child, domNode)` renders into any
 * DOM node, while the child stays in the React tree. Clicks inside the
 * modal bubble to this demo's `onClick` even though the DOM nodes are not
 * nested: events follow the React tree, not the DOM tree.
 */
export function PortalDemo() {
  const [open, setOpen] = useState(false);
  const [bubbled, setBubbled] = useState(0);
  return (
    <div onClick={() => setBubbled((n) => n + 1)}>
      <button type="button" onClick={() => setOpen(true)}>
        Open the modal
      </button>
      <p>
        Clicks that bubbled up to this demo through the React tree: <strong data-testid="portal-bubbled">{bubbled}</strong>
      </p>
      {open && <Modal onClose={() => setOpen(false)} />}
    </div>
  );
}
