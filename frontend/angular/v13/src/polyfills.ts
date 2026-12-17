/**
 * Polyfills loaded before the app. Angular 13 dropped Internet Explorer 11,
 * so the long list of commented-out IE polyfills the CLI used to generate is
 * gone. The only polyfill left is zone.js, which drives Angular's automatic
 * change detection.
 *
 * @author Animesh Kumar Dubey
 */
import 'zone.js';
