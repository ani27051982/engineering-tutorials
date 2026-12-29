package main

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/clitest"
	"tutorials/system-design/web-crawler/internal/testsite"
)

func TestDemoCrawlPrintsTheResultAsJSON(t *testing.T) {
	out := clitest.Run(t, main, "-demo")
	var res map[string]any
	if err := json.Unmarshal([]byte(out), &res); err != nil {
		t.Fatalf("output is not JSON: %v\n%s", err, out)
	}
	if !strings.Contains(out, "/about") {
		t.Errorf("the demo crawl did not reach the test site's pages:\n%s", out)
	}
}

func TestSeedCrawlFollowsLinksUpToTheDepth(t *testing.T) {
	site := httptest.NewServer(testsite.New())
	defer site.Close()
	out := clitest.Run(t, main, "-seed", site.URL+"/", "-depth", "1", "-pages", "5", "-delay", "1ms")
	var res map[string]any
	if err := json.Unmarshal([]byte(out), &res); err != nil {
		t.Fatalf("output is not JSON: %v\n%s", err, out)
	}
	if !strings.Contains(out, site.URL) {
		t.Errorf("the result does not mention the seed site:\n%s", out)
	}
}

// -depth was once ignored without a word when the demo site was crawled.
func TestDemoHonoursTheDepthFlag(t *testing.T) {
	for _, args := range [][]string{{"-demo", "-depth", "0"}, {"-demo"}} {
		var res crawler.Result
		if err := json.Unmarshal([]byte(clitest.Run(t, main, args...)), &res); err != nil {
			t.Fatal(err)
		}
		if want := map[int]int{3: 1, 1: 16}[len(args)]; len(res.Pages) != want {
			t.Errorf("%v fetched %d pages, want %d", args, len(res.Pages), want)
		}
	}
}

// TestServeRecordsTheCrawl is the run-all smoke check without os.Exit:
// the demo crawl with metrics, then /status, /healthz and /metrics.
func TestServeRecordsTheCrawl(t *testing.T) {
	site := httptest.NewServer(testsite.New())
	defer site.Close()
	cfg := crawler.Config{Seeds: []string{site.URL + "/"}, MaxDepth: 3, MaxPages: 50, Workers: 4, DefaultDelay: time.Second,
		UserAgent: "TutorialBot/1.0", Fetcher: &crawler.HTTPFetcher{UserAgent: "TutorialBot/1.0"},
		Clock: crawler.NewFakeClock(time.Now())}
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	ctx, cancel := context.WithCancel(context.Background())
	code := make(chan int, 1)
	go func() { code <- serveAndCrawl(ctx, cfg, addr, true) }()
	deadline := time.Now().Add(20 * time.Second)
	for {
		clitest.WaitHTTP(t, base+"/healthz", 20*time.Second)
		if _, body := clitest.Get(t, base+"/status"); strings.Contains(body, `"crawls_finished":1`) {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the crawl was not recorded within 20 s")
		}
		time.Sleep(20 * time.Millisecond)
	}
	if _, metrics := clitest.Get(t, base+"/metrics"); !strings.Contains(metrics, "crawler_fetches_total{status=\"2xx\"} 14\n") {
		t.Errorf("/metrics did not count 14 pages:\n%s", metrics)
	}
	cancel()
	if c := <-code; c != 0 {
		t.Errorf("serveAndCrawl returned %d, want 0", c)
	}
	// A busy address is reported, not ignored.
	busy := httptest.NewServer(nil)
	defer busy.Close()
	if c := serveAndCrawl(context.Background(), cfg, strings.TrimPrefix(busy.URL, "http://"), false); c != 1 {
		t.Errorf("serveAndCrawl on a busy address returned %d, want 1", c)
	}
}
