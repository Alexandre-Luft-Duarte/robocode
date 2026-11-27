# Baixa o Robocode Tank Royale 1.4.0 (GUI, servidor, runner, booter) e os bots de exemplo em tools\.
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..")
$V = "1.4.0"
$B = "https://github.com/robocode-dev/tank-royale/releases/download/v$V"
New-Item -ItemType Directory -Force tools | Out-Null
foreach ($f in @("robocode-tankroyale-gui-$V.jar", "robocode-tankroyale-server-$V.jar", "robocode-tankroyale-runner-$V.jar",
                 "robocode-tankroyale-booter-$V.jar", "sample-bots-Java-$V.zip")) {
    if (-not (Test-Path "tools\$f")) { Invoke-WebRequest "$B/$f" -OutFile "tools\$f" }
}
Expand-Archive -Force "tools\sample-bots-Java-$V.zip" "tools\sample-bots"
Write-Host "Pronto: ferramentas em tools\"
