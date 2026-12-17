/**
 * Simple card component that the dynamic component demo creates at run time,
 * displaying its creation index.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component } from '@angular/core';

/**
 * The component the dynamic-creation demo instantiates. It is an ordinary
 * declared component: since Ivy, dynamically created components no longer
 * need to be listed in `entryComponents`.
 */
@Component({
  selector: 'app-greeting-card',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<p class="card" data-testid="greeting-card">Card {{ index }}, created at run time</p>`,
})
export class GreetingCardComponent {
  /** Set by the code that creates the card, before its first render. */
  index = 0;
}
