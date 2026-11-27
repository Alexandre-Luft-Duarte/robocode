#!/usr/bin/env sh
# Baixa o Robocode Tank Royale 1.4.0 (GUI, servidor, runner, booter) e os bots de exemplo em tools/.
set -e
cd "$(dirname "$0")/.."
V=1.4.0
B=https://github.com/robocode-dev/tank-royale/releases/download/v$V
mkdir -p tools && cd tools
for f in robocode-tankroyale-gui-$V.jar robocode-tankroyale-server-$V.jar robocode-tankroyale-runner-$V.jar \
         robocode-tankroyale-booter-$V.jar sample-bots-Java-$V.zip; do
  [ -f "$f" ] || curl -fsSL -o "$f" "$B/$f"
done
mkdir -p sample-bots && unzip -q -o sample-bots-Java-$V.zip -d sample-bots
echo "Pronto: ferramentas em tools/"
