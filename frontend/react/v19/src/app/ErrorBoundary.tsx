/**
 * Class error boundary that renders a given fallback once a child throws,
 * including a rejected promise read with use.
 *
 * @author Animesh Kumar Dubey
 */
import { Component, type ErrorInfo, type ReactNode } from 'react';

/** Props for {@link ErrorBoundary}. */
export interface ErrorBoundaryProps {
  children: ReactNode;
  /** Rendered instead of the children once one of them throws. */
  fallback: ReactNode;
}

interface ErrorBoundaryState {
  hasError: boolean;
}

/**
 * Catches errors thrown while rendering its children, including a promise
 * read with `use()` that rejects. Error boundaries are still class
 * components in React 19: there is no hook for them.
 */
export class ErrorBoundary extends Component<ErrorBoundaryProps, ErrorBoundaryState> {
  state: ErrorBoundaryState = { hasError: false };

  static getDerivedStateFromError(): ErrorBoundaryState {
    return { hasError: true };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    // React 19 no longer re-throws caught errors to the console twice; log
    // once here (a real app would report it). createRoot's onCaughtError
    // option is the app-wide alternative.
    console.warn('ErrorBoundary caught', error.message, info.componentStack ?? '');
  }

  render() {
    return this.state.hasError ? this.props.fallback : this.props.children;
  }
}
