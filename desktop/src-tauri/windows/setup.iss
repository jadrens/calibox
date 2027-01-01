; Builds the installer with Inno Setup 7 from the files of the portable package:
;   ISCC /DName=<version> /DArch=<x86_64|arm64> /DSource=<folder> /O<folder> /F<name of the installer> setup.iss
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

; Left by the edition with tsubasa.
[InstallDelete]
Type: files; Name: "{app}\licenses\calibox-core-LICENSE-tsubasa.txt"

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

[UninstallDelete]
Type: files; Name: "{app}\geoip.dat"
Type: files; Name: "{app}\geosite.dat"
Type: files; Name: "{app}\geoapp.dat"
Type: files; Name: "{app}\ASN.mmdb"

[UninstallRun]
Filename: "{app}\calibox-desktop.exe"; Parameters: "--windows-remove-service"; Flags: runhidden; RunOnceId: "service"

[Code]
function SetEnvironmentVariable(lpName, lpValue: String): Integer;
  external 'SetEnvironmentVariableW@kernel32.dll stdcall';

function PowerShell(const Command: String): Integer;
begin
  if not Exec(ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe'),
    '-NoProfile -NonInteractive -Command "' + Command + '"', '', SW_HIDE, ewWaitUntilTerminated, Result) then
    Result := -1;
end;

{ Stops the app, the core and its service when they run from this folder, and waits until they are gone. }
function StopCalibox: Boolean;
var
  Locator, Wmi, Found, Item, Services: Variant;
  Round, I, Left, Service: Integer;
  Path: String;
begin
  Result := False;
  try
    Locator := CreateOleObject('WbemScripting.SWbemLocator');
    Wmi := Locator.ConnectServer('.', 'root\cimv2');
    Service := 0;
    Services := Wmi.ExecQuery('SELECT ProcessId FROM Win32_Service WHERE Name = "calibox-core"');
    if Services.Count > 0 then
      Service := Services.ItemIndex(0).ProcessId;
    for Round := 0 to 150 do begin
      Left := 0;
      Found := Wmi.ExecQuery('SELECT Handle, ProcessId, ExecutablePath FROM Win32_Process WHERE Name = "calibox-desktop.exe" OR Name = "calibox-core.exe"');
      for I := 0 to Found.Count - 1 do begin
        Item := Found.ItemIndex(I);
        if VarIsNull(Item.ExecutablePath) then
          Continue;
        Path := Item.ExecutablePath;
        if CompareText(ExtractFileDir(Path), ExpandConstant('{app}')) <> 0 then
          Continue;
        Left := Left + 1;
        { The service gets ten seconds to restore the network. }
        if Item.ProcessId <> Service then
          Item.Terminate(0)
        else if Round = 0 then
          Wmi.Get('Win32_Service.Name="calibox-core"').StopService()
        else if Round = 100 then
          Item.Terminate(0);
      end;
      if Left = 0 then begin
        Result := True;
        Exit;
      end;
      Sleep(100);
    end;
  except
    Log(GetExceptionMessage);
  end;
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
  if SetEnvironmentVariable('CALIBOX_WEBVIEW2_SETUP', Setup) = 0 then
    Exit;
  try
    Code := PowerShell('$env:PSModulePath = $PSHOME + ''\Modules''; $s = Get-AuthenticodeSignature -LiteralPath $env:CALIBOX_WEBVIEW2_SETUP; ' +
      'if ($s.Status -ne ''Valid'' -or $s.SignerCertificate.Subject -notmatch ''O=Microsoft Corporation,'') { exit 1 }');
  finally
    SetEnvironmentVariable('CALIBOX_WEBVIEW2_SETUP', '');
  end;
  Log(Format('WebView2 signature check: %d', [Code]));
  if Code <> 0 then
    Exit;
  if not Exec(Setup, '/silent /install', '', SW_HIDE, ewWaitUntilTerminated, Code) then
    Log(SysErrorMessage(Code));
  Log(Format('WebView2 installer: 0x%.8x', [Code]));
  Result := HasWebView;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := '';
  if not HasWebView and not InstallWebView then
    Result := CustomMessage('WebViewFailed')
  else if not StopCalibox then
    Result := CustomMessage('InUse');
end;

procedure Icacls(const Params: String);
var
  Code: Integer;
begin
  if not Exec(ExpandConstant('{sys}\icacls.exe'), Params, '', SW_HIDE, ewWaitUntilTerminated, Code) or (Code <> 0) then
    RaiseException('icacls failed');
end;

{ Only administrators may change the files, because the service runs them as the system. }
procedure CurStepChanged(CurStep: TSetupStep);
var
  Folder: String;
begin
  Folder := RemoveBackslashUnlessRoot(ExpandConstant('{app}'));
  if (CurStep = ssPostInstall) and (CompareText(Folder, ExtractFileDrive(Folder) + '\') <> 0) then
  begin
    { Windows may not mark what a new folder got from the drive as inherited. A reset does. }
    Icacls('"' + Folder + '" /reset /T /C /Q');
    Icacls('"' + Folder + '" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)RX" /C');
  end;
end;

function InitializeUninstall: Boolean;
begin
  Result := StopCalibox;
  if not Result then
    SuppressibleMsgBox(CustomMessage('InUse'), mbError, MB_OK, IDOK);
end;
