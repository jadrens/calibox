# Downloads Microsoft's offline WebView2 installer: fetch-webview2.ps1 <x86_64|arm64> <file>
# Microsoft replaces it without notice, so its signature is checked and not a hash.
param([Parameter(Mandatory)] [string] $Arch, [Parameter(Mandatory)] [string] $File)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$id = @{ x86_64 = 2124701; arm64 = 2099616 }[$Arch]
Invoke-WebRequest "https://go.microsoft.com/fwlink/?linkid=$id" -OutFile $File
$signature = Get-AuthenticodeSignature $File
if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch 'O=Microsoft Corporation,') { throw 'the signature of WebView2 is not valid' }
