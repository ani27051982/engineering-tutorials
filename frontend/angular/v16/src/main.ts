/**
 * Entry point. A standalone app: bootstrapApplication() starts the root
 * component with the providers from app.config.ts. There is no AppModule.
 *
 * @author Animesh Kumar Dubey
 */
import { bootstrapApplication } from '@angular/platform-browser';

import { AppComponent } from './app/app.component';
import { appConfig } from './app/app.config';

bootstrapApplication(AppComponent, appConfig).catch((err) => console.error(err));
