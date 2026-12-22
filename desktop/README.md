# Praxis Chess for Windows

Work in progress: the parts that turn Praxis into an installable Windows app.

| File | What it does |
|---|---|
| `runtimes.json` | The bundled PostgreSQL, Stockfish and Java, pinned by version and SHA-256 |
| `scripts/fetch-runtimes.ps1` | Downloads and trims them into `build/runtimes` (`-List` shows sizes first) |
| `scripts/build-jar.ps1` | Builds the app from the last commit, so local configuration cannot get in |
| `scripts/poc.ps1` | Runs Praxis from those parts alone and checks it |
| `shell/` | The window (Tauri 2, Rust): starts and stops PostgreSQL and Java, loading and error screens, tray, close dialog |
| `scripts/stage.ps1` | Builds the window and puts the program folder together in `build/stage`, as the installer will |
| `scripts/check-backups.ps1` | Checks the desktop backups against a real PostgreSQL, and a snapshot both ways with Docker |
| `scripts/check-ai.ps1` | Checks "Set up AI" for real: this PC's own Ollama, then a PC with none (downloads 5.6 GB into `build/`, deleted after) |
| `scripts/build-installer.ps1` | Builds the per-user installer from the staged folder (Tauri NSIS; `shell/tauri.installer.json`, `shell/installer/`) |
| `scripts/check-secrets.ps1` | Fails if a configuration, key or planted marker is in what is shipped, JARs included |
| `scripts/check-installer.ps1` | Silent install, start, update over a running copy, uninstall: the data must survive |
| `TESTING.md` | The clean-PC test, step by step |
| `../.github/workflows/desktop.yml` | Builds and tests all of it on a Windows runner; a version tag adds the installer to the release |
| `scripts/check-window.ps1` | Starts the staged app with test data and checks start, second start, `--quit`, a restore through Settings, a crash and odd folder names |

`build/` and `shell/target/` are never committed. The scripts need Node.js and Git; the window needs Rust.
