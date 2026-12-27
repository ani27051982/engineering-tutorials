// Package prototype shows the Prototype pattern: new objects are made by
// copying a fully configured example ("prototype") instead of building them
// from scratch, and a Registry hands out copies of named prototypes.
//
// The whole lesson is in Clone: a Document holds slices, a map and pointers
// to Sections. Copying the struct (`d2 := *d`) copies only the slice/map
// headers and the pointers, so both documents would share the same
// underlying data and editing the "copy" would silently edit the template.
// Clone therefore copies every level (a deep copy).
//
// Author: Animesh Kumar Dubey
package prototype

import (
	"errors"
	"fmt"
	"slices"
	"sort"
)

// ErrUnknownPrototype is returned by Registry.Create for an unregistered name.
var ErrUnknownPrototype = errors.New("prototype: unknown prototype")

// Section is one titled part of a document.
type Section struct {
	Heading    string
	Paragraphs []string
}

// Document is a mutable, nested value worth cloning.
type Document struct {
	Title    string
	Tags     []string
	Metadata map[string]string
	Sections []*Section
}

// Clone returns a deep copy: no slice, map or pointer is shared with d, so
// mutating the copy can never change d (and vice versa).
// Cost: O(total size of the document).
func (d *Document) Clone() *Document {
	if d == nil {
		return nil
	}
	c := &Document{
		Title: d.Title,
		// slices.Clone copies into a new backing array and keeps nil nil and
		// empty empty; append([]string(nil), d.Tags...) would turn empty into nil.
		Tags: slices.Clone(d.Tags),
	}
	if d.Metadata != nil {
		c.Metadata = make(map[string]string, len(d.Metadata))
		for k, v := range d.Metadata {
			c.Metadata[k] = v
		}
	}
	if d.Sections != nil {
		c.Sections = make([]*Section, len(d.Sections))
		for i, s := range d.Sections {
			if s == nil {
				continue
			}
			c.Sections[i] = &Section{
				Heading:    s.Heading,
				Paragraphs: slices.Clone(s.Paragraphs),
			}
		}
	}
	return c
}

// AddSection appends a section with the given heading and a copy of the
// paragraphs: called as AddSection(h, list...), the parameter is the caller's
// own slice, not a copy of it.
func (d *Document) AddSection(heading string, paragraphs ...string) {
	d.Sections = append(d.Sections, &Section{Heading: heading, Paragraphs: slices.Clone(paragraphs)})
}

// Registry stores named prototypes and returns clones of them. The stored
// prototype is itself a private clone, so the caller who registered it
// cannot change the template afterwards by keeping a reference.
type Registry struct {
	protos map[string]*Document
}

// NewRegistry returns an empty registry.
func NewRegistry() *Registry {
	return &Registry{protos: make(map[string]*Document)}
}

// Register stores a private copy of proto under name (replacing any old one).
func (r *Registry) Register(name string, proto *Document) {
	r.protos[name] = proto.Clone()
}

// Create returns a fresh deep copy of the named prototype.
func (r *Registry) Create(name string) (*Document, error) {
	p, ok := r.protos[name]
	if !ok {
		return nil, fmt.Errorf("%w: %q", ErrUnknownPrototype, name)
	}
	return p.Clone(), nil
}

// Names lists registered prototype names in ascending order.
func (r *Registry) Names() []string {
	names := make([]string, 0, len(r.protos))
	for n := range r.protos {
		names = append(names, n)
	}
	sort.Strings(names)
	return names
}
