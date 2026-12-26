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

function Install-Calibox($step) {
    $log = Join-Path $work "$step.log"
    $code = (Start-Process $setup "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /LOG=`"$log`"" -Wait -PassThru).ExitCode
    if ($code) { Get-Content $log -Tail 60; throw "${step}: the installer exited with $code" }
    foreach ($file in Get-ChildItem $portable -File -Recurse) {
        $installed = Join-Path $dir $file.FullName.Substring($portable.Length + 1)
        if ((Get-FileHash $installed).Hash -ne (Get-FileHash $file).Hash) { throw "${step}: $installed differs" }
    }
    Write-Host "$step passed"
}

New-Item -ItemType Directory $work -Force | Out-Null
Expand-Archive "$Dist/*-portable.zip" $work
$portable = (Get-Item "$work/Calibox").FullName
$setup = Get-Item "$Dist/*-setup.exe"

& "$portable\calibox-core.exe" -V
if ($LASTEXITCODE) { throw 'the core does not run' }
& "$portable\calibox-core.exe" --check -d "$work\rules" -c "$PSScriptRoot\rules.yaml"
if ($LASTEXITCODE -or -not (Test-Path "$work\rules\geosite.dat")) { throw 'the check did not download the rule databases' }
$app = Start-Calibox "$portable\calibox-desktop.exe"
Stop-Process -Id $app.Id -Force
Get-Process calibox-core -ErrorAction SilentlyContinue | Stop-Process -Force

Install-Calibox 'installation'
if ((Get-Item 'HKLM:\Software\Classes\calibox\shell\open\command').GetValue('') -ne "`"$dir\calibox-desktop.exe`" `"%1`"") { throw 'wrong link handler' }

# The app and the service lock the files, so an update has to stop both.
New-Service calibox-core -BinaryPathName "`"$dir\calibox-core.exe`" --service --service-name calibox-core -d `"$work\rules`" -c `"$PSScriptRoot\rules.yaml`"" | Out-Null
Start-Service calibox-core
$app = Start-Calibox "$dir\calibox-desktop.exe"
if ((Get-Service calibox-core).Status -ne 'Running') { throw 'the service does not run' }
Install-Calibox 'update'
if (-not $app.HasExited -or (Get-Service calibox-core).Status -ne 'Stopped') { throw 'the update did not stop Calibox' }

Start-Service calibox-core
$app = Start-Calibox "$dir\calibox-desktop.exe"
Start-Process "$dir\unins000.exe" '/VERYSILENT /SUPPRESSMSGBOXES /NORESTART' -Wait
for ($i = 0; (Test-Path $dir) -and $i -lt 20; $i++) { Start-Sleep 1 }
if (Test-Path $dir) { Get-ChildItem $dir -Recurse; throw 'files are left' }
if (Get-Service calibox-core -ErrorAction SilentlyContinue) { throw 'the service is left' }
if (Test-Path 'HKLM:\Software\Classes\calibox') { throw 'the link handler is left' }
Write-Host 'removal passed'
