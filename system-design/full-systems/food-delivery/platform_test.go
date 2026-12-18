// Unit tests for city partitions: routing by id, region failover and
// launching a city.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"errors"
	"testing"
)

func smallPlatform() *Platform {
	p := NewPlatform(PlatformConfig{Engine: DefaultEngineConfig(), Cache: DefaultCacheConfig(), Clock: NewManualClock(Epoch)})
	for _, c := range DefaultCities() {
		c.Restaurants, c.Riders = 20, 10
		p.LaunchCity(c)
	}
	return p
}

func TestRoutingByIDPrefixAndCityName(t *testing.T) {
	p := smallPlatform()
	if e, err := p.EngineFor("bom-r0001"); err != nil || e.Code != "bom" {
		t.Fatal("ids carry their city")
	}
	if _, err := p.EngineFor("xyz-r0001"); !errors.Is(err, ErrNotFound) {
		t.Fatal("unknown city")
	}
	if e, err := p.EngineByName("delhi"); err != nil || e.Code != "del" {
		t.Fatal("by name, any case")
	}
	if got := p.Codes(); len(got) != 3 {
		t.Fatalf("codes %v", got)
	}
}

func TestRegionFailover(t *testing.T) {
	p := smallPlatform()
	p.SetRegion("south", false)
	if _, err := p.Engine("blr"); !errors.Is(err, ErrRegionDown) {
		t.Fatal("blr lives in south")
	}
	if _, err := p.Engine("bom"); err != nil {
		t.Fatal("other cities keep working")
	}
	if moved := p.Failover("south"); len(moved) != 1 || moved[0] != "blr" {
		t.Fatalf("moved %v", moved)
	}
	e, err := p.Engine("blr")
	if err != nil || e.Riders.Count() != 0 {
		t.Fatal("serving from the standby, rider positions rebuilt from pings")
	}
	p.SetRegion("west", false)
	if moved := p.Failover("west"); len(moved) != 0 {
		t.Fatalf("no standby left that is up: %v", moved)
	}
}

func TestLaunchCityLeavesOthersAlone(t *testing.T) {
	p := smallPlatform()
	before := p.Partitions()
	e := p.LaunchCity(CitySpec{Name: "Pune", Code: "pnq", Center: Point{Lat: 18.5204, Lng: 73.8567}, Region: "west", Standby: "south",
		Restaurants: 15, Riders: 5, Seed: 21})
	after := p.Partitions()
	if len(after) != len(before)+1 || e.Code != "pnq" || len(p.SortedRestaurants("pnq")) != 15 {
		t.Fatal("launched")
	}
	for i := range before {
		if before[i] != after[i] {
			t.Fatal("existing partitions unchanged")
		}
	}
}
