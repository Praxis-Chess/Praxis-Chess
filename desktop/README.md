# Praxis Chess for Windows

Work in progress: the parts that turn Praxis into an installable Windows app.

| File | What it does |
|---|---|
| `runtimes.json` | The bundled PostgreSQL, Stockfish and Java, pinned by version and SHA-256 |
| `scripts/fetch-runtimes.ps1` | Downloads and trims them into `build/runtimes` (`-List` shows sizes first) |
| `scripts/build-jar.ps1` | Builds the app from the last commit, so local configuration cannot get in |
| `scripts/poc.ps1` | Runs Praxis from those parts alone and checks it |

`build/` is never committed. The scripts need Node.js and Git.
