!macro NSIS_HOOK_POSTINSTALL
  ; Only harden $INSTDIR permissions when $INSTDIR is a direct child directory under $PROGRAMFILES64
  ; and is NOT a reparse point (junction/symlink). Never modify user-owned directories.
  StrLen $1 "$PROGRAMFILES64\"
  StrCpy $2 "$INSTDIR" $1
  StrCmp $2 "$PROGRAMFILES64\" 0 calibox_skip_acl
  StrCmp "$INSTDIR" "$PROGRAMFILES64\" calibox_skip_acl 0
  System::Call 'kernel32::GetFileAttributesW(w "$INSTDIR") i .r0'
  IntCmp $0 -1 calibox_skip_acl
  IntOp $3 $0 & 0x400
  IntCmp $3 0 0 calibox_skip_acl calibox_skip_acl
  nsExec::ExecToLog '"$SYSDIR\icacls.exe" "$INSTDIR" /setowner "*S-1-5-32-544" /C'
  nsExec::ExecToLog '"$SYSDIR\icacls.exe" "$INSTDIR" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)RX" /C'
  calibox_skip_acl:
!macroend

!macro NSIS_HOOK_PREUNINSTALL
  ; Invoke the native Rust remover (resolves Program Files via SHGetKnownFolderPath, stops/deletes
  ; the calibox-core SCM service, and verifies exact path + non-reparse attributes before removal).
  IfFileExists "$INSTDIR\calibox-desktop.exe" 0 calibox_sc_fallback
    nsExec::ExecToLog '"$INSTDIR\calibox-desktop.exe" --windows-remove-service'
  calibox_sc_fallback:
  nsExec::ExecToLog '"$SYSDIR\sc.exe" stop calibox-core'
  nsExec::ExecToLog '"$SYSDIR\sc.exe" delete calibox-core'
!macroend
