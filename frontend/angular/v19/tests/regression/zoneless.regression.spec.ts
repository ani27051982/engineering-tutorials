/**
 * Named regression: the app must stay zoneless.
 *
 * If zone.js crept back in (a polyfill, an import, a test setup), state
 * changed outside signals would start rendering again "by accident" and the
 * tests would stop proving that the app works without zone.js.
 *
 * @author Animesh Kumar Dubey
 */
import { NgZone } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { readFileSync } from 'fs';
import { resolve } from 'path';

import { appConfig } from '../../src/app/app.config';

describe('regression: zoneless app', () => {
  it('zone.js is not loaded in the tests', () => {
    expect((globalThis as { Zone?: unknown }).Zone).toBeUndefined();
  });

  it('the app config runs without a real NgZone', () => {
    TestBed.configureTestingModule({ providers: appConfig.providers });
    expect(TestBed.inject(NgZone).constructor.name).toBe('NoopNgZone');
  });

  it('the build loads no zone.js polyfill', () => {
    const angularJson = JSON.parse(readFileSync(resolve(process.cwd(), 'angular.json'), 'utf8'));
    expect(angularJson.projects['angular-v19'].architect.build.options.polyfills).toEqual([]);
  });
});
