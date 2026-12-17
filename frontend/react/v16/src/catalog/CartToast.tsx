/**
 * Toast rendered through a portal into document.body that announces an added
 * cart item and hides itself after a delay.
 *
 * @author Animesh Kumar Dubey
 */
import React, { useEffect } from 'react';
import ReactDOM from 'react-dom';

/** Props for {@link CartToast}. */
export interface CartToastProps {
  message: string | null;
  onDone: () => void;
  /** How long the toast stays up. */
  durationMs?: number;
  /** Where to mount it; document.body by default. */
  container?: Element;
}

/**
 * "Added X to the cart", rendered with a portal (React 16.0).
 *
 * The toast is part of the catalog's React tree (it gets props, context
 * and its events bubble to React ancestors) but its DOM lives at the end of
 * <body>, so no `overflow: hidden` or `z-index` of the page can clip it.
 */
export function CartToast({ message, onDone, durationMs = 2500, container = document.body }: CartToastProps) {
  useEffect(() => {
    if (!message) return undefined;
    const timer = setTimeout(onDone, durationMs);
    return () => clearTimeout(timer);
  }, [message, onDone, durationMs]);

  if (!message) return null;
  return ReactDOM.createPortal(
    <div role="status" className="toast">
      {message}
    </div>,
    container,
  );
}
