# Installs the Inno Setup version that builds the Windows installer.
$ErrorActionPreference = 'Stop'
$version = '7.1.1'
$hash = '8a5a6711c3766a6e5fb74f280ba0e3551e719ce94538d901fdbd1f8f9920b3f0'
$file = Join-Path ([IO.Path]::GetTempPath()) "innosetup-$version-x64.exe"
Invoke-WebRequest "https://github.com/jrsoftware/issrc/releases/download/is-$($version -replace '\.', '_')/innosetup-$version-x64.exe" -OutFile $file
if ((Get-FileHash $file).Hash -ne $hash) { throw 'the Inno Setup hash differs' }
$code = (Start-Process $file '/VERYSILENT /SUPPRESSMSGBOXES /ALLUSERS /DIR="C:\InnoSetup"' -Wait -PassThru).ExitCode
if ($code) { throw "Inno Setup exited with $code" }
