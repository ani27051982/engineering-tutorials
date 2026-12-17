/**
 * Root NgModule that declares the shell and home page, registers the API
 * interceptor and installs the custom title strategy.
 *
 * @author Animesh Kumar Dubey
 */
import { HTTP_INTERCEPTORS, HttpClientModule } from '@angular/common/http';
import { NgModule } from '@angular/core';
import { BrowserModule } from '@angular/platform-browser';
import { TitleStrategy } from '@angular/router';

import { AppRoutingModule } from './app-routing.module';
import { AppComponent } from './app.component';
import { ApiInterceptor } from './core/api.interceptor';
import { TutorialTitleStrategy } from './core/tutorial-title.strategy';
import { HomeComponent } from './home/home.component';
import { SharedModule } from './shared/shared.module';

/**
 * The root NgModule. Angular 14 apps are still NgModule-based; standalone
 * components (developer preview) can be mixed in, as the What's new lesson
 * shows, without changing this module.
 */
@NgModule({
  declarations: [AppComponent, HomeComponent],
  imports: [BrowserModule, HttpClientModule, AppRoutingModule, SharedModule],
  providers: [
    { provide: HTTP_INTERCEPTORS, useClass: ApiInterceptor, multi: true },
    // Replaces the router's default title strategy (which uses `title` as is).
    { provide: TitleStrategy, useClass: TutorialTitleStrategy },
  ],
  bootstrap: [AppComponent],
})
export class AppModule {}
