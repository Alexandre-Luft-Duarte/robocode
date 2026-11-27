#!/usr/bin/env sh
# Roda batalhas automaticas sem interface. Uso: scripts/battle.sh [rounds] [duel|melee|all]
cd "$(dirname "$0")/.."
java -cp "tools/robocode-tankroyale-runner-1.4.0.jar" arena/RunBattles.java "${1:-20}" "${2:-all}" | grep -v '^\[Sentinela\]'
