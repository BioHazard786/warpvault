# Warpvault for Android

A native Kotlin + Jetpack Compose app (Material 3 Expressive, Material You and AMOLED themes, Google Sans Flex).
Secrets are encrypted and decrypted on the phone with the platform's own crypto: `vault/Vault.kt` is the third
implementation of [the protocol](../../protocol/PROTOCOL.md), next to the web app's and the CLI's, and the unit
tests hold it to the same `protocol/fixtures/vectors.json`. There is no Go core and no NDK.

```
app/src/main/kotlin/info/warplabs/warpvault/
  vault/          blob format (Vault.kt) and HTTP API (Api.kt)
  AppController   all app state, including the only copy of a burned secret while it is open
  ui/             Compose screens: Create, Open, Settings
```

## Build

```bash
android sdk install platforms/android-37.2      # once
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest :app:lintDebug
```

Release signing: put `storeFile`, `storePassword`, `keyAlias`, `keyPassword` in `local.properties` (or the same
names as `WARPVAULT_*` env vars). The version comes from the repository's `VERSION` file.

## Try it against a local server

```bash
(cd ../.. && make run)                          # :8080
adb reverse tcp:8080 tcp:8080                   # the phone reaches the laptop as 127.0.0.1:8080
```
Then Settings → Server → `http://127.0.0.1:8080`. Plain HTTP is allowed only for loopback; other servers need HTTPS.

## Notes

- **Share links open the app** only when the server serves `/.well-known/assetlinks.json`: set
  `WARPVAULT_ANDROID_CERT_SHA256` to the fingerprint of the key that signs the APK. The manifest verifies
  `vault.warplabs.info`; a self-hosted domain needs its own build (links can still be pasted or scanned).
- Opening a link only reads metadata. A burn-after-reading secret is downloaded (and destroyed) on **Reveal**, and
  the app keeps the ciphertext in memory so a wrong passphrase can be retried.
- Screens showing a secret or a share link are excluded from screenshots and the recents thumbnail; copies are
  marked sensitive; app data is excluded from backup and device transfer.
- History (share links with their keys, and delete tokens) is stored unencrypted in the app's private storage.
- Icons are Material Symbols Rounded (Apache 2.0) saved as vector drawables, so the app needs no icon library.
