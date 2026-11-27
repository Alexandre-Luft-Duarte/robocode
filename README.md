# Sentinela: bot para Robocode Tank Royale

Trabalho final da disciplina de Inteligência Artificial: um tanque autônomo para o
**Robocode Tank Royale 1.4.0**, escrito em Java (compatível com Java 11 ou superior).

- Código do bot: [bots/Sentinela/Sentinela.java](bots/Sentinela/Sentinela.java)
- Relatório técnico: [docs/RELATORIO.md](docs/RELATORIO.md)
- Banco de testes automatizado: [arena/RunBattles.java](arena/RunBattles.java)

## Estrutura

```
bots/
  Sentinela/        código-fonte (.java) e descrição do bot (.json)
  lib/              Bot API do Tank Royale (robocode-tankroyale-bot-api-1.4.0.jar)
arena/              programa que roda batalhas sem interface e imprime a pontuação
scripts/            setup (baixa o simulador), build (gera o .jar), battle (testes), gui
docs/               relatório técnico
```

## Como usar

Requisito: JDK 11 ou superior (`java -version`).

```sh
# 1. Baixar o simulador e os bots de exemplo para tools/ (fica fora do Git)
sh scripts/setup.sh            # no Windows também dá: powershell scripts/setup.ps1

# 2. Gerar o bot compilado para entrega: build/Sentinela.jar
sh scripts/build.sh

# 3. Rodar batalhas automáticas (20 rounds, duelos e melee)
sh scripts/battle.sh 20 all

# 4. Assistir na interface gráfica
sh scripts/gui.sh
```

Na interface gráfica: **Config → Bot Root Directories**, adicione a pasta `bots/` deste
repositório (e, se quiser oponentes, `tools/sample-bots/`). Depois, **Battle → Start Battle**,
escolha o Sentinela e os adversários e clique em **Boot** e **Start**.

O `.jar` também pode ser executado direto contra um servidor já ligado:

```sh
SERVER_URL=ws://localhost:7654 java -jar build/Sentinela.jar
```
