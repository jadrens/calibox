# Starts the portable app, then installs, updates and removes Calibox. Changes the computer: use it on CI.
param([Parameter(Mandatory)] [string] $Dist)
$ErrorActionPreference = 'Stop'
$Dist = Resolve-Path $Dist
$dir = "$env:ProgramFiles\Calibox"
$work = Join-Path $env:RUNNER_TEMP 'calibox-test'

function Start-Calibox($exe) {
    $app = Start-Process $exe -PassThru
    Start-Sleep 12
    if ($app.HasExited) { throw "$exe exited with $($app.ExitCode)" }
    $app
}

function Save-Screenshot($name) {
    Add-Type -AssemblyName System.Drawing, System.Windows.Forms
    $screen = [Windows.Forms.Screen]::PrimaryScreen.Bounds
    $image = [Drawing.Bitmap]::new($screen.Width, $screen.Height)
    [Drawing.Graphics]::FromImage($image).CopyFromScreen($screen.Location, [Drawing.Point]::Empty, $screen.Size)
    New-Item -ItemType Directory shots -Force | Out-Null
    $image.Save((Join-Path (Resolve-Path shots) "$name.png"))
}

$webviewKeys = 'HKLM:\SOFTWARE\WOW6432Node\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}', 'HKCU:\Software\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}'
function Get-WebView { ($webviewKeys | ForEach-Object { (Get-ItemProperty $_ -ErrorAction SilentlyContinue).pv }) | Select-Object -First 1 }

function Remove-WebView {
    $programs = "${env:ProgramFiles(x86)}\Microsoft\EdgeWebView\Application\*\Installer\setup.exe"
    foreach ($program in Get-Item $programs -ErrorAction SilentlyContinue) {
        $code = (Start-Process $program '--uninstall --msedgewebview --system-level --force-uninstall' -Wait -PassThru).ExitCode
        Write-Host "removed WebView2: $code"
    }
    # Where Windows keeps WebView2, the installer must at least not find it.
    $webviewKeys | Where-Object { Test-Path $_ } | ForEach-Object { Remove-Item $_ -Recurse }
}

function Install-Calibox($step, $setup) {
    $log = Join-Path $work (($step -replace '[^a-z]+', '-') + '.log')
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $code = (Start-Process $setup "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /LOG=`"$log`"" -Wait -PassThru).ExitCode
    $seconds = $watch.Elapsed.TotalSeconds.ToString('0.0')
    if ($code) { Get-Content $log -Tail 60; throw "${step}: the installer exited with $code" }
    foreach ($file in Get-ChildItem $portable -File -Recurse) {
        $installed = Join-Path $dir $file.FullName.Substring($portable.Length + 1)
        if ((Get-FileHash $installed).Hash -ne (Get-FileHash $file).Hash) { throw "${step}: $installed differs" }
    }
    Get-Content $log | Where-Object { $_ -match 'Starting the inst|Installation process succeeded|Need to restart|Exception|PrepareToInstall|WebView2|Log opened|Log closed' }
    Write-Host "$step passed in $seconds s"
}

New-Item -ItemType Directory "$work/rules" -Force | Out-Null
Expand-Archive "$Dist/*-portable.zip" $work
$portable = (Get-Item "$work/Calibox").FullName
$small = Get-Item "$Dist/*-setup.exe"
$full = Get-Item "$Dist/*-setup-webview2.exe"

& "$portable\calibox-core.exe" -V
if ($LASTEXITCODE) { throw 'the core does not run' }
& "$portable\calibox-core.exe" --check -d "$work\rules" -c "$PSScriptRoot\rules.yaml"
if ($LASTEXITCODE -or -not (Test-Path "$work\rules\geosite.dat")) { throw 'the check did not download the rule databases' }
foreach ($theme in 'light', 'dark') {
    Set-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize' AppsUseLightTheme ([int]($theme -eq 'light'))
    $app = Start-Calibox "$portable\calibox-desktop.exe"
    Save-Screenshot $theme
    Stop-Process -Id $app.Id -Force
    Start-Sleep 2
}
Get-Process calibox-core -ErrorAction SilentlyContinue | Stop-Process -Force

# The small installer downloads WebView2, the other one contains it.
foreach ($setup in $small, $full) {
    Remove-WebView
    Install-Calibox "installation with $($setup.Name)" $setup
    Write-Host "WebView2 $(Get-WebView)"
    if (-not (Get-WebView)) { throw 'WebView2 is missing' }
}
if ((Get-Item 'HKLM:\Software\Classes\calibox\shell\open\command').GetValue('') -ne "`"$dir\calibox-desktop.exe`" `"%1`"") { throw 'wrong link handler' }

# The app and the service lock the files, so an update has to stop both.
New-Service calibox-core -BinaryPathName "`"$dir\calibox-core.exe`" --service --service-name calibox-core -d `"$work\rules`" -c `"$PSScriptRoot\rules.yaml`"" | Out-Null
Start-Service calibox-core
$app = Start-Calibox "$dir\calibox-desktop.exe"
if ((Get-Service calibox-core).Status -ne 'Running') { throw 'the service does not run' }
Install-Calibox 'update' $small
if (-not $app.HasExited -or (Get-Service calibox-core).Status -ne 'Stopped') { throw 'the update did not stop Calibox' }

Start-Service calibox-core
$app = Start-Calibox "$dir\calibox-desktop.exe"
Start-Process "$dir\unins000.exe" '/VERYSILENT /SUPPRESSMSGBOXES /NORESTART' -Wait
for ($i = 0; (Test-Path $dir) -and $i -lt 20; $i++) { Start-Sleep 1 }
if (Test-Path $dir) { Get-ChildItem $dir -Recurse; throw 'files are left' }
if (Get-Service calibox-core -ErrorAction SilentlyContinue) { throw 'the service is left' }
if (Test-Path 'HKLM:\Software\Classes\calibox') { throw 'the link handler is left' }
Write-Host 'removal passed'

$customDir = "$env:SystemDrive\CaliboxCustomTest"
$customLog = Join-Path $work 'custom-dir.log'
$code = (Start-Process $small "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /DIR=`"$customDir`" /LOG=`"$customLog`"" -Wait -PassThru).ExitCode
if ($code) { Get-Content $customLog -Tail 60; throw "custom dir install exited with $code" }
$forbiddenRights = [Security.AccessControl.FileSystemRights]::Write `
    -bor [Security.AccessControl.FileSystemRights]::Modify `
    -bor [Security.AccessControl.FileSystemRights]::FullControl `
    -bor [Security.AccessControl.FileSystemRights]::CreateFiles `
    -bor [Security.AccessControl.FileSystemRights]::AppendData `
    -bor [Security.AccessControl.FileSystemRights]::ChangePermissions `
    -bor [Security.AccessControl.FileSystemRights]::TakeOwnership
$badRules = (Get-Acl $customDir).Access | Where-Object {
    $_.AccessControlType -eq [Security.AccessControl.AccessControlType]::Allow -and
    ($_.IdentityReference.Value -in @('BUILTIN\Users', 'NT AUTHORITY\Authenticated Users', 'Everyone')) -and
    (($_.FileSystemRights -band $forbiddenRights) -ne 0)
}
if ($badRules) { throw "custom dir grants non-admin write access: $($badRules | Out-String)" }
Start-Process "$customDir\unins000.exe" '/VERYSILENT /SUPPRESSMSGBOXES /NORESTART' -Wait
for ($i = 0; (Test-Path $customDir) -and $i -lt 20; $i++) { Start-Sleep 1 }
if (Test-Path $customDir) { Get-ChildItem $customDir -Recurse; throw 'custom dir files are left' }
Write-Host 'custom dir ACL passed'
