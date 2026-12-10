# Warpvault

For the production password you were about to paste into Slack. Share a secret as a link that works once, then burns. It's encrypted on your device, and the server stores ciphertext it can't read. Not won't. Can't.

Part of the Warp family: [warplabs.info](https://warplabs.info).

## Get it

| Where       | How                                                                                                                                  |
| ----------- | ------------------------------------------------------------------------------------------------------------------------------------ |
| **Web**     | [vault.warplabs.info](https://vault.warplabs.info). Paste, click, send the link.                                                     |
| **CLI**     | `curl -fsSL vault.warplabs.info/install.sh \| bash`                                                                                  |
|             | Windows: `scoop bucket add biohazard786 https://github.com/BioHazard786/scoop-bucket.git && scoop install biohazard786/warpvault`     |
|             | macOS: `brew tap BioHazard786/tap && brew install --cask warpvault`                                                                  |
| **Android** | `.apk` from the [latest release](https://github.com/BioHazard786/warpvault/releases/latest). Share → Warpvault from any app, and links open in it. |

## Use it

**In a browser:** paste a password, an API key, a `.env` file or a private key, pick how long it lives, send the link. The first person to open it reads it, and then it's gone.

**In a terminal:**

```bash
echo "sk_live_999888777" | warpvault                    # burns after one read
warpvault send -f ~/.ssh/id_ed25519 --expiry 12h        # a file, kept for 12 hours
warpvault send -p "the staging database password"       # also needs a passphrase (asked without echo)
warpvault send --ip me --views 3 -e 24h "vpn config"      # opens only from your network, at most 3 times
warpvault send -f ./deploy-keys                          # a folder goes as one zip

warpvault get "https://vault.warplabs.info/v/a8X2mP9z#KEY"                   # text to stdout
warpvault get "https://vault.warplabs.info/v/a8X2mP9z#KEY" -o ./id_ed25519   # files to disk
```

Mix and match freely: send from the CLI, open on your phone, whatever. They all speak the same protocol.

## Why trust it

- **The key never reaches the server.** It lives in the link's `#fragment`, which browsers don't send. The server gets AES-256-GCM ciphertext, so it can't read it and can't tamper with it unnoticed either.
- **Burn after reading is the default.** Opening a secret deletes it from disk and database in the same step.
- **Read it N times, not just once.** Pick a view limit and the last view shreds it. Your history shows whether it was opened yet.
- **Lock it to a network.** List the IP addresses or ranges (office, VPN) that may open it; anyone else is refused before a view is used up. The server enforces it on top of the encryption, so it narrows who can use a leaked link, but you're trusting the server to check.
- **Optional passphrase.** It's mixed into the key (PBKDF2, 600k rounds), so a leaked link alone opens nothing. Send it over a different channel than the link.
- **Link previews can't burn it.** Slack, Discord and iMessage love to open links. Opening a secret is a `POST` behind a *Reveal* button, so the bots get nothing.
- **Typos are free.** A wrong passphrase doesn't cost you the secret: the ciphertext stays in the tab (or the app) and you just try again.
- **The format is written down.** [PROTOCOL.md](protocol/PROTOCOL.md) is the spec, and the web app, the CLI and the Android app are all tested against the same vectors.

The fine print: anyone with the full link can open the secret. That's not a bug, that's sharing.

## Things it won't do

- Over 25 MB: it's a vault, not a file host. Try [WarpDrop](https://github.com/BioHazard786/warpdrop).
- Keep anything longer than 72 hours. Even unopened burn-after-reading secrets go then. (Both limits are settings when you self-host.)
- Bring back a lost link. The key was only ever in the link, so neither can we.
- Hide metadata: the server sees sizes, timing and the uploader's IP. Not contents.
- Protect you from a malicious host in the browser: whoever serves the page serves the code that decrypts. Don't trust the host? Use the CLI or the app.

## Self-host

```bash
curl -O https://raw.githubusercontent.com/BioHazard786/warpvault/main/docker-compose.yml
curl -o .env https://raw.githubusercontent.com/BioHazard786/warpvault/main/deploy/production.env.example
docker compose up -d     # set WARPVAULT_BASE_URL in .env first
```

One small container with SQLite inside, put any reverse proxy in front. The CLI installed from your server already points at it; installed some other way, point it there once: `warpvault config set server https://your.domain`. Everything else is in [DEPLOY.md](DEPLOY.md).

## Hack on it

`backend/` Go server · `web/` React app · `cli/` Go CLI · `apps/android/` Kotlin app · `protocol/` the [spec](protocol/PROTOCOL.md) everyone has to obey.

`make dev-web` for the UI with hot reload, `make run` for the whole thing, `make test` for every test. CI runs the rest; see [.github/workflows/ci.yml](.github/workflows/ci.yml). Releasing: bump [`VERSION`](VERSION), add the Android changelog under `apps/android/fastlane/metadata/android/en-US/changelogs/`, push the `v<VERSION>` tag, go make tea. One version for everything.

Found a hole? Please don't open an issue: [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE). Self-host it, share secrets, let them burn.
