; Builds the installer with Inno Setup 7 from the files of the portable package:
;   ISCC /DName=<version> /DArch=<x86_64|arm64> /DSource=<folder> /O<folder> setup.iss
; /DWebView=<file> adds Microsoft's offline WebView2 installer, for computers without a network.
#define Number GetVersionNumbersString(Source + "\calibox-desktop.exe")
#define Id "dev.calibox.desktop"

[Setup]
AppId={#Id}
AppName=Calibox
AppVersion={#Name}
AppVerName=Calibox {#Name}
AppPublisher=Calibox
AppPublisherURL=https://github.com/jadrens/calibox
VersionInfoVersion={#Number}
DefaultDirName={autopf}\Calibox
DisableProgramGroupPage=yes
DisableDirPage=auto
PrivilegesRequired=admin
MinVersion=10.0.17763
#if Arch == "arm64"
ArchitecturesAllowed=arm64
ArchitecturesInstallIn64BitMode=arm64
#else
ArchitecturesAllowed=x64os
ArchitecturesInstallIn64BitMode=x64os
#endif
LicenseFile={#Source}\licenses\LICENSE.txt
SetupIconFile=..\icons\icon.ico
UninstallDisplayIcon={app}\calibox-desktop.exe
WizardStyle=modern dynamic
Compression=lzma2/ultra64
SolidCompression=yes
SetupMutex=Global\{#Id}.setup
CloseApplications=force
CloseApplicationsFilter=*.exe,*.dll,*.sys
RestartApplications=no
SetupLogging=yes
UsedUserAreasWarning=no
#ifdef WebView
OutputBaseFilename=calibox-{#Name}-windows-{#Arch}-setup-webview2
#else
OutputBaseFilename=calibox-{#Name}-windows-{#Arch}-setup
#endif

[Languages]
Name: en; MessagesFile: compiler:Default.isl
Name: zh; MessagesFile: compiler:Languages\ChineseSimplified.isl

[CustomMessages]
en.InUse=Calibox is still running and could not be stopped. Quit it, then try again.
zh.InUse=Calibox 仍在运行，无法停止。请退出后重试。
en.WebView=Installing Microsoft Edge WebView2, which shows the interface...
zh.WebView=正在安装显示界面所需的 Microsoft Edge WebView2……
en.WebViewFailed=Microsoft Edge WebView2 could not be installed. Check the network, or install it from Microsoft, then try again.
zh.WebViewFailed=无法安装 Microsoft Edge WebView2。请检查网络，或从微软网站安装后重试。

[Tasks]
Name: desktopicon; Description: "{cm:CreateDesktopIcon}"

[Files]
Source: "{#Source}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs
#ifdef WebView
Source: "{#WebView}"; DestName: "webview2.exe"; Flags: dontcopy nocompression solidbreak
#endif

[Icons]
Name: "{autoprograms}\Calibox"; Filename: "{app}\calibox-desktop.exe"; AppUserModelID: "{#Id}"
Name: "{autodesktop}\Calibox"; Filename: "{app}\calibox-desktop.exe"; AppUserModelID: "{#Id}"; Tasks: desktopicon

[Registry]
#define Scheme(str Name) \
  "Root: HKA; Subkey: ""Software\Classes\" + Name + """; ValueType: string; ValueData: ""URL:Calibox""; Flags: uninsdeletekey" + NewLine + \
  "Root: HKA; Subkey: ""Software\Classes\" + Name + """; ValueType: string; ValueName: ""URL Protocol""; ValueData: """"" + NewLine + \
  "Root: HKA; Subkey: ""Software\Classes\" + Name + "\shell\open\command""; ValueType: string; ValueData: """"""{app}\calibox-desktop.exe"""" """"%1"""""""
#emit Scheme("calibox")
#emit Scheme("clash")
#emit Scheme("flclash")
; The app adds this value when it starts with Windows.
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: none; ValueName: "Calibox"; Flags: uninsdeletevalue

[Run]
Filename: "{app}\calibox-desktop.exe"; Description: "{cm:LaunchProgram,Calibox}"; Flags: postinstall nowait skipifsilent runasoriginaluser

[UninstallRun]
Filename: "{app}\calibox-desktop.exe"; Parameters: "--windows-remove-service"; Flags: runhidden; RunOnceId: "service"

[Code]
function PowerShell(const Command: String): Integer;
begin
  if not Exec(ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe'),
    '-NoProfile -NonInteractive -Command "' + Command + '"', '', SW_HIDE, ewWaitUntilTerminated, Result) then
    Result := -1;
end;

{ Stops the app, the core and its service when they run from this folder, and waits until they are gone. }
function StopCalibox: Boolean;
var
  Folder: String;
begin
  Folder := ExpandConstant('{app}');
  StringChangeEx(Folder, '''', '''''', True);
  Result := PowerShell(
    'function Running { @(Get-CimInstance Win32_Process | Where-Object { $_.ExecutablePath -in ''' + Folder + '\calibox-desktop.exe'', ''' + Folder + '\calibox-core.exe'' }) }; ' +
    'Running | Where-Object Name -eq calibox-desktop.exe | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }; ' +
    '$service = Get-CimInstance Win32_Service | Where-Object Name -eq calibox-core; ' +
    'if ($service.ProcessId -and $service.ProcessId -in (Running).ProcessId) { Stop-Service calibox-core -Force -ErrorAction SilentlyContinue; Wait-Process -Id $service.ProcessId -Timeout 10 -ErrorAction SilentlyContinue }; ' +
    'Running | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }; ' +
    'foreach ($i in 1..20) { if (-not (Running)) { exit 0 }; Start-Sleep -Milliseconds 250 }; exit 1') = 0;
end;

function HasWebView: Boolean;
var
  Version: String;
  Key: String;
begin
  Key := 'Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}';
  Result := (RegQueryStringValue(HKLM32, 'SOFTWARE\' + Key, 'pv', Version) or
    RegQueryStringValue(HKCU, 'Software\' + Key, 'pv', Version)) and (Version <> '') and (Version <> '0.0.0.0');
end;

{ Microsoft replaces this program without notice, so its signature is checked and not a hash. }
function InstallWebView: Boolean;
var
  Setup: String;
  Code: Integer;
begin
  Result := False;
  WizardForm.PreparingLabel.Caption := CustomMessage('WebView');
  WizardForm.PreparingLabel.Visible := True;
  try
#ifdef WebView
    ExtractTemporaryFile('webview2.exe');
#else
    DownloadTemporaryFile('https://go.microsoft.com/fwlink/p/?LinkId=2124703', 'webview2.exe', '', nil);
#endif
  except
    Log(GetExceptionMessage);
    Exit;
  end;
  Setup := ExpandConstant('{tmp}\webview2.exe');
  if PowerShell('$s = Get-AuthenticodeSignature -LiteralPath ''' + Setup + '''; ' +
    'if ($s.Status -ne ''Valid'' -or $s.SignerCertificate.Subject -notmatch ''O=Microsoft Corporation,'') { exit 1 }') <> 0 then
    Exit;
  Result := Exec(Setup, '/silent /install', '', SW_HIDE, ewWaitUntilTerminated, Code) and HasWebView;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := '';
  if not HasWebView and not InstallWebView then
    Result := CustomMessage('WebViewFailed')
  else if not StopCalibox then
    Result := CustomMessage('InUse');
end;

{ Only administrators may change the files, because the service runs them as the system. }
procedure CurStepChanged(CurStep: TSetupStep);
var
  Folder: String;
  Code: Integer;
begin
  Folder := ExpandConstant('{app}');
  if (CurStep = ssPostInstall) and (CompareText(ExtractFileDir(Folder), ExpandConstant('{commonpf}')) = 0) then
    if not Exec(ExpandConstant('{sys}\icacls.exe'), '"' + Folder + '" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)RX" /C',
      '', SW_HIDE, ewWaitUntilTerminated, Code) or (Code <> 0) then
      RaiseException('icacls failed');
end;

function InitializeUninstall: Boolean;
begin
  Result := StopCalibox;
  if not Result then
    SuppressibleMsgBox(CustomMessage('InUse'), mbError, MB_OK, IDOK);
end;
