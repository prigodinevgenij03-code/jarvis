# Security Policy

Jarvis can read your screen and act on your phone, so security matters a lot here.

## Data protection

The app uses the Android Keystore to keep a non-exportable AES key for AES-GCM encryption. The app encrypts API credentials, cloud voice credentials, the local-runtime key, personal notes, app tips, memory text, app aliases, task descriptions and replay labels before writing them to preferences or SQLite. Existing plaintext records from earlier versions are migrated when those stores are next opened. The crash report file is encrypted; common API-token and password formats are redacted before a report is presented for sharing.

This is field-level encryption, not SQLCipher or whole-database encryption: table structure and non-sensitive metadata remain in Android app-private storage. Protect the device itself with Android's screen lock and keep its OS updated. If the Keystore key becomes unavailable or data fails authentication, the app fails closed and may require credentials to be entered again; it must not print or fall back to plaintext.

Auto and Online modes send accessible screen text to the selected AI provider. Screenshots are opt-in. Hindi and Russian speech recognition use Android/Google online recognition and may send audio to that provider. Offline mode avoids cloud model processing, but Russian offline speech recognition is not supported yet.

## Reporting a vulnerability

**Please don't open a public issue for security problems.**

Report it privately through [GitHub's private vulnerability reporting](../../security/advisories/new) (Security tab → *Report a vulnerability*), or email **judejulius12@gmail.com**.

Please include:
- what the problem is and what an attacker could do with it
- steps to reproduce, and the Android version and phone model
- any ideas you have for a fix

You'll get a reply within a week. Once a fix is released, we'll credit you, unless you'd rather stay anonymous.

## What counts

Examples of things we want to hear about:

- **Prompt injection:** text on a web page, message or notification that makes Jarvis take actions the user didn't ask for, especially ones that get past the safety rules (payments, deletions, security settings, sending messages).
- API keys or other data leaking out of the app's private storage, logs or crash reports.
- Model downloads being tampered with or unpacked outside their folder.
- Other apps being able to trigger Jarvis's service or actions.

## Supported versions

Only the latest release gets security fixes.
