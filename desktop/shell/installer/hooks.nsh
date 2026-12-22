; Praxis Chess: steps the Tauri installer runs around its own (desktop\shell\tauri.installer.json).
;
; Before an update or an uninstall, a running Praxis is stopped in order: "--quit" asks the open window to stop
; the app and the database cleanly, and waits until it has (90 s at most). Without it the files could not be
; replaced while they run.
;
; The player's data is not in the program folder but in %LOCALAPPDATA%\PraxisChessData: updates and the uninstaller
; never touch it, and the uninstaller says where it was left.

!macro PRAXIS_QUIT
  IfFileExists "$INSTDIR\Praxis Chess.exe" 0 +2
    nsExec::Exec '"$INSTDIR\Praxis Chess.exe" --quit'
!macroend

!macro NSIS_HOOK_PREINSTALL
  !insertmacro PRAXIS_QUIT
!macroend

!macro NSIS_HOOK_PREUNINSTALL
  !insertmacro PRAXIS_QUIT
!macroend

!macro NSIS_HOOK_POSTUNINSTALL
  IfSilent +2
    MessageBox MB_OK|MB_ICONINFORMATION "Praxis Chess is removed. Your games, settings and backups were kept in $LOCALAPPDATA\PraxisChessData. Delete that folder if you no longer want them."
!macroend
