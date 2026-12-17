//! # Service Discovery
//!
//! Services find each other's *current* addresses at run time instead of
//! reading them from configuration.
//!
//! * Every running instance **registers** with a [`ServiceRegistry`]
//!   (service name, instance id, address) and then sends **heartbeats**.
//! * An instance whose last heartbeat is `ttl_ms` old *or older* is
//!   **expired**: it is no longer returned, and [`ServiceRegistry::evict_expired`]
//!   removes it. A crashed instance never deregisters, so the TTL is what
//!   removes it.
//! * A client-side [`DiscoveryClient`] asks the registry for the healthy
//!   instances and spreads calls over them with **round robin** (client-side
//!   discovery; with server-side discovery a load balancer does the lookup).
//!
//! Behaviour matches `designpatterns/fixtures/regression/servicediscovery.json`.
//! Time comes from an injected [`Clock`], so tests move time by hand.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::{BTreeMap, HashMap};
use std::fmt;
use std::rc::Rc;

pub use crate::microservices::circuitbreaker::{Clock, ManualClock};

/// Why a registry or client operation failed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DiscoveryError {
    /// A blank name or address, or a TTL below 1 ms.
    InvalidArgument(String),
    /// No instance of the service is registered at all.
    UnknownService(String),
    /// Instances are registered, but every one of them has expired.
    NoHealthyInstance(String),
    /// A heartbeat for an instance that is not (or no longer) registered.
    UnknownInstance(String),
}

impl fmt::Display for DiscoveryError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            DiscoveryError::InvalidArgument(m) => write!(f, "invalid argument: {m}"),
            DiscoveryError::UnknownService(s) => write!(f, "no instance of {s} is registered"),
            DiscoveryError::NoHealthyInstance(s) => write!(f, "every instance of {s} has expired"),
            DiscoveryError::UnknownInstance(m) => write!(f, "unknown instance: {m}"),
        }
    }
}

impl std::error::Error for DiscoveryError {}

/// One running copy of a service, as the registry knows it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServiceInstance {
    /// Logical service name, e.g. `"orders"`.
    pub service: String,
    /// Unique per service, e.g. `"orders-7f3a"`.
    pub instance_id: String,
    /// Where to send requests, e.g. `"10.0.0.7:8080"`.
    pub address: String,
    /// Clock reading of the last registration or heartbeat.
    pub last_heartbeat_ms: u64,
}

/// Holds registrations and decides which instances are healthy.
///
/// ```
/// use designpatterns::microservices::servicediscovery::{ManualClock, ServiceRegistry};
/// let clock = ManualClock::new(0);
/// let mut registry = ServiceRegistry::new(1_000, clock.clone()).unwrap();
/// registry.register("orders", "o-1", "10.0.0.1:8080").unwrap();
/// clock.advance(1_000); // no heartbeat for a whole TTL
/// assert!(registry.healthy_instances("orders").is_err());
/// ```
#[derive(Debug)]
pub struct ServiceRegistry<C: Clock> {
    ttl_ms: u64,
    clock: C,
    // Keyed by (service, instance id); a BTreeMap keeps each service's
    // instances sorted by id, which is the order the contract returns them in.
    instances: BTreeMap<(String, String), ServiceInstance>,
}

impl<C: Clock> ServiceRegistry<C> {
    /// An empty registry. `ttl_ms` is how long an instance stays healthy
    /// after its last heartbeat; it must be at least 1.
    pub fn new(ttl_ms: u64, clock: C) -> Result<Self, DiscoveryError> {
        if ttl_ms < 1 {
            return Err(DiscoveryError::InvalidArgument(
                "ttl_ms must be >= 1".into(),
            ));
        }
        Ok(ServiceRegistry {
            ttl_ms,
            clock,
            instances: BTreeMap::new(),
        })
    }

    // ">=": at exactly ttl_ms the instance is already gone. Picking one side
    // of the boundary (and testing it) keeps the six languages in agreement.
    fn expired(&self, instance: &ServiceInstance, now: u64) -> bool {
        now.saturating_sub(instance.last_heartbeat_ms) >= self.ttl_ms
    }

    fn key(service: &str, instance_id: &str) -> (String, String) {
        (service.to_string(), instance_id.to_string())
    }

    /// Registers an instance. Registering the same `(service, instance_id)`
    /// again replaces the address and counts as a heartbeat; that is how an
    /// expired instance comes back.
    pub fn register(
        &mut self,
        service: &str,
        instance_id: &str,
        address: &str,
    ) -> Result<(), DiscoveryError> {
        if service.trim().is_empty() || instance_id.trim().is_empty() || address.trim().is_empty() {
            return Err(DiscoveryError::InvalidArgument(
                "service, instance id and address must not be blank".into(),
            ));
        }
        let instance = ServiceInstance {
            service: service.to_string(),
            instance_id: instance_id.to_string(),
            address: address.to_string(),
            last_heartbeat_ms: self.clock.now_ms(),
        };
        self.instances
            .insert(Self::key(service, instance_id), instance);
        Ok(())
    }

    /// Refreshes an instance's lease. An unknown instance is an error. An
    /// instance that has already expired is removed and the heartbeat is an
    /// error too: quietly reviving it would hide that callers were already
    /// told it was gone. It must register again.
    pub fn heartbeat(&mut self, service: &str, instance_id: &str) -> Result<(), DiscoveryError> {
        let now = self.clock.now_ms();
        let key = Self::key(service, instance_id);
        let expired = match self.instances.get(&key) {
            None => {
                return Err(DiscoveryError::UnknownInstance(format!(
                    "{service}/{instance_id} is not registered"
                )))
            }
            Some(instance) => self.expired(instance, now),
        };
        if expired {
            self.instances.remove(&key);
            return Err(DiscoveryError::UnknownInstance(format!(
                "{service}/{instance_id} expired; register again"
            )));
        }
        if let Some(instance) = self.instances.get_mut(&key) {
            instance.last_heartbeat_ms = now;
        }
        Ok(())
    }

    /// Removes an instance (graceful shutdown). Returns whether it was
    /// registered; idempotent, so a shutdown hook may run twice.
    pub fn deregister(&mut self, service: &str, instance_id: &str) -> bool {
        self.instances
            .remove(&Self::key(service, instance_id))
            .is_some()
    }

    /// Removes every expired instance and returns how many were removed.
    pub fn evict_expired(&mut self) -> usize {
        let now = self.clock.now_ms();
        let before = self.instances.len();
        let ttl = self.ttl_ms;
        self.instances
            .retain(|_, i| now.saturating_sub(i.last_heartbeat_ms) < ttl);
        before - self.instances.len()
    }

    /// The healthy instances of `service`, sorted by instance id. Expired
    /// instances are never returned, even before `evict_expired` runs.
    ///
    /// Errors: [`DiscoveryError::UnknownService`] when nothing is registered
    /// for the service, [`DiscoveryError::NoHealthyInstance`] when every
    /// registered instance has expired. Telling the two apart helps operators:
    /// a typo in a service name is not an outage.
    pub fn healthy_instances(&self, service: &str) -> Result<Vec<ServiceInstance>, DiscoveryError> {
        let now = self.clock.now_ms();
        let mut known = 0;
        let mut healthy = Vec::new();
        for instance in self.instances.values().filter(|i| i.service == service) {
            known += 1;
            if !self.expired(instance, now) {
                healthy.push(instance.clone());
            }
        }
        if known == 0 {
            return Err(DiscoveryError::UnknownService(service.to_string()));
        }
        if healthy.is_empty() {
            return Err(DiscoveryError::NoHealthyInstance(service.to_string()));
        }
        Ok(healthy)
    }
}

/// Client-side load balancing over a shared registry: round robin across the
/// healthy instances of each service.
///
/// The registry is shared (`Rc<RefCell<..>>`) because instances keep
/// registering and heartbeating while clients look them up.
///
/// ```
/// use std::{cell::RefCell, rc::Rc};
/// use designpatterns::microservices::servicediscovery::*;
/// let registry = Rc::new(RefCell::new(ServiceRegistry::new(1_000, ManualClock::new(0)).unwrap()));
/// registry.borrow_mut().register("orders", "o-1", "a:80").unwrap();
/// registry.borrow_mut().register("orders", "o-2", "b:80").unwrap();
/// let mut client = DiscoveryClient::new(Rc::clone(&registry));
/// assert_eq!(client.next_instance("orders").unwrap().address, "a:80");
/// assert_eq!(client.next_instance("orders").unwrap().address, "b:80");
/// assert_eq!(client.next_instance("orders").unwrap().address, "a:80");
/// ```
#[derive(Debug)]
pub struct DiscoveryClient<C: Clock> {
    registry: Rc<RefCell<ServiceRegistry<C>>>,
    // One counter per service, so traffic to one service does not skew
    // another's rotation.
    counters: HashMap<String, usize>,
}

impl<C: Clock> DiscoveryClient<C> {
    /// A client over `registry`.
    pub fn new(registry: Rc<RefCell<ServiceRegistry<C>>>) -> Self {
        DiscoveryClient {
            registry,
            counters: HashMap::new(),
        }
    }

    /// The next healthy instance of `service`, round robin. The counter is
    /// taken modulo the *current* healthy list, so it stays in range while
    /// instances come and go; a failed lookup does not move it.
    pub fn next_instance(&mut self, service: &str) -> Result<ServiceInstance, DiscoveryError> {
        let healthy = self.registry.borrow().healthy_instances(service)?;
        let counter = self.counters.entry(service.to_string()).or_insert(0);
        let chosen = healthy[*counter % healthy.len()].clone();
        *counter += 1;
        Ok(chosen)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn setup(ttl: u64) -> (ManualClock, Rc<RefCell<ServiceRegistry<ManualClock>>>) {
        let clock = ManualClock::new(0);
        let registry = ServiceRegistry::new(ttl, clock.clone()).unwrap();
        (clock, Rc::new(RefCell::new(registry)))
    }

    fn ids(instances: &[ServiceInstance]) -> Vec<&str> {
        instances.iter().map(|i| i.instance_id.as_str()).collect()
    }

    #[test]
    fn healthy_instances_are_sorted_by_id() {
        let (_, reg) = setup(1_000);
        reg.borrow_mut().register("orders", "o-2", "b").unwrap();
        reg.borrow_mut().register("orders", "o-1", "a").unwrap();
        reg.borrow_mut().register("users", "u-1", "c").unwrap();
        assert_eq!(
            ids(&reg.borrow().healthy_instances("orders").unwrap()),
            ["o-1", "o-2"]
        );
    }

    #[test]
    fn instance_expires_at_exactly_the_ttl() {
        let (clock, reg) = setup(1_000);
        reg.borrow_mut().register("orders", "o-1", "a").unwrap();
        clock.set(999);
        assert!(reg.borrow().healthy_instances("orders").is_ok());
        clock.set(1_000);
        assert_eq!(
            reg.borrow().healthy_instances("orders"),
            Err(DiscoveryError::NoHealthyInstance("orders".into()))
        );
    }

    #[test]
    fn heartbeat_extends_the_lease() {
        let (clock, reg) = setup(1_000);
        reg.borrow_mut().register("orders", "o-1", "a").unwrap();
        clock.set(900);
        reg.borrow_mut().heartbeat("orders", "o-1").unwrap();
        clock.set(1_899);
        assert_eq!(
            reg.borrow().healthy_instances("orders").unwrap()[0].last_heartbeat_ms,
            900
        );
    }

    #[test]
    fn late_heartbeat_is_rejected_and_removes_the_instance() {
        let (clock, reg) = setup(500);
        reg.borrow_mut().register("users", "u-1", "a").unwrap();
        clock.set(500);
        assert!(matches!(
            reg.borrow_mut().heartbeat("users", "u-1"),
            Err(DiscoveryError::UnknownInstance(_))
        ));
        assert!(matches!(
            reg.borrow().healthy_instances("users"),
            Err(DiscoveryError::UnknownService(_))
        ));
        // Registering again brings it back with the new address.
        reg.borrow_mut().register("users", "u-1", "z").unwrap();
        assert_eq!(
            reg.borrow().healthy_instances("users").unwrap()[0].address,
            "z"
        );
    }

    #[test]
    fn heartbeat_for_unknown_instance_is_an_error() {
        let (_, reg) = setup(500);
        assert!(matches!(
            reg.borrow_mut().heartbeat("users", "u-9"),
            Err(DiscoveryError::UnknownInstance(_))
        ));
    }

    #[test]
    fn deregister_is_idempotent() {
        let (_, reg) = setup(500);
        reg.borrow_mut().register("users", "u-1", "a").unwrap();
        assert!(reg.borrow_mut().deregister("users", "u-1"));
        assert!(!reg.borrow_mut().deregister("users", "u-1"));
    }

    #[test]
    fn evict_expired_counts_removed_instances() {
        let (clock, reg) = setup(100);
        reg.borrow_mut().register("a", "1", "x").unwrap();
        reg.borrow_mut().register("a", "2", "y").unwrap();
        clock.set(50);
        reg.borrow_mut().register("b", "1", "z").unwrap();
        clock.set(100);
        assert_eq!(reg.borrow_mut().evict_expired(), 2);
        assert_eq!(reg.borrow_mut().evict_expired(), 0);
        assert!(matches!(
            reg.borrow().healthy_instances("a"),
            Err(DiscoveryError::UnknownService(_))
        ));
    }

    #[test]
    fn blank_arguments_and_zero_ttl_are_rejected() {
        assert!(ServiceRegistry::new(0, ManualClock::new(0)).is_err());
        let (_, reg) = setup(100);
        for (s, i, a) in [("", "1", "x"), ("a", " ", "x"), ("a", "1", "")] {
            assert!(matches!(
                reg.borrow_mut().register(s, i, a),
                Err(DiscoveryError::InvalidArgument(_))
            ));
        }
    }

    #[test]
    fn round_robin_counters_are_per_service() {
        let (_, reg) = setup(100);
        for (s, i) in [("a", "1"), ("a", "2"), ("b", "1"), ("b", "2")] {
            reg.borrow_mut().register(s, i, &format!("{s}{i}")).unwrap();
        }
        let mut client = DiscoveryClient::new(Rc::clone(&reg));
        let picks: Vec<String> = ["a", "b", "a", "b", "a"]
            .iter()
            .map(|s| client.next_instance(s).unwrap().address)
            .collect();
        assert_eq!(picks, ["a1", "b1", "a2", "b2", "a1"]);
    }

    #[test]
    fn failed_lookup_does_not_move_the_counter() {
        let (clock, reg) = setup(100);
        reg.borrow_mut().register("a", "1", "x").unwrap();
        reg.borrow_mut().register("a", "2", "y").unwrap();
        let mut client = DiscoveryClient::new(Rc::clone(&reg));
        assert_eq!(client.next_instance("a").unwrap().address, "x");
        clock.set(100);
        assert!(client.next_instance("a").is_err());
        reg.borrow_mut().register("a", "1", "x").unwrap();
        reg.borrow_mut().register("a", "2", "y").unwrap();
        assert_eq!(client.next_instance("a").unwrap().address, "y");
    }

    #[test]
    fn unknown_service_is_an_error_for_the_client() {
        let (_, reg) = setup(100);
        let mut client = DiscoveryClient::new(reg);
        assert_eq!(
            client.next_instance("payments"),
            Err(DiscoveryError::UnknownService("payments".into()))
        );
    }
}
