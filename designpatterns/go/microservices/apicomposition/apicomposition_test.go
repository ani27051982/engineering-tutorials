// Unit tests for apicomposition.go in the apicomposition package.
//
// Author: Animesh Kumar Dubey

package apicomposition_test

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/microservices/apicomposition"
)

var errDown = errors.New("timed out")

// fakeServices implements all three downstream interfaces; services named in
// failing return errDown, and every call is logged.
type fakeServices struct {
	failing map[string]bool
	recs    []string
	calls   []string
}

func (f *fakeServices) GetUser(id string) (apicomposition.User, error) {
	f.calls = append(f.calls, "users")
	if f.failing["users"] {
		return apicomposition.User{}, errDown
	}
	return apicomposition.User{ID: id, Name: "Ada"}, nil
}

func (f *fakeServices) GetOrder(id string) (apicomposition.Order, error) {
	f.calls = append(f.calls, "orders")
	if f.failing["orders"] || id != "o-1" {
		return apicomposition.Order{}, errDown
	}
	return apicomposition.Order{ID: "o-1", UserID: "u-1", Items: []apicomposition.OrderLine{
		{SKU: "book", Quantity: 2, UnitPriceCents: 1500}, {SKU: "pen", Quantity: 1, UnitPriceCents: 250}}}, nil
}

func (f *fakeServices) Recommend(string) ([]string, error) {
	f.calls = append(f.calls, "recommendations")
	if f.failing["recommendations"] {
		return nil, errDown
	}
	return f.recs, nil
}

func compose(f *fakeServices, orderID string) (apicomposition.OrderDetails, error) {
	return apicomposition.NewOrderDetailsComposer(f, f, f).GetOrderDetails("u-1", orderID)
}

func TestComposesAllThreeParts(t *testing.T) {
	d, err := compose(&fakeServices{recs: []string{"lamp", "desk"}}, "o-1")
	if err != nil {
		t.Fatal(err)
	}
	if d.UserName != "Ada" || d.TotalCents != 3250 || d.ItemCount != 3 ||
		!reflect.DeepEqual(d.Recommendations, []string{"lamp", "desk"}) || len(d.Errors) != 0 {
		t.Fatalf("got %+v", d)
	}
}

func TestOptionalFailureGivesAPartialResponse(t *testing.T) {
	d, err := compose(&fakeServices{failing: map[string]bool{"recommendations": true}}, "o-1")
	if err != nil {
		t.Fatal(err)
	}
	if d.Recommendations != nil || !reflect.DeepEqual(d.Errors, []string{"recommendations"}) || d.TotalCents != 3250 {
		t.Fatalf("got %+v", d)
	}
}

func TestRequiredFailureFailsButEveryPartIsCalled(t *testing.T) {
	f := &fakeServices{failing: map[string]bool{"users": true, "recommendations": true}}
	_, err := compose(f, "o-1")
	var ce *apicomposition.CompositionError
	if !errors.As(err, &ce) || ce.Part != "user" || !errors.Is(err, errDown) {
		t.Fatalf("got %v", err)
	}
	if !reflect.DeepEqual(f.calls, []string{"users", "orders", "recommendations"}) {
		t.Fatalf("calls %v", f.calls)
	}
}

func TestUnknownOrderIsARequiredFailure(t *testing.T) {
	_, err := compose(&fakeServices{}, "o-404")
	var ce *apicomposition.CompositionError
	if !errors.As(err, &ce) || ce.Part != "order" {
		t.Fatalf("got %v", err)
	}
}

func TestEmptyRecommendationsAreASuccess(t *testing.T) {
	d, err := compose(&fakeServices{recs: nil}, "o-1")
	if err != nil {
		t.Fatal(err)
	}
	// Non-nil and empty: "nothing to recommend", not "the part failed".
	if d.Recommendations == nil || len(d.Recommendations) != 0 || len(d.Errors) != 0 {
		t.Fatalf("got %#v", d)
	}
}

func TestGenericComposerKeepsPartOrderAndMessages(t *testing.T) {
	c := apicomposition.NewComposer()
	_ = c.AddPart("b", false, func() (any, error) { return nil, errors.New("b down") })
	_ = c.AddPart("a", false, func() (any, error) { return nil, errors.New("a down") })
	_ = c.AddPart("c", true, func() (any, error) { return 3, nil })
	comp, err := c.Compose()
	if err != nil {
		t.Fatal(err)
	}
	want := []apicomposition.PartFailure{{Part: "b", Message: "b down"}, {Part: "a", Message: "a down"}}
	if !reflect.DeepEqual(comp.Errors, want) || !reflect.DeepEqual(comp.Values, map[string]any{"c": 3}) {
		t.Fatalf("got %+v", comp)
	}
}

func TestDuplicatePartNamesAreRejected(t *testing.T) {
	c := apicomposition.NewComposer()
	_ = c.AddPart("a", true, func() (any, error) { return 1, nil })
	if err := c.AddPart("a", false, func() (any, error) { return 2, nil }); !errors.Is(err, apicomposition.ErrDuplicatePart) {
		t.Fatalf("got %v", err)
	}
}

func TestComposerWithNoPartsIsEmpty(t *testing.T) {
	comp, err := apicomposition.NewComposer().Compose()
	if err != nil || len(comp.Values) != 0 || len(comp.Errors) != 0 {
		t.Fatalf("got %+v %v", comp, err)
	}
}
