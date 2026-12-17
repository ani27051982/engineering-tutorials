/**
 * Unit tests for whatsNew.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { screen } from '@testing-library/dom';
import userEvent from '@testing-library/user-event';
import { ClassCounter, CreateClassCounter, CreateClassDemo } from '../../src/whats-new/demos/CreateClassDemo';
import { DomOutputDemo } from '../../src/whats-new/demos/DomOutputDemo';
import { Badge, PropTypesDemo } from '../../src/whats-new/demos/PropTypesDemo';
import { SvgDemo } from '../../src/whats-new/demos/SvgDemo';
import { TextNodesDemo } from '../../src/whats-new/demos/TextNodesDemo';
import { WhatsNewPage } from '../../src/whats-new/WhatsNewPage';
import { render } from '../helpers/render';

describe("What's new in React 15", () => {
  it('shows every feature as a live demo under the page heading', () => {
    render(<WhatsNewPage />);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent("What's new in React 15");
    expect(screen.getAllByTestId('whatsnew-demo')).toHaveLength(5);
  });

  it('createElement rendering: a data-reactroot on the root and no data-reactid anywhere', () => {
    const { container } = render(<DomOutputDemo />);
    const markup = screen.getByTestId('dom-markup').textContent!;
    expect(markup).toBe('<ul data-reactroot="" class="sample"><li>One</li><li>Two</li></ul>');
    expect(container.querySelector('[data-reactid]')).toBeNull();
  });

  it('cleans up the second root it mounted', () => {
    const { container, unmount } = render(<DomOutputDemo />);
    const host = container.querySelector('ul.sample')!.parentElement!;
    unmount();
    expect(host.innerHTML).toBe('');
  });

  it('full SVG support: camelCase props become the real SVG attribute names', () => {
    render(<SvgDemo />);
    const circle = screen.getByTestId('svg-circle');
    expect(circle).toHaveAttribute('stroke-dasharray', '6 4');
    expect(circle).toHaveAttribute('fill-opacity', '0.3');
    expect(circle).toHaveAttribute('stroke-width', '3');
    expect(screen.getByTestId('svg-attributes')).toHaveTextContent('stroke-dasharray="6 4"');
    expect(document.querySelector('text')).toHaveAttribute('text-anchor', 'middle');
  });

  it('text pieces are text nodes between comments, not spans, and update in place', async () => {
    const user = userEvent.setup();
    render(<TextNodesDemo />);
    const paragraph = screen.getByTestId('text-sample');
    expect(paragraph).toHaveTextContent('Hello, Ada! You have 1 messages.');
    expect(paragraph.querySelectorAll('span')).toHaveLength(0);
    expect(screen.getByTestId('span-count')).toHaveTextContent('0');
    expect(screen.getByTestId('text-markup')).toHaveTextContent('<!-- react-text:');
    const comments = Array.from(paragraph.childNodes).filter((n) => n.nodeType === Node.COMMENT_NODE);
    expect(comments.length).toBeGreaterThan(0);
    await user.click(screen.getByRole('button', { name: 'One more message' }));
    expect(paragraph).toHaveTextContent('Hello, Ada! You have 2 messages.');
  });

  it('prop-types: a wrong prop type produces the development warning', async () => {
    const user = userEvent.setup();
    render(<PropTypesDemo />);
    await user.click(screen.getByRole('button', { name: 'Check count="three"' }));
    expect(screen.getByTestId('proptypes-warning')).toHaveTextContent(
      'Failed prop type: Invalid prop `count` of type `string` supplied to `Badge`, expected `number`.',
    );
  });

  it('prop-types: React itself checks propTypes on render and warns through console.error', () => {
    const errors = vi.spyOn(console, 'error').mockImplementation(() => {});
    // Deliberately wrong, as a JavaScript caller could write it.
    const props = { label: 'Inbox', count: 'many' } as unknown as { label: string; count: number };
    render(<Badge {...props} />);
    expect(errors.mock.calls.map((c) => String(c[0])).join('\n')).toContain('Invalid prop `count` of type `string`');
    errors.mockRestore();
  });

  it('createReactClass autobinds; the ES6 class binds with an arrow property', async () => {
    const user = userEvent.setup();
    render(<CreateClassDemo />);
    await user.click(screen.getByRole('button', { name: /createReactClass/ }));
    await user.click(screen.getByRole('button', { name: /createReactClass/ }));
    await user.click(screen.getByRole('button', { name: /ES6 class/ }));
    expect(screen.getByTestId('create-class-count')).toHaveTextContent('2');
    expect(screen.getByTestId('es6-class-count')).toHaveTextContent('1');
  });

  it('both counters are real components with display names', () => {
    expect(CreateClassCounter.displayName).toBe('CreateClassCounter');
    expect(new ClassCounter({}).state).toEqual({ count: 0 });
  });
});
