// Package client talks to a Warpvault server's HTTP API (protocol/PROTOCOL.md section 5).
package client

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/BioHazard786/warpvault/cli/internal/version"
)

var (
	ErrNotFound = errors.New("secret not found (wrong link, or it expired)")
	ErrBurned   = errors.New("secret was already read or destroyed")
	ErrBadLink  = errors.New("invalid warpvault link")
)

// IPLockedError means the sender locked the secret to other IP addresses. Nothing was used up.
type IPLockedError struct{ ClientIP string }

func (e *IPLockedError) Error() string {
	ip := e.ClientIP
	if ip == "" {
		ip = "an unknown address"
	}
	return "this secret only opens from other IP addresses; you are connecting from " + ip +
		". Try from the network the sender expects, or ask them to add your address"
}

// Client provides programmatic access to a Warpvault server.
type Client struct {
	BaseURL   string
	AuthToken string
	HTTP      *http.Client
}

// New creates a Client for the server at baseURL.
func New(baseURL, authToken string) *Client {
	return &Client{
		BaseURL:   strings.TrimRight(baseURL, "/"),
		AuthToken: authToken,
		HTTP:      &http.Client{Timeout: 2 * time.Minute},
	}
}

// CreateResult is the server's answer to an upload.
type CreateResult struct {
	ID          string    `json:"id"`
	URL         string    `json:"url"`
	DeleteURL   string    `json:"delete_url"`
	DeleteToken string    `json:"delete_token"`
	SizeBytes   int64     `json:"size_bytes"`
	CreatedAt   time.Time `json:"created_at"`
	ExpiresAt   time.Time `json:"expires_at"`
	Burn        bool      `json:"burn"`      // has a view limit; destroyed on its last view
	MaxViews    int       `json:"max_views"` // 0 when only the expiry limits it
	IPLocked    bool      `json:"ip_locked"`
}

// CreateOptions are the limits a sender can put on a secret.
type CreateOptions struct {
	Expiry string   // "burn" or one of the server's allowed durations
	Views  int      // view limit; 0 = none
	IPs    []string // addresses or CIDR ranges allowed to open it; empty = anyone with the link
}

func (c *Client) do(ctx context.Context, method, path string, body []byte) (*http.Response, error) {
	var r io.Reader
	if body != nil {
		r = bytes.NewReader(body)
	}
	req, err := http.NewRequestWithContext(ctx, method, c.BaseURL+path, r)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "warpvault-cli/"+version.Version)
	req.Header.Set("Accept", "application/json")
	if c.AuthToken != "" {
		req.Header.Set("X-Auth-Token", c.AuthToken)
	}
	resp, err := c.HTTP.Do(req)
	if err != nil {
		return nil, fmt.Errorf("cannot reach %s: %w", c.BaseURL, err)
	}
	return resp, nil
}

// serverError turns a non-success response into an error carrying the server's {"error"} text.
func serverError(resp *http.Response) error {
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
	var e struct {
		Error string `json:"error"`
	}
	msg := strings.TrimSpace(string(b))
	if json.Unmarshal(b, &e) == nil && e.Error != "" {
		msg = e.Error
	}
	return fmt.Errorf("server error (%d): %s", resp.StatusCode, msg)
}

// Info is the server's public description (GET /api/info).
type Info struct {
	Service      string `json:"service"`
	Version      string `json:"version"`
	AuthRequired bool   `json:"auth_required"`
	ClientIP     string `json:"client_ip"` // this machine's address as the server sees it
}

// Info fetches the server's description and checks that it really is a Warpvault server.
func (c *Client) Info(ctx context.Context) (*Info, error) {
	resp, err := c.do(ctx, http.MethodGet, "/api/info", nil)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("%s answered %d for /api/info: is it a Warpvault server?", c.BaseURL, resp.StatusCode)
	}
	var info Info
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&info); err != nil || info.Service != "Warpvault" {
		return nil, fmt.Errorf("%s is not a Warpvault server", c.BaseURL)
	}
	return &info, nil
}

// Create uploads an encrypted blob.
func (c *Client) Create(ctx context.Context, blob []byte, opts CreateOptions) (*CreateResult, error) {
	q := url.Values{}
	if opts.Expiry != "" {
		q.Set("expiry", opts.Expiry)
	}
	if opts.Views > 0 {
		q.Set("views", strconv.Itoa(opts.Views))
	}
	if len(opts.IPs) > 0 {
		q.Set("ip", strings.Join(opts.IPs, ","))
	}
	path := "/api/vault"
	if len(q) > 0 {
		path += "?" + q.Encode()
	}
	resp, err := c.do(ctx, http.MethodPost, path, blob)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusCreated {
		if resp.StatusCode == http.StatusUnauthorized {
			return nil, errors.New("the server requires an upload token (use --auth or WARPVAULT_AUTH_TOKEN)")
		}
		return nil, serverError(resp)
	}
	var res CreateResult
	if err := json.NewDecoder(resp.Body).Decode(&res); err != nil {
		return nil, fmt.Errorf("unexpected server response: %w", err)
	}
	return &res, nil
}

// Open downloads the blob. For burn-after-reading secrets this destroys the server copy, so callers
// must keep the returned bytes until they are done decrypting.
func (c *Client) Open(ctx context.Context, id string) ([]byte, error) {
	resp, err := c.do(ctx, http.MethodPost, "/api/vault/"+url.PathEscape(id)+"/open", nil)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	switch resp.StatusCode {
	case http.StatusOK:
		return io.ReadAll(resp.Body)
	case http.StatusNotFound:
		return nil, ErrNotFound
	case http.StatusGone:
		return nil, ErrBurned
	case http.StatusForbidden:
		var body struct {
			IPLocked bool   `json:"ip_locked"`
			ClientIP string `json:"client_ip"`
		}
		b, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
		if json.Unmarshal(b, &body) == nil && body.IPLocked {
			return nil, &IPLockedError{ClientIP: body.ClientIP}
		}
		return nil, fmt.Errorf("server error (403): %s", strings.TrimSpace(string(b)))
	}
	return nil, serverError(resp)
}

// Delete destroys a secret early with the delete token from Create. Already gone counts as success.
func (c *Client) Delete(ctx context.Context, id, deleteToken string) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodDelete, c.BaseURL+"/api/vault/"+url.PathEscape(id), nil)
	if err != nil {
		return err
	}
	req.Header.Set("X-Delete-Token", deleteToken)
	req.Header.Set("User-Agent", "warpvault-cli/"+version.Version)
	resp, err := c.HTTP.Do(req)
	if err != nil {
		return fmt.Errorf("cannot reach %s: %w", c.BaseURL, err)
	}
	defer resp.Body.Close()
	if resp.StatusCode/100 != 2 && resp.StatusCode != http.StatusNotFound && resp.StatusCode != http.StatusGone {
		return serverError(resp)
	}
	return nil
}

// ParseLink splits a share link into server base URL, secret id and key.
// "https://vault.example.com/v/a8X2mP9z#KEY" -> ("https://vault.example.com", "a8X2mP9z", "KEY").
func ParseLink(raw string) (server, id, key string, err error) {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil {
		return "", "", "", fmt.Errorf("%w: %v", ErrBadLink, err)
	}
	if u.Scheme == "" || u.Host == "" {
		return "", "", "", fmt.Errorf("%w: expected https://host/v/<id>#<key>", ErrBadLink)
	}
	parts := strings.Split(strings.Trim(u.Path, "/"), "/")
	if len(parts) != 2 || parts[0] != "v" || parts[1] == "" {
		return "", "", "", fmt.Errorf("%w: path must be /v/<id>", ErrBadLink)
	}
	return u.Scheme + "://" + u.Host, parts[1], u.Fragment, nil
}
