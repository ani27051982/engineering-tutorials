// Package servicediscovery shows the Service Discovery pattern: callers find
// the address of a healthy service instance at call time instead of
// hard-coding it.
//
//   - Every instance registers with a Registry (service name, instance id,
//     address) and then sends heartbeats.
//   - An instance whose last heartbeat is TTL old or older is expired: it is
//     no longer returned, and EvictExpired removes it. A crashed instance
//     never deregisters, so the TTL is what removes it.
//   - A client-side Client spreads calls over the healthy instances with
//     round robin.
//
// The clock is injected so tests are deterministic. Behaviour matches
// fixtures/regression/servicediscovery.json.
//
// Author: Animesh Kumar Dubey
package servicediscovery

import (
	"errors"
	"fmt"
	"sort"
	"strings"
	"sync"
	"time"
)

// Sentinel errors; wrapped with %w, so test them with errors.Is.
var (
	// ErrUnknownService: no instance of the service is registered at all.
	ErrUnknownService = errors.New("servicediscovery: unknown service")
	// ErrNoHealthyInstance: the service has instances but all have expired.
	ErrNoHealthyInstance = errors.New("servicediscovery: no healthy instance")
	// ErrUnknownInstance: a heartbeat named an instance that is not (or no
	// longer) registered.
	ErrUnknownInstance = errors.New("servicediscovery: unknown instance")
	// ErrInvalidArgument: a blank name or address, or a TTL below 1 ms.
	ErrInvalidArgument = errors.New("servicediscovery: invalid argument")
)

// Instance is one running copy of a service, as the registry knows it.
type Instance struct {
	Service       string
	InstanceID    string
	Address       string
	LastHeartbeat time.Time
}

type key struct{ service, id string }

// Registry holds registrations and decides which instances are healthy.
// It is safe for concurrent use: real instances register and heartbeat
// concurrently.
type Registry struct {
	mu        sync.Mutex
	ttl       time.Duration
	now       func() time.Time
	instances map[key]Instance
}

// NewRegistry returns an empty registry. ttl must be at least 1 ms.
func NewRegistry(ttl time.Duration, now func() time.Time) (*Registry, error) {
	if ttl < time.Millisecond || now == nil {
		return nil, fmt.Errorf("%w: ttl must be >= 1ms and a clock is required", ErrInvalidArgument)
	}
	return &Registry{ttl: ttl, now: now, instances: make(map[key]Instance)}, nil
}

// expired uses ">=": at exactly the TTL the instance is already gone, in
// every language of this repo.
func (r *Registry) expired(in Instance, now time.Time) bool {
	return now.Sub(in.LastHeartbeat) >= r.ttl
}

// Register adds an instance, or re-registers it with a new address.
// Re-registering counts as a heartbeat, which is how an expired instance
// comes back.
func (r *Registry) Register(service, instanceID, address string) error {
	if strings.TrimSpace(service) == "" || strings.TrimSpace(instanceID) == "" || strings.TrimSpace(address) == "" {
		return fmt.Errorf("%w: service, instance id and address must not be blank", ErrInvalidArgument)
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	r.instances[key{service, instanceID}] = Instance{service, instanceID, address, r.now()}
	return nil
}

// Heartbeat refreshes an instance's lease. An instance that has already
// expired is removed and ErrUnknownInstance is returned: it must register
// again (quietly reviving it would hide that callers were told it was gone).
func (r *Registry) Heartbeat(service, instanceID string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	k := key{service, instanceID}
	in, ok := r.instances[k]
	now := r.now()
	if !ok {
		return fmt.Errorf("%w: %s/%s is not registered", ErrUnknownInstance, service, instanceID)
	}
	if r.expired(in, now) {
		delete(r.instances, k)
		return fmt.Errorf("%w: %s/%s expired; register again", ErrUnknownInstance, service, instanceID)
	}
	in.LastHeartbeat = now
	r.instances[k] = in
	return nil
}

// Deregister removes an instance (graceful shutdown) and reports whether it
// was registered. It is idempotent.
func (r *Registry) Deregister(service, instanceID string) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	k := key{service, instanceID}
	_, ok := r.instances[k]
	delete(r.instances, k)
	return ok
}

// EvictExpired removes every expired instance and returns how many.
func (r *Registry) EvictExpired() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	now := r.now()
	removed := 0
	for k, in := range r.instances { // deleting during range is allowed in Go
		if r.expired(in, now) {
			delete(r.instances, k)
			removed++
		}
	}
	return removed
}

// HealthyInstances returns the healthy instances of service sorted by
// instance id. Sorting matters: Go randomises map iteration order, and round
// robin must be deterministic and identical in every language.
func (r *Registry) HealthyInstances(service string) ([]Instance, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	now := r.now()
	known := false
	var healthy []Instance
	for k, in := range r.instances {
		if k.service != service {
			continue
		}
		known = true
		if !r.expired(in, now) {
			healthy = append(healthy, in)
		}
	}
	if !known {
		return nil, fmt.Errorf("%w: %q", ErrUnknownService, service)
	}
	if len(healthy) == 0 {
		return nil, fmt.Errorf("%w: every instance of %q has expired", ErrNoHealthyInstance, service)
	}
	sort.Slice(healthy, func(i, j int) bool { return healthy[i].InstanceID < healthy[j].InstanceID })
	return healthy, nil
}

// Client is client-side load balancing: round robin over the healthy
// instances, with one counter per service. Safe for concurrent use.
type Client struct {
	registry *Registry
	mu       sync.Mutex
	counters map[string]uint64
}

// NewClient returns a client that reads from registry.
func NewClient(registry *Registry) *Client {
	return &Client{registry: registry, counters: make(map[string]uint64)}
}

// NextInstance picks the next healthy instance of service. The index is
// counter % len(healthy) against the current healthy list, so it stays valid
// when instances come and go; the counter only moves on success.
func (c *Client) NextInstance(service string) (Instance, error) {
	healthy, err := c.registry.HealthyInstances(service)
	if err != nil {
		return Instance{}, err
	}
	c.mu.Lock()
	n := c.counters[service]
	c.counters[service] = n + 1
	c.mu.Unlock()
	return healthy[n%uint64(len(healthy))], nil
}
