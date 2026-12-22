# Testing the Windows installer on a clean PC

The build machine has Java, Docker, Node and Rust, so it cannot prove the installer works without them. This test can.
About 45 minutes, plus the AI downloads if you test them.

## What you need

- A Windows 10 or 11 PC that has never had Praxis, Java, PostgreSQL or Ollama, ideally a virtual machine:
  Hyper-V's "Quick Create" offers a free Windows development VM, or use Windows Sandbox (Windows Pro).
- The installer and its `.sha256` file, from the GitHub Actions run ("praxis-chess-windows-…" artifact) or the release.
- A Chess.com username with a few games.

## Steps

**1. Download and check**
- [ ] Open PowerShell where the files are and run `Get-FileHash .\Praxis-Chess-<version>-setup.exe`.
      The hash must match the `.sha256` file.
- [ ] Windows SmartScreen warns about an unknown publisher (the beta is not signed yet).
      "More info" → "Run anyway" lets it start. Note the wording you see, for the download page.

**2. Install**
- [ ] No administrator prompt appears.
- [ ] It installs without asking anything a new player could not answer.
- [ ] A Start-menu entry and a desktop shortcut appear, both with the Praxis icon.

**3. First start**
- [ ] The first-run screen appears at once: the mark breathing, "Setting up Praxis on this computer…".
- [ ] Praxis opens within about a minute. Write down how long: ______
- [ ] The Setup checklist shows the database and Stockfish ready, and asks for the Chess.com username.

**4. Your games**
- [ ] Enter the username in Settings; sync a month of games.
- [ ] Analyse a few games: progress moves, mistakes appear.

**5. AI (optional, 5.6 GB)**
- [ ] Today shows "Set up AI on this PC" with sizes. "Later" hides it until the next start.
- [ ] "Set up AI": bars move. Disconnect the network for a minute half-way, reconnect, press "Try again":
      it continues rather than starting over.
- [ ] When ready, the commentary of a mistake is written (Rule validation, or a game's mistakes).

**6. Closing**
- [ ] Close the window with nothing running: it closes, and Task Manager shows no `java`, `postgres`,
      `stockfish` or `ollama` left.
- [ ] Start an analysis, close the window: the dialog offers "Keep running in the tray", "Stop and close" and "Cancel".
      Try each one. In the tray, a notification says when the analysis has finished.
- [ ] Start Praxis twice: the second start brings the first window forward.

**7. Backups**
- [ ] Settings → Backups → "Back up now" saves a snapshot.
- [ ] "Restore" on that snapshot restarts Praxis with "Restoring your backup" and comes back to the Backups card,
      which says what was restored and how to undo it.
- [ ] Settings → Logs → "Open logs folder" shows `PraxisChessData\logs` in Explorer.

**8. Update and uninstall**
- [ ] Settings → Updates names this version. Once a newer release with the installer is published, it says
      "Praxis Chess <version> is out", and "Open the release page" opens it in the web browser.
- [ ] Run the same installer again while Praxis is open: it closes Praxis, installs, and your games are still there.
- [ ] Uninstall from Settings → Apps: a message says the data was kept in `%LOCALAPPDATA%\PraxisChessData`.
- [ ] Install again: Praxis opens with your games and settings as they were.

## Report

The time in step 3, anything that failed, and the SmartScreen wording.
