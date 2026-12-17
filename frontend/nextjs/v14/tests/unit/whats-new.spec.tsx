/**
 * Unit tests for whats-new.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { revalidatePath } from 'next/cache';
import { addLike, shout } from '@/whats-new/actions';
import { getLikes, resetLikes } from '@/whats-new/likes';
import { LikeForm } from '@/whats-new/LikeForm';
import { ShoutForm } from '@/whats-new/ShoutForm';
import { ViewportDemo } from '@/whats-new/ViewportDemo';
import { WhatsNew } from '@/whats-new/WhatsNew';

jest.mock('next/cache', () => ({ revalidatePath: jest.fn() }));

beforeEach(() => resetLikes());

describe("What's new", () => {
  it('has a section per feature and a demo for each runnable one', () => {
    render(<WhatsNew />);
    expect(screen.getAllByRole('heading', { level: 2 })).toHaveLength(4);
    expect(screen.getAllByTestId('whatsnew-demo')).toHaveLength(3);
  });

  it('addLike changes server data and revalidates the page', async () => {
    await addLike();
    await addLike();
    expect(getLikes()).toBe(2);
    expect(revalidatePath).toHaveBeenCalledWith('/whats-new');
  });

  it('LikeForm renders the count read on the server', async () => {
    await addLike();
    render(<LikeForm />);
    expect(screen.getByTestId('like-count')).toHaveTextContent('1');
    expect(screen.getByRole('button', { name: 'Like this release' })).toBeInTheDocument();
  });

  it('shout validates and answers through useFormState', async () => {
    expect(await shout({ message: null, error: null }, new FormData())).toEqual({ message: null, error: 'Type something first' });
    render(<ShoutForm action={shout} />);
    await userEvent.type(screen.getByLabelText('Something to shout'), 'hello');
    await userEvent.click(screen.getByRole('button', { name: 'Shout on the server' }));
    expect(await screen.findByTestId('shout-result')).toHaveTextContent('HELLO!');
  });

  it('ViewportDemo reads the generated title and theme colour', async () => {
    document.head.innerHTML = '<meta name="theme-color" content="#111827">';
    document.title = "What's new · Next.js 14 tutorial";
    render(<ViewportDemo />);
    await userEvent.click(screen.getByRole('button'));
    expect(screen.getByTestId('document-title')).toHaveTextContent("What's new · Next.js 14 tutorial");
    expect(screen.getByTestId('theme-color')).toHaveTextContent('#111827');
  });
});
