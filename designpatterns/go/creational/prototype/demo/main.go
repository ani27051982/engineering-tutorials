// Command demo runs the Prototype lesson and prints each step.
//
// It registers a fully set-up incident template, creates two documents from
// it and edits them, then shows that the template is untouched because Clone
// copies every level (slices, map and the Sections behind pointers). It also
// shows what a shallow struct copy would have done, and the unknown-name
// error.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./creational/prototype/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/creational/prototype"
)

func main() {
	fmt.Println("== Prototype ==")
	template := &prototype.Document{
		Title:    "Incident report",
		Tags:     []string{"incident"},
		Metadata: map[string]string{"severity": "tbd"},
	}
	template.AddSection("Timeline", "detected", "mitigated")

	reg := prototype.NewRegistry()
	reg.Register("incident", template)
	fmt.Printf("Register(incident); Names() -> %v\n", reg.Names())

	doc, _ := reg.Create("incident")
	doc.Title = "DB outage"
	doc.Tags = append(doc.Tags, "database")
	doc.Metadata["severity"] = "high"
	doc.Sections[0].Paragraphs[0] = "detected at 02:10"
	fmt.Printf("Create + edit -> %q tags %v meta %v timeline %v\n",
		doc.Title, doc.Tags, doc.Metadata, doc.Sections[0].Paragraphs)

	fresh, _ := reg.Create("incident")
	fmt.Printf("second Create -> %q tags %v meta %v timeline %v (untouched)\n",
		fresh.Title, fresh.Tags, fresh.Metadata, fresh.Sections[0].Paragraphs)

	// Why Clone exists: a struct copy shares the map and the *Section values,
	// so editing the "copy" silently edits the original.
	shallow := *template
	shallow.Metadata["severity"] = "LEAKED"
	shallow.Sections[0].Heading = "LEAKED"
	fmt.Printf("shallow copy edit -> template meta %v, heading %q (the bug Clone prevents)\n",
		template.Metadata, template.Sections[0].Heading)

	// Edge case: cloning a nil document is safe.
	var none *prototype.Document
	fmt.Printf("(*Document)(nil).Clone() -> %v\n", none.Clone())

	if _, err := reg.Create("postmortem"); err != nil {
		fmt.Printf("Create(postmortem) -> error: %v\n", err)
	}
}
