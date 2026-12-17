// Command crawl runs the crawler from the command line and prints the result
// as JSON.
//
//	go run ./cmd/crawl -seed https://example.com/ -depth 2 -pages 50
//	go run ./cmd/crawl -demo        # crawl the built-in test site
//
// With -demo the test site is served on 127.0.0.1 (a random port) and crawled
// over real HTTP, but on a simulated clock: robots.txt asks for a 2 s crawl
// delay, and the printed at_ms values show that delay without the command
// actually waiting 30 s.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"net/http/httptest"
	"os"
	"os/signal"
	"time"

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/testsite"
)

func main() {
	seed := flag.String("seed", "", "URL to start from")
	depth := flag.Int("depth", 2, "maximum link depth from the seed")
	pages := flag.Int("pages", 50, "maximum pages to fetch")
	workers := flag.Int("workers", 4, "concurrent fetches")
	delay := flag.Duration("delay", time.Second, "delay between requests to one host when robots.txt sets none")
	ua := flag.String("ua", "TutorialBot/1.0", "User-Agent (also used to pick robots.txt rules)")
	demo := flag.Bool("demo", false, "crawl the built-in test site on 127.0.0.1 with a simulated clock")
	flag.Parse()

	cfg := crawler.Config{MaxDepth: *depth, MaxPages: *pages, Workers: *workers, DefaultDelay: *delay, UserAgent: *ua,
		Fetcher: &crawler.HTTPFetcher{UserAgent: *ua}}
	if *demo {
		srv := httptest.NewServer(testsite.New())
		defer srv.Close()
		cfg.Seeds = []string{srv.URL + "/"}
		cfg.MaxDepth = 3
		cfg.Clock = crawler.NewFakeClock(time.Now())
	} else if *seed != "" {
		cfg.Seeds = []string{*seed}
	} else {
		fmt.Fprintln(os.Stderr, "usage: crawl -seed URL [-depth N] [-pages N] | crawl -demo")
		os.Exit(2)
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()
	res, err := crawler.Crawl(ctx, cfg)
	if err != nil && res == nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	enc := json.NewEncoder(os.Stdout)
	enc.SetIndent("", "  ")
	_ = enc.Encode(res)
}
