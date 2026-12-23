# Troubleshooting

*[Português](SOLUCAO-DE-PROBLEMAS.md)*

- **proot / EACCES when opening Linux:** the app has to run from its own folder (targetSdk 28, on purpose). Reinstall Linux in Settings; if it persists, report your phone model and Android version.
- **apt or network without DNS:** switch from Wi-Fi to mobile data (or the other way around) and try again; the app updates DNS when the network changes.
- **Codex sandbox fails:** there is no kernel sandbox inside proot; use the agent's mode without a sandbox.
- **Error 137 / "Killed":** Android stopped the agent. It can be low memory or, on Android 12 or newer, the limit of 32 processes across all apps. Close other jobs or apps and run it again; if it keeps happening, see how to lift the limit in Settings › Advanced › Process limit.
- **Broken Debian:** in Settings, make the complete backup with a password (it doesn't depend on Debian), use **Reinstall and keep my projects** and restore the backup to bring logins and conversations back.
- **The app closes when opening:** after two times in a row, a recovery screen shows up. It saves your projects, resets the settings and copies the error so you can report it.
