/**
 * Root NgModule that declares the shell and home page, imports HttpClientModule
 * and the routes, and registers the API interceptor.
 *
 * @author Animesh Kumar Dubey
 */
import { HTTP_INTERCEPTORS, HttpClientModule } from '@angular/common/http';
import { NgModule } from '@angular/core';
import { BrowserModule } from '@angular/platform-browser';

import { AppRoutingModule } from './app-routing.module';
import { AppComponent } from './app.component';
import { ApiInterceptor } from './core/api.interceptor';
import { HomeComponent } from './home/home.component';
import { SharedModule } from './shared/shared.module';

/**
 * The root NgModule. In Angular 13 every component belongs to exactly one
 * NgModule: AppModule declares the shell and the home page, and each lesson
 * has its own lazy-loaded feature module.
 *
 * HttpClientModule is imported once here so every lazy module shares one
 * HttpClient (and one interceptor chain).
 */
@NgModule({
  declarations: [AppComponent, HomeComponent],
  imports: [BrowserModule, HttpClientModule, AppRoutingModule, SharedModule],
  providers: [{ provide: HTTP_INTERCEPTORS, useClass: ApiInterceptor, multi: true }],
  bootstrap: [AppComponent],
})
export class AppModule {}
