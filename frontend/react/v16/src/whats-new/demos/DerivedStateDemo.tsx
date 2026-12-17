/**
 * Demo of getDerivedStateFromProps resetting an email draft editor when a
 * different user is selected.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component, useState } from 'react';

interface EditorProps {
  userId: number;
  defaultEmail: string;
}

interface EditorState {
  email: string;
  prevUserId: number;
}

/**
 * An editor that keeps a draft in state but must reset it when a different
 * user is selected. `getDerivedStateFromProps` (16.3) runs before every
 * render; it replaces the unsafe `componentWillReceiveProps`.
 */
class EmailEditor extends Component<EditorProps, EditorState> {
  state: EditorState = { email: this.props.defaultEmail, prevUserId: this.props.userId };

  static getDerivedStateFromProps(props: EditorProps, state: EditorState): Partial<EditorState> | null {
    // Only when the *identity* changes; otherwise keep the user's typing.
    if (props.userId !== state.prevUserId) return { email: props.defaultEmail, prevUserId: props.userId };
    return null;
  }

  render() {
    return (
      <label>
        Email draft <input value={this.state.email} onChange={(e) => this.setState({ email: e.target.value })} />
      </label>
    );
  }
}

const USERS = [
  { id: 1, email: 'ada@example.com' },
  { id: 2, email: 'linus@example.com' },
];

/**
 * getDerivedStateFromProps. Usually you do not need it: a `key` that
 * changes with the user (`<EmailEditor key={userId} />`) resets the
 * component more simply. It is shown because it was the 16.3 replacement
 * for componentWillReceiveProps.
 */
export function DerivedStateDemo() {
  const [index, setIndex] = useState(0);
  const user = USERS[index];
  return (
    <>
      <button type="button" onClick={() => setIndex((i) => (i + 1) % USERS.length)}>
        Switch user (now #{user.id})
      </button>{' '}
      <EmailEditor userId={user.id} defaultEmail={user.email} />
    </>
  );
}
