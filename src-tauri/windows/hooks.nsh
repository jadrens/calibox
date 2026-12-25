!macro NSIS_HOOK_POSTINSTALL
  ; Restrict the installation directory so only SYSTEM and Administrators can write/modify
  ; calibox-core.exe, wintun.dll, WinDivert.dll, and WinDivert64.sys; standard users get Read+Execute.
  nsExec::ExecToLog '"$SYSDIR\icacls.exe" "$INSTDIR" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)RX" /C'
!macroend

!macro NSIS_HOOK_PREUNINSTALL
  ; Stop and remove the optional elevated calibox-core Windows Service if registered.
  nsExec::ExecToLog '"$SYSDIR\sc.exe" stop calibox-core'
  nsExec::ExecToLog '"$SYSDIR\sc.exe" delete calibox-core'
  RMDir /r "$APPDATA\..\Local\dev.calibox.desktop\work\tmp"
  ExpandEnvStrings $0 "%ProgramData%\Calibox\service"
  RMDir /r "$0"
!macroend
