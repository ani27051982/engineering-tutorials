/**
 * Class component holding the React Router 4 route table in a Switch inside the
 * layout, with a private dashboard route.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component } from 'react';
import { Route, Switch } from 'react-router-dom';
import { LoginPage } from '../auth/LoginPage';
import { PrivateRoute } from '../auth/PrivateRoute';
import { CatalogPage } from '../catalog/CatalogPage';
import { DashboardPage } from '../dashboard/DashboardPage';
import { TodosPage } from '../todos/TodosPage';
import { WhatsNewPage } from '../whats-new/WhatsNewPage';
import { HomePage } from './HomePage';
import { Layout } from './Layout';
import { NotFoundPage } from './NotFoundPage';

/**
 * The route table, React Router 4 style: `<Switch>` renders the first
 * matching `<Route>`; `exact` stops "/" from matching every path. A route
 * names its page with `component={...}`, and the page receives `history`,
 * `location` and `match` as props.
 *
 * No router here: main.tsx wraps this in `<BrowserRouter>`, tests in a
 * `<MemoryRouter>`.
 */
export class App extends Component<{}, {}> {
  render() {
    return (
      <Layout>
        <Switch>
          <Route exact path="/" component={HomePage} />
          <Route path="/todos" component={TodosPage} />
          <Route path="/catalog" component={CatalogPage} />
          <Route path="/login" component={LoginPage} />
          <PrivateRoute path="/dashboard" component={DashboardPage} />
          <Route path="/whats-new" component={WhatsNewPage} />
          <Route component={NotFoundPage} />
        </Switch>
      </Layout>
    );
  }
}
