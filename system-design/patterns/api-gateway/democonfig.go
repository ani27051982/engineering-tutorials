// The route table used by the demo server, the worked examples and the
// tests: three upstreams (users, orders, catalog) and routes that show path
// and host matching, versioned APIs, per-route timeouts, retries, caching
// and one aggregate route.
//
// Author: Animesh Kumar Dubey

package gateway

// DemoConfig returns version 1 of the demo routes for the given upstream URLs.
func DemoConfig(users, orders, catalog string) Config {
	return Config{
		Version: 1,
		Upstreams: []UpstreamSpec{
			{Name: "users", URL: users, MaxConcurrent: 64},
			{Name: "orders", URL: orders, MaxConcurrent: 32},
			{Name: "catalog", URL: catalog, MaxConcurrent: 64},
		},
		Routes: []RouteSpec{
			{Name: "users-v1", PathPrefix: "/api/v1/users", Methods: []string{"GET", "PUT"}, Upstream: "users", Rewrite: "/users",
				TimeoutMs: 2000, TryTimeoutMs: 800, Retries: 2, CacheTTLMs: 30_000, MaxBodyBytes: 4096},
			{Name: "users-v2", PathPrefix: "/api/v2/users", Methods: []string{"GET", "PUT"}, Upstream: "users", Rewrite: "/v2/users",
				TimeoutMs: 2000, TryTimeoutMs: 800, Retries: 2, CacheTTLMs: 30_000, MaxBodyBytes: 4096},
			// The unversioned path still works but is marked deprecated (it serves v1).
			{Name: "users-legacy", PathPrefix: "/api/users", Methods: []string{"GET"}, Upstream: "users", Rewrite: "/users",
				Deprecated: true, TimeoutMs: 2000, TryTimeoutMs: 800, Retries: 2},
			{Name: "orders", PathPrefix: "/api/v1/orders", Methods: []string{"GET", "POST"}, Upstream: "orders", Rewrite: "/orders",
				TimeoutMs: 2000, TryTimeoutMs: 1000, Retries: 2, MaxBodyBytes: 16 << 10},
			{Name: "catalog", PathPrefix: "/api/v1/catalog", Methods: []string{"GET"}, Upstream: "catalog", Rewrite: "/items",
				Public: true, TimeoutMs: 1000, TryTimeoutMs: 400, Retries: 2, CacheTTLMs: 60_000},
			// Host routing: the shop's own domain serves the catalog at /items.
			{Name: "shop-host", Host: "shop.example.com", PathPrefix: "/items", Methods: []string{"GET"}, Upstream: "catalog",
				Public: true, TimeoutMs: 1000, Retries: 1, CacheTTLMs: 60_000},
			// Any partner subdomain gets the same catalog under /catalog.
			{Name: "partner-host", Host: "*.partners.example.com", PathPrefix: "/catalog", Methods: []string{"GET"}, Upstream: "catalog",
				Rewrite: "/items", TimeoutMs: 1000, Retries: 1},
			// One call, two upstreams, one deadline: the profile page.
			{Name: "profile", PathPrefix: "/api/v1/profile", Methods: []string{"GET"}, TimeoutMs: 300, TryTimeoutMs: 250,
				Aggregate: []PartSpec{
					{Name: "user", Upstream: "users", Path: "/users/{rest}", Required: true},
					{Name: "orders", Upstream: "orders", Path: "/orders?user={rest}"},
				}},
		},
	}
}
