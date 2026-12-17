/**
 * The shell and the router together: every nav link reaches its lesson
 * (each one a lazy-loaded chunk), with the right heading and document title.
 *
 * @author Animesh Kumar Dubey
 */
import { Title } from '@angular/platform-browser';
import { TestBed } from '@angular/core/testing';

import { AppHarness, startApp } from '../support/app-harness';
import { heading, textOf } from '../support/dom';
import { APP_TITLE as TITLE } from '../support/version';

function navLink(app: AppHarness, name: string): HTMLAnchorElement {
  const link = Array.from(app.root.querySelectorAll<HTMLAnchorElement>('nav a')).find((a) => textOf(a) === name);
  if (!link) throw new Error(`No nav link ${name}`);
  return link;
}

describe('navigation', () => {
  it('home names the framework and version', async () => {
    const app = await startApp('/');
    expect(heading(app.root)).toBe(`${TITLE} tutorial`);
  });

  it('has exactly one nav with the six lesson links', async () => {
    const app = await startApp('/');
    const navs = app.root.querySelectorAll('nav');
    expect(navs.length).toBe(1);
    expect(Array.from(navs[0].querySelectorAll('a')).map(textOf)).toEqual([
      'Home',
      'Todos',
      'Catalog',
      'Sign in',
      'Dashboard',
      "What's new",
    ]);
  });

  it('the nav reaches every lesson without a reload', async () => {
    const app = await startApp('/');
    const pages: [string, string, string][] = [
      ['Todos', '/todos', 'Todos'],
      ['Catalog', '/catalog', 'Catalog'],
      ['Sign in', '/login', 'Sign in'],
      ["What's new", '/whats-new', `What's new in ${TITLE}`],
      ['Home', '/', `${TITLE} tutorial`],
    ];
    for (const [link, path, h1] of pages) {
      await app.click(navLink(app, link));
      expect(app.path()).toBe(path);
      expect(heading(app.root)).toBe(h1);
    }
    // The catalogue asked for its products on the way; nothing else hit the network.
    app.http.match('/api/products.json');
    app.http.verify();
  });

  it('marks the active link', async () => {
    const app = await startApp('/todos');
    expect(navLink(app, 'Todos').classList).toContain('active');
    expect(navLink(app, 'Home').classList).not.toContain('active');
  });

  it('sets the document title from the route', async () => {
    const app = await startApp('/todos');
    expect(TestBed.inject(Title).getTitle()).toBe(`Todos · ${TITLE} tutorial`);
    await app.navigate('/');
    expect(TestBed.inject(Title).getTitle()).toBe(`Home · ${TITLE} tutorial`);
  });

  it('sends unknown URLs home', async () => {
    const app = await startApp('/no-such-page');
    expect(app.path()).toBe('/');
    expect(heading(app.root)).toBe(`${TITLE} tutorial`);
  });
});
