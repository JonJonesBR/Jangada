# Security

*[Português](#segurança)*

## Reporting a vulnerability
Don't open a public issue. Use "Report a vulnerability" in the repository's Security tab (GitHub's private report). Describe the problem, the app version and how to reproduce it.

## What the app stores
- API keys are encrypted by the Android Keystore and never go into files of the repository.
- The "Computer access" panel is on the local network, HTTP by default, protected by a PIN with lockout by address. Use it only on networks you trust.
- The APK is signed only in CI.

## Supported versions
Only the latest stable version gets security fixes.

---

