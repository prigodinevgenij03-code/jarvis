# Release signing

The tagged release workflow publishes two ARM64 APKs:

- `Jarvis-<tag>-arm64-v8a.apk` — regular install, Qwen is downloaded when needed.
- `Jarvis-<tag>-arm64-v8a-preloaded.apk` — Qwen is bundled in the APK.

Both APKs are signed with the same permanent release keystore. The workflow refuses to publish unless the signer matches the configured SHA-256 fingerprint and both APKs are non-debuggable.

## Configure GitHub Actions

In **Repository Settings → Secrets and variables → Actions**, add these repository secrets:

- `KEYSTORE_BASE64` — the release `.jks`/PKCS#12 keystore encoded as one Base64 string.
- `KEYSTORE_PASSWORD` — keystore password.
- `KEY_ALIAS` — signing key alias.
- `KEY_PASSWORD` — private-key password.

Add this repository variable:

- `RELEASE_SIGNER_SHA256` — SHA-256 certificate digest for the signing key, 64 hexadecimal characters, without colons.

For a Linux machine, encode a keystore without adding line breaks:

```bash
base64 -w0 release.jks
```

On macOS:

```bash
base64 < release.jks | tr -d '\\n'
```

To obtain the expected signer fingerprint from an APK that must remain updatable, run:

```bash
apksigner verify --print-certs path/to/installed-version.apk
```

Copy the value shown as `Signer #1 certificate SHA-256 digest` into `RELEASE_SIGNER_SHA256`. The keystore configured in GitHub must be the matching private key, not merely a certificate with the same subject name.

## Important: preserve the existing installation

Android only accepts an in-place update when the new APK is signed by the same certificate as the installed app. A signing certificate is public information; its private key cannot be reconstructed from an APK.

Pull-request debug builds use the runner's debug key and are for fresh test installs. Do not uninstall an existing Jarvis installation just to install a differently signed debug APK: uninstalling removes its private app data. If the original signing keystore is unavailable, keep the old installation until its data has been safely exported or you have explicitly decided to perform a clean install.

Never commit the keystore or passwords to the repository, and do not post them in issues or chat messages.
