/**
 * Class error boundary using getDerivedStateFromError and componentDidCatch to
 * show a fallback or retry message on render errors.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component, type ErrorInfo, type ReactNode } from 'react';

/** Props for {@link ErrorBoundary}. */
export interface ErrorBoundaryProps {
  children: ReactNode;
  /** What to render instead of the crashed subtree. Defaults to a short message with a retry button. */
  fallback?: (error: Error, reset: () => void) => ReactNode;
}

interface ErrorBoundaryState {
  error: Error | null;
}

/**
 * Catches errors thrown while rendering its children (React 16.0+).
 *
 * Before 16, one exception in render left React in a broken state; since
 * 16 an uncaught render error unmounts the whole tree, so apps put
 * boundaries around parts that may fail. There is no hook for this: error
 * boundaries are still class components, even in React 19.
 *
 * It does NOT catch errors in event handlers, timeouts or promises; handle
 * those where they happen.
 */
export class ErrorBoundary extends Component<ErrorBoundaryProps, ErrorBoundaryState> {
  state: ErrorBoundaryState = { error: null };

  /** 16.6+: derive the fallback state from the error (runs during render). */
  static getDerivedStateFromError(error: Error): ErrorBoundaryState {
    return { error };
  }

  /** Side effects (logging) belong here, after the commit. */
  componentDidCatch(error: Error, info: ErrorInfo) {
    // A real app would send this to an error-reporting service.
    console.error('ErrorBoundary caught', error, info.componentStack);
  }

  private reset = () => this.setState({ error: null });

  render() {
    const { error } = this.state;
    if (!error) return this.props.children;
    if (this.props.fallback) return this.props.fallback(error, this.reset);
    return (
      <div role="alert">
        <p>Something went wrong: {error.message}</p>
        <button type="button" onClick={this.reset}>
          Try again
        </button>
      </div>
    );
  }
}
