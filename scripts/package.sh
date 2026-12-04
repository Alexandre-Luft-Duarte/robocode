#!/usr/bin/env sh
# Monta a entrega em entrega/: a pasta do bot pronta para o Tank Royale (roda sozinha, sem ../lib),
# o codigo-fonte, o relatorio e um .zip com tudo.
set -e
cd "$(dirname "$0")/.."
sh scripts/build.sh

rm -rf entrega && mkdir -p entrega/Sentinela entrega/codigo-fonte
# Pasta do bot: o booter do Tank Royale le o .json e executa o script da plataforma (.cmd ou .sh).
cp build/Sentinela.jar bots/Sentinela/Sentinela.json entrega/Sentinela/
cat > entrega/Sentinela/Sentinela.cmd <<'EOF'
@echo off
java -jar "%~dp0Sentinela.jar"
EOF
cat > entrega/Sentinela/Sentinela.sh <<'EOF'
#!/bin/sh
exec java -jar "$(dirname "$0")/Sentinela.jar"
EOF
chmod +x entrega/Sentinela/Sentinela.sh

# Codigo-fonte e documentacao.
cp -r bots arena scripts docs README.md entrega/codigo-fonte/
cp docs/RELATORIO.md entrega/
cp docs/LEIA-ME-ENTREGA.md entrega/LEIA-ME.md

(cd entrega && jar --create --no-manifest --file Sentinela-entrega.zip Sentinela codigo-fonte RELATORIO.md LEIA-ME.md)
echo "Gerado: entrega/ e entrega/Sentinela-entrega.zip"
