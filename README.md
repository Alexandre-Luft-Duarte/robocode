# Sentinela: bot para Robocode Tank Royale

Trabalho final da disciplina de Inteligência Artificial: um tanque autônomo para o
**Robocode Tank Royale 1.4.0**, escrito em Java (compatível com Java 11 ou superior).

- Código do bot: [bots/Sentinela/Sentinela.java](bots/Sentinela/Sentinela.java)
- Relatório técnico: [docs/RELATORIO.md](docs/RELATORIO.md)
- Banco de testes automatizado: [arena/RunBattles.java](arena/RunBattles.java) (bots de exemplo)
  e [arena/Torneio.java](arena/Torneio.java) (oponentes fortes em [arena/oponentes/](arena/oponentes/))

## Estrutura

```
bots/
  Sentinela/        código-fonte (.java) e descrição do bot (.json)
  lib/              Bot API do Tank Royale (robocode-tankroyale-bot-api-1.4.0.jar)
arena/              programas que rodam batalhas sem interface e imprimem a pontuação
  oponentes/        oponentes de referência fortes (inclui SentinelaV1, a versão anterior)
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

# 3b. Torneio contra os oponentes fortes (duelo contra cada um, ou melee com todos)
java -cp tools/robocode-tankroyale-runner-1.4.0.jar arena/Torneio.java duel 20 7654     bots/Sentinela arena/oponentes/Ondulante arena/oponentes/SentinelaV1
ARENA=melee java -cp tools/robocode-tankroyale-runner-1.4.0.jar arena/Torneio.java melee 20 7654     bots/Sentinela arena/oponentes/Enxame arena/oponentes/Enxame arena/oponentes/Padrao

# 4. Assistir na interface gráfica
sh scripts/gui.sh

# 5. Montar a entrega: entrega/Sentinela/ (bot pronto, roda sozinho) e entrega/Sentinela-entrega.zip
sh scripts/package.sh
```

Na interface gráfica: **Config → Bot Root Directories**, adicione a pasta `bots/` deste
repositório (e, se quiser oponentes, `tools/sample-bots/`). Depois, **Battle → Start Battle**,
escolha o Sentinela e os adversários e clique em **Boot** e **Start**.

O `.jar` também pode ser executado direto contra um servidor já ligado:

```sh
SERVER_URL=ws://localhost:7654 java -jar build/Sentinela.jar
```
