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
// With -serve the crawl also records metrics and JSON logs, and a status
// server answers on -addr (default 127.0.0.1:18016) until Ctrl-C:
//
//	go run ./cmd/crawl -serve            # the demo crawl, then keep serving
//	curl http://127.0.0.1:18016/metrics  # Prometheus text format
//	curl http://127.0.0.1:18016/status   # crawls finished and the last stats
//	curl http://127.0.0.1:18016/healthz
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/signal"
	"time"

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/testsite"
)

func main() {
	seed := flag.String("seed", "", "URL to start from")
	depth := flag.Int("depth", 2, "maximum link depth from the seed (the demo uses 3 unless this is given)")
	pages := flag.Int("pages", 50, "maximum pages to fetch")
	workers := flag.Int("workers", 4, "concurrent fetches")
	delay := flag.Duration("delay", time.Second, "delay between requests to one host when robots.txt sets none")
	ua := flag.String("ua", "TutorialBot/1.0", "User-Agent (also used to pick robots.txt rules)")
	demo := flag.Bool("demo", false, "crawl the built-in test site on 127.0.0.1 with a simulated clock")
	serve := flag.Bool("serve", false, "record metrics and serve /metrics, /status and /healthz on -addr until Ctrl-C (implies -demo without -seed)")
	addr := flag.String("addr", "127.0.0.1:18016", "status server address for -serve")
	quiet := flag.Bool("quiet", false, "with -serve: no JSON logs and no result on stdout")
	flag.Parse()
	depthGiven := false
	flag.Visit(func(f *flag.Flag) { depthGiven = depthGiven || f.Name == "depth" })
	if *serve && *seed == "" {
		*demo = true
	}

	cfg := crawler.Config{MaxDepth: *depth, MaxPages: *pages, Workers: *workers, DefaultDelay: *delay, UserAgent: *ua,
		Fetcher: &crawler.HTTPFetcher{UserAgent: *ua}}
	if *demo {
		srv := httptest.NewServer(testsite.New())
		defer srv.Close()
		cfg.Seeds = []string{srv.URL + "/"}
		if !depthGiven {
			cfg.MaxDepth = 3
		}
		cfg.CrawlID = "demo"
		cfg.Clock = crawler.NewFakeClock(time.Now())
	} else if *seed != "" {
		cfg.Seeds = []string{*seed}
	} else {
		fmt.Fprintln(os.Stderr, "usage: crawl -seed URL [-depth N] [-pages N] | crawl -demo")
		os.Exit(2)
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()
	if *serve {
		os.Exit(serveAndCrawl(ctx, cfg, *addr, *quiet))
	}
	res, err := crawler.Crawl(ctx, cfg)
	if err != nil && res == nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	enc := json.NewEncoder(os.Stdout)
	enc.SetIndent("", "  ")
	_ = enc.Encode(res)
}

// serveAndCrawl starts the status server, runs the crawl with metrics and
// logs, records it, and serves until ctx is cancelled.
func serveAndCrawl(ctx context.Context, cfg crawler.Config, addr string, quiet bool) int {
	var logOut io.Writer = os.Stderr
	if quiet {
		logOut = io.Discard
	}
	logger := slog.New(slog.NewJSONHandler(logOut, nil))
	m := crawler.NewCrawlMetrics()
	status := crawler.NewStatusServer(m, logger)
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	srv := &http.Server{Handler: status, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second,
		WriteTimeout: 30 * time.Second, IdleTimeout: 2 * time.Minute}
	done := make(chan error, 1)
	go func() { done <- srv.Serve(ln) }()
	fmt.Fprintf(os.Stderr, "status server on http://%s (/metrics, /status, /healthz); Ctrl-C to stop\n", addr)

	cfg.Metrics, cfg.Logger = m, logger
	res, err := crawler.Crawl(ctx, cfg)
	if res != nil {
		status.Record(res.Stats)
		if !quiet {
			enc := json.NewEncoder(os.Stdout)
			enc.SetIndent("", "  ")
			_ = enc.Encode(res.Stats)
		}
	}
	if err != nil && !errors.Is(err, context.Canceled) {
		fmt.Fprintln(os.Stderr, err)
	}
	select {
	case <-ctx.Done():
	case err := <-done:
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	shut, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_ = srv.Shutdown(shut)
	return 0
}
