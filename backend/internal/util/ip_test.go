package util

import (
	"net/http/httptest"
	"net/netip"
	"testing"
)

// Ported from Warpdrop's TestClientIP, plus the Cloudflare chain production runs behind.
func TestClientIP(t *testing.T) {
	trusted := []netip.Prefix{netip.MustParsePrefix("10.0.0.0/8")}
	// loopback + Docker bridge (the default) + one Cloudflare range
	prod := []netip.Prefix{
		netip.MustParsePrefix("127.0.0.1/32"), netip.MustParsePrefix("172.16.0.0/12"), netip.MustParsePrefix("172.64.0.0/13"),
	}
	cases := []struct {
		name, remote, xff, realIP, want string
		trusted                         []netip.Prefix
	}{
		{"no trusted proxies ignores XFF", "1.2.3.4:5", "9.9.9.9", "", "1.2.3.4", nil},
		{"untrusted peer ignores XFF", "1.2.3.4:5", "9.9.9.9", "", "1.2.3.4", trusted},
		{"trusted peer uses XFF", "10.0.0.1:5", "9.9.9.9", "", "9.9.9.9", trusted},
		{"spoofed left hops ignored", "10.0.0.1:5", "6.6.6.6, 9.9.9.9", "", "9.9.9.9", trusted},
		{"chain of trusted proxies", "10.0.0.1:5", "9.9.9.9, 10.0.0.2", "", "9.9.9.9", trusted},
		{"trusted peer without header", "10.0.0.1:5", "", "", "10.0.0.1", trusted},
		{"X-Real-IP is never believed", "10.0.0.1:5", "9.9.9.9", "6.6.6.6", "9.9.9.9", trusted},
		// visitor -> Cloudflare edge -> Caddy (trusts CF, appends the edge) -> Docker bridge -> app
		{"cloudflare chain", "172.18.0.1:5", "203.0.113.7, 172.71.122.119", "172.71.122.119", "203.0.113.7", prod},
		{"cloudflare chain, visitor forged XFF", "172.18.0.1:5", "6.6.6.6, 203.0.113.7, 172.71.122.119", "", "203.0.113.7", prod},
		{"origin hit directly, header forged", "198.51.100.9:5", "6.6.6.6", "", "198.51.100.9", prod},
		{"IPv6 visitor", "172.18.0.1:5", "2001:db8::7, 172.71.122.119", "", "2001:db8::7", prod},
	}
	for _, c := range cases {
		r := httptest.NewRequest("GET", "/", nil)
		r.RemoteAddr = c.remote
		if c.xff != "" {
			r.Header.Set("X-Forwarded-For", c.xff)
		}
		if c.realIP != "" {
			r.Header.Set("X-Real-IP", c.realIP)
		}
		if got := ClientIP(r, c.trusted); got != c.want {
			t.Errorf("%s: got %s want %s", c.name, got, c.want)
		}
	}
}

func TestParseAllowedIPs(t *testing.T) {
	got, err := ParseAllowedIPs(" 203.0.113.7, 10.1.2.3/8,2001:db8::1/32 , ::ffff:192.0.2.4,")
	want := "203.0.113.7/32,10.0.0.0/8,2001:db8::/32,192.0.2.4/32"
	if err != nil || got != want {
		t.Fatalf("got %q, %v; want %q", got, err, want)
	}
	for _, bad := range []string{"300.1.1.1", "10.0.0.0/40", "example.com", "fe80::1%eth0"} {
		if _, err := ParseAllowedIPs(bad); err == nil {
			t.Errorf("%q: expected an error", bad)
		}
	}
	many := ""
	for i := 0; i <= MaxAllowedIPs; i++ {
		many += "10.0.0.1,"
	}
	if _, err := ParseAllowedIPs(many); err == nil {
		t.Error("expected too-many error")
	}
}

func TestIPAllowed(t *testing.T) {
	list := "203.0.113.7/32,10.0.0.0/8,2001:db8::/32"
	cases := map[string]bool{
		"203.0.113.7": true, "203.0.113.8": false, "10.200.1.1": true, "::ffff:10.0.0.1": true,
		"2001:db8:1::5": true, "2001:db9::1": false, "garbage": false,
	}
	for ip, want := range cases {
		if got := IPAllowed(list, ip); got != want {
			t.Errorf("%s: got %v want %v", ip, got, want)
		}
	}
	if !IPAllowed("", "anything") {
		t.Error("empty list must allow everyone")
	}
}
