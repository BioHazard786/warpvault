# Deploying Warpvault

One container does everything: the web app, the API, the CLI installer and SQLite. You bring a reverse proxy (Caddy or Nginx) for HTTPS.

## The stack

| Service     | Bound to         | What it is                                                                                                                     |
| ----------- | ---------------- | ------------------------------------------------------------------------------------------------------------------------------ |
| `warpvault` | `127.0.0.1:8080` | The app: web UI, `/api/`, `/healthz`, and the CLI installer at `/install.sh` (`curl -fsSL https://your.domain/install.sh \| bash`) |

Nothing binds a public port: a same-host proxy is the only way in. The container runs read-only with every capability dropped; all it writes goes to the `warpvault_data` volume.

## Prerequisites

1. A server with Docker and Docker Compose.
2. A domain pointing at it (browsers only give the page Web Crypto over HTTPS).
3. Caddy or Nginx on the host, serving 443.

## 1. Run it

```bash
mkdir warpvault && cd warpvault
curl -fsSL https://raw.githubusercontent.com/BioHazard786/warpvault/main/docker-compose.yml -o docker-compose.yml
curl -fsSL https://raw.githubusercontent.com/BioHazard786/warpvault/main/deploy/production.env.example -o .env
# set WARPVAULT_BASE_URL in .env to your https:// address
docker compose up -d
curl -s http://127.0.0.1:8080/healthz      # ok
```

To pin a release instead of `latest`, set `WARPVAULT_VERSION=v1.1.0` in `.env`.

To run your own changes, clone the repository and build the image under a local tag: `docker build -t ghcr.io/biohazard786/warpvault:dev . && WARPVAULT_VERSION=dev docker compose up -d`.

## 2. Hook up your proxy

### Caddy

[`deploy/Caddyfile.sample`](deploy/Caddyfile.sample): change the domain, copy it to `/etc/caddy/Caddyfile`, reload Caddy. It gets certificates itself, adds HSTS, and caps request bodies just above the secret size limit. Caddy replaces `X-Forwarded-For` with the client's real address, and the app believes that header only from a trusted proxy (`WARPVAULT_TRUSTED_PROXIES`, which covers this host by default), so nobody can pick their own IP for the rate limiter or an IP-locked secret.

### Anything else

Proxy everything on your domain to `127.0.0.1:8080`, set `X-Forwarded-For` (nginx: `$proxy_add_x_forwarded_for`), and allow request bodies a bit over `WARPVAULT_MAX_SECRET_SIZE_MB`. A proxy on another host must be added to `WARPVAULT_TRUSTED_PROXIES`.

### Behind Cloudflare

Cloudflare's proxy (orange cloud) puts its own edge address in front of yours, so without this every visitor looks like a `104.x` / `172.64-71.x` address: rate limits are shared, and an IP-locked secret is checked against Cloudflare instead of the reader. Trust Cloudflare's ranges in the app, keeping the defaults, so it walks past them to the real client in `X-Forwarded-For`:

```bash
# .env, then `docker compose up -d`. The current list is at https://www.cloudflare.com/ips-v4 and /ips-v6
WARPVAULT_TRUSTED_PROXIES=127.0.0.1,172.16.0.0/12,173.245.48.0/20,103.21.244.0/22,103.22.200.0/22,103.31.4.0/22,141.101.64.0/18,108.162.192.0/18,190.93.240.0/20,188.114.96.0/20,197.234.240.0/22,198.41.128.0/17,162.158.0.0/15,104.16.0.0/13,104.24.0.0/14,172.64.0.0/13,131.0.72.0/22,2400:cb00::/32,2606:4700::/32,2803:f800::/32,2405:b500::/32,2405:8100::/32,2a06:98c0::/29,2c0f:f248::/32
```

Caddy must keep the `X-Forwarded-For` that Cloudflare sends and append to it, which it only does for proxies it trusts. Add this to the top of the Caddyfile:

```
{
	servers {
		trusted_proxies static 173.245.48.0/20 103.21.244.0/22 103.22.200.0/22 103.31.4.0/22 141.101.64.0/18 108.162.192.0/18 190.93.240.0/20 188.114.96.0/20 197.234.240.0/22 198.41.128.0/17 162.158.0.0/15 104.16.0.0/13 104.24.0.0/14 172.64.0.0/13 131.0.72.0/22 2400:cb00::/32 2606:4700::/32 2803:f800::/32 2405:b500::/32 2405:8100::/32 2a06:98c0::/29 2c0f:f248::/32
	}
}
```

Only let Cloudflare (or your proxy) reach the origin, or anyone could forge `X-Forwarded-For`. Check: `curl https://your.domain/api/info` must show your own public address as `client_ip`.

**Leave access logging off.** Delete links (`/d/<token>`) are credentials. The app redacts them from its own logs; your proxy won't.

## 3. Settings

Set them in `.env` (compose passes them to the container). The full list with comments is in [.env.example](.env.example).

| Variable                                                      | Default                                 | What it does                                                                                                                                                             |
| ------------------------------------------------------------- | --------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `WARPVAULT_BASE_URL`                                          | `http://localhost:8080`                 | The public address, used in share and delete links. **Set this.** No trailing slash.                                                                                     |
| `WARPVAULT_TRUSTED_PROXIES`                                   | `127.0.0.1,172.16.0.0/12`               | Peers whose `X-Forwarded-For` is believed, so rate limits and IP locks see real clients. The default covers a proxy on this host. Behind Cloudflare, add its ranges.        |
| `WARPVAULT_AUTH_TOKEN`                                        | empty                                   | If set, creating a secret needs this token (`openssl rand -hex 24`). Opening one never does. For a private instance.                                                    |
| `WARPVAULT_MAX_SECRET_SIZE_MB`                                | `25`                                    | The largest secret. Raise the proxy's body limit with it.                                                                                                                |
| `WARPVAULT_ALLOWED_EXPIRIES`                                  | `burn,1h,12h,24h,72h`                   | Lifetimes the UI offers and the API accepts. An unopened `burn` secret is still deleted after 72 hours.                                                                  |
| `WARPVAULT_DEFAULT_EXPIRY`                                    | `burn`                                  | Used when a client doesn't say.                                                                                                                                          |
| `WARPVAULT_RATE_LIMIT_RPS`, `WARPVAULT_RATE_LIMIT_BURST`      | `10`, `30`                              | Per-IP request rate. Raise them when many people share one address.                                                                                                      |
| `WARPVAULT_ANDROID_CERT_SHA256`, `WARPVAULT_ANDROID_PACKAGE`  | empty, `com.biohazard786.warpvault`     | Signing-certificate SHA-256 fingerprint(s) of the Android app, comma separated. The server then serves `/.well-known/assetlinks.json` so share links open the app instead of the browser. |
| `WARPVAULT_GC_INTERVAL`                                       | `60s`                                   | How often expired secrets are swept.                                                                                                                                     |
| `WARPVAULT_LOG_LEVEL`, `WARPVAULT_LOG_FORMAT`                 | `info`, `text`                          | `debug`/`info`/`warn`/`error`, and `text`/`json`/`logfmt`.                                                                                                               |

### The Android app

The app verifies `vault.warplabs.info` only, so on the public instance set the fingerprint of the release key and links open the app:

```
WARPVAULT_ANDROID_CERT_SHA256=D7:A1:A6:7A:80:14:23:7A:54:FC:94:9E:3B:58:22:98:D0:C3:D0:45:90:24:62:10:64:AF:D0:FB:D7:57:A3:FD
```

On your own domain, links open the app only with your own build of it (change the host in its manifest, sign it, put your fingerprint here). The stock app still works there: paste the link or scan its QR.

## 4. Updating

```bash
docker compose pull && docker compose up -d
```

## Where the data is

The `warpvault_data` volume, mounted at `/data`: `warpvault.db` (SQLite) and `storage/<aa>/<bb>/<id>.enc`, one encrypted blob per secret. A full leak of both yields no plaintext, because the keys were never here. Back it up if you like; there's nothing in it you could read anyway.

## Without Docker

```bash
make build                                                   # the web app, then the server and CLI binaries
./warpvault-server --port 8080 --base-url https://vault.example.com
```

Data goes to `./data` relative to where you start it (the startup log prints the paths).

## Troubleshooting

- **Links say `http://localhost:8080`**: `WARPVAULT_BASE_URL` isn't set.
- **IP-locked secrets refuse everyone, or let everyone in**: the server isn't seeing real client addresses. `curl https://your.domain/api/info` shows `client_ip`; it must be your own address, not the proxy's. Fix `WARPVAULT_TRUSTED_PROXIES` (behind Cloudflare, add its ranges; see "Behind Cloudflare").
- **`429` for everyone**: `WARPVAULT_TRUSTED_PROXIES` doesn't match your proxy (or Cloudflare), so every user looks like the proxy. Or many users really do share one IP: raise the rate limits.
- **Big secrets fail with `413`**: the proxy's body limit is below `WARPVAULT_MAX_SECRET_SIZE_MB`.
- **Links open the browser instead of the Android app**: `curl https://your.domain/.well-known/assetlinks.json` must return JSON, not 404. Then reinstall the app, or run `adb shell pm verify-app-links --re-verify com.biohazard786.warpvault`.
- **`connection refused` from a proxy on another host**: the port binds to `127.0.0.1` only. Change the `ports:` line in `docker-compose.yml` and firewall it so only the proxy can reach it.
- **Logs**: `docker compose logs warpvault`. Keys never reach the server, and delete tokens are redacted.
