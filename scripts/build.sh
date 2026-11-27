#!/usr/bin/env sh
# Compila o Sentinela (alvo Java 11) e gera build/Sentinela.jar executavel (inclui a Bot API).
set -e
cd "$(dirname "$0")/.."
rm -rf build && mkdir -p build/classes
javac --release 11 -cp "bots/lib/*" -d build/classes bots/Sentinela/Sentinela.java
(cd build/classes && jar xf ../../bots/lib/robocode-tankroyale-bot-api-1.4.0.jar && rm -rf META-INF)
cp bots/Sentinela/Sentinela.json build/classes/
jar --create --file build/Sentinela.jar --main-class Sentinela -C build/classes .
echo "Gerado: build/Sentinela.jar"
