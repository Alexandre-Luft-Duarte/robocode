# Entrega: bot Sentinela (Robocode Tank Royale 1.4.0)

Conteúdo:

- `Sentinela/`: o robô compilado, pronto para a arena. Tem a descrição do bot (`Sentinela.json`),
  o `Sentinela.jar` (já inclui a Bot API, não depende de outra pasta) e os scripts de
  inicialização `Sentinela.cmd` (Windows) e `Sentinela.sh` (Linux/macOS).
- `codigo-fonte/`: o repositório completo (código do bot, banco de testes e scripts).
- `RELATORIO.md`: relatório técnico com a arquitetura de IA e os resultados dos testes.

Requisito: Java 11 ou superior no PATH.

## Como colocar na arena

1. Copie a pasta `Sentinela/` para dentro de uma pasta de bots (por exemplo, `bots/`).
2. Na interface do Tank Royale: **Config → Bot Root Directories** e adicione essa pasta de bots.
3. **Battle → Start Battle**, selecione o Sentinela, clique em **Boot** e depois em **Start**.

Também é possível conectar o bot direto a um servidor já ligado:

```sh
SERVER_URL=ws://localhost:7654 java -jar Sentinela/Sentinela.jar
```
