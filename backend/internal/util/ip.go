package util

import (
	"fmt"
	"net"
	"net/http"
	"net/netip"
	"strings"
)

// ClientIP returns the caller's address (ported from Warpdrop). X-Forwarded-For counts only when the
// direct peer is a trusted proxy, and is walked right to left: the first hop that isn't a trusted proxy
// is the client. Hops to its left were written by the client and may be forged. Behind Cloudflare this
// skips its edge too, as long as its ranges are trusted.
func ClientIP(r *http.Request, trusted []netip.Prefix) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	isTrusted := func(ip string) bool {
		a, err := netip.ParseAddr(ip)
		if err != nil {
			return false
		}
		for _, p := range trusted {
			if p.Contains(a.Unmap()) {
				return true
			}
		}
		return false
	}
	if !isTrusted(host) {
		return host
	}
	hops := strings.Split(strings.Join(r.Header.Values("X-Forwarded-For"), ","), ",")
	for i := len(hops) - 1; i >= 0; i-- {
		if h := strings.TrimSpace(hops[i]); h != "" && !isTrusted(h) {
			return h
		}
	}
	return host
}

// MaxAllowedIPs caps how many addresses or ranges one secret can be locked to.
const MaxAllowedIPs = 16

// ParseAllowedIPs turns "203.0.113.7, 10.0.0.0/8, 2001:db8::/32" into its canonical comma-joined
// form. Bare addresses become single-host prefixes. Empty input means no lock.
func ParseAllowedIPs(s string) (string, error) {
	var out []string
	for _, part := range strings.Split(s, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		var p netip.Prefix
		if strings.Contains(part, "/") {
			pp, err := netip.ParsePrefix(part)
			if err != nil {
				return "", fmt.Errorf("invalid IP range %q", part)
			}
			p = pp
		} else {
			a, err := netip.ParseAddr(part)
			if err != nil || a.Zone() != "" {
				return "", fmt.Errorf("invalid IP address %q", part)
			}
			a = a.Unmap()
			p = netip.PrefixFrom(a, a.BitLen())
		}
		if p.Addr().Is4In6() {
			p = netip.PrefixFrom(p.Addr().Unmap(), max(p.Bits()-96, 0))
		}
		out = append(out, p.Masked().String())
	}
	if len(out) > MaxAllowedIPs {
		return "", fmt.Errorf("at most %d IP addresses or ranges", MaxAllowedIPs)
	}
	return strings.Join(out, ","), nil
}

// IPAllowed reports whether ip falls in the canonical list from ParseAllowedIPs. An empty list allows everyone.
func IPAllowed(list, ip string) bool {
	if list == "" {
		return true
	}
	a, err := netip.ParseAddr(ip)
	if err != nil {
		return false
	}
	a = a.Unmap()
	for _, s := range strings.Split(list, ",") {
		if p, err := netip.ParsePrefix(s); err == nil && p.Contains(a) {
			return true
		}
	}
	return false
}
