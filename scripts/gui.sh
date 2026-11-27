#!/usr/bin/env sh
# Abre a interface grafica do Tank Royale. Em Config > Bot Root Directories, adicione a pasta bots/ deste repositorio.
cd "$(dirname "$0")/.."
java -jar tools/robocode-tankroyale-gui-1.4.0.jar
