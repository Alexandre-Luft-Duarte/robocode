# Relatório técnico: Sentinela

**Disciplina:** Inteligência Artificial, trabalho final (competição Robocode)
**Plataforma:** Robocode Tank Royale 1.4.0, Java (compatível com Java 11+)
**Equipe:** Alexandre Luft Duarte

## 1. Objetivo e hipóteses

O objetivo é construir um agente autônomo que maximize a **pontuação acumulada** (sobrevivência,
dano de bala e bônus) nas duas modalidades do torneio: duelos 1x1 e battle royale (melee).

Hipóteses que guiaram o projeto:

1. **H1. Cada modalidade pede um comportamento diferente.** No 1x1 vale concentrar o radar em um
   único alvo e se esquivar dele; no melee, o perigo vem de vários lados e sobreviver é mais
   importante. Por isso o agente é uma **máquina de estados** com os estados DUELO e MELEE.
2. **H2. Nenhum método de mira é o melhor contra todos.** Um alvo parado é acertado pela mira
   direta; um alvo em linha reta, pela linear; um alvo em curva, pela circular; um alvo com padrão
   de esquiva, pela estatística. Por isso o agente **aprende online qual mira usar** contra cada
   oponente.
3. **H3. O oponente revela quando atira.** Atirar custa entre 0,1 e 3 de energia. Uma queda de
   energia nessa faixa, que não seja explicada por outro motivo, indica um disparo, e o agente pode
   reagir a ele (wave surfing).
4. **H4. Gestão de energia decide rounds equilibrados.** A energia é vida e munição ao mesmo tempo,
   então a potência do tiro deve depender da distância, da precisão atual e da energia dos dois
   lados.

## 2. Arquitetura do agente

O agente segue o laço **perceber → estimar → decidir → agir** a cada tick. Os eventos do
simulador (radar, acertos, colisões) atualizam a base de crenças. No método `think()`, o agente
decide e envia comandos **não bloqueantes** (`setTurnLeft`, `setTurnGunLeft`, `setTurnRadarLeft`,
`setTargetSpeed`, `setFire`), que são executados juntos por `go()`.

| Etapa | Implementação |
|---|---|
| Perceber | `onScannedBot`, `onHitByBullet`, `onBulletHit`, `onBulletHitBullet`, `onHitWall`, `onHitBot`, `onBotDeath` |
| Estimar | Por inimigo: posição, direção, velocidade, taxa de giro (°/tick), aceleração e energia. Detecção de disparos pela queda de energia. |
| Decidir | Máquina de estados (DUELO / MELEE), escolha do alvo, arma virtual, potência do tiro e rota de esquiva |
| Agir | Corpo, canhão e radar desacoplados (`setAdjustGunForBodyTurn`, `setAdjustRadarForGunTurn`) |

### 2.1 Máquina de estados

- **DUELO** (1 inimigo vivo): radar travado, movimento orbital com wave surfing, mira com seleção
  de arma virtual.
- **MELEE** (2 ou mais inimigos): radar em varredura de 360°, que trava no alvo só quando o canhão
  está quase pronto. Movimento de **risco mínimo**, alvo escolhido por custo (distância × energia).

A troca é automática: quando sobra um só oponente no melee, o bot passa a se comportar como no
duelo.

### 2.2 Física do Tank Royale 1.4.0

Wave surfing e mira preditiva só funcionam se o bot souber exatamente como os tanques se movem. A
física do servidor foi medida em batalhas de teste e conferida no código do servidor:

- Ordem de um turno: dispara (com a direção do canhão do turno anterior) → calcula a nova
  velocidade → anda na direção **antiga** → gira corpo, canhão e radar → colisões → radar → balas.
- Aceleração de 1 px/tick e frenagem de 2 px/tick. Velocidade alvo 0 **para na hora**, mas
  inverter direto (+8 → −8) é lento (8 → 3 → 0,5 → −0,75). Por isso, para inverter, o bot manda
  velocidade 0 primeiro.
- Giro máximo do corpo: 10 − 0,75 × |v| graus por tick.
- O radar lê a energia **antes** das colisões de bala do turno: o dano causado ou sofrido só
  aparece no scan seguinte. Isso importa para detectar disparos (seção 2.6).

Essas regras estão em `trSpeed()` e `step()`, que simulam o próprio bot tick a tick.

### 2.3 Radar

- **Duelo:** *radar lock*. A cada tick o radar gira até o ângulo do alvo mais uma margem
  (o maior entre 8° e o ângulo que o tanque ocupa), e inverte no tick seguinte. Assim o alvo é
  escaneado em todos os ticks.
- **Melee:** varredura contínua para manter o mapa de todos os inimigos atualizado. Quando o canhão
  está a menos de 4 ticks de esfriar e todos os inimigos já foram vistos, o radar trava no alvo
  (margem de 20°) para a mira usar dados novos.

### 2.4 Mira: armas virtuais com aprendizado online

A cada tick em que o alvo é visto, o agente cria uma **onda virtual** (*gun wave*). Ela parte da
posição que o bot terá no turno seguinte, porque a bala mirada agora só sai no próximo turno, e
anda na velocidade da bala. A onda guarda o ângulo que cada uma das 6 armas escolheria naquele
momento:

| Arma | Modelo do oponente |
|---|---|
| Head-on | Fica parado: mira na posição atual |
| Linear | Velocidade e direção constantes: simula tick a tick até a bala alcançar o alvo |
| Circular | Velocidade e taxa de giro constantes: projeta a trajetória em arco |
| GuessFactor | Histogramas segmentados do "fator de deslocamento" (−1 a +1) em que o inimigo é encontrado |
| KNN | Busca as situações passadas mais parecidas com a atual e mira no GuessFactor mais denso entre elas |
| Anti-surfer | Histograma de memória curta, só com tiros reais: acompanha um inimigo que se esquiva das nossas balas |

Quando a onda chega ao inimigo, o agente sabe onde ele realmente estava. Com isso:

1. **Atualiza os histogramas de GuessFactor** (47 bins, suavizados pelo kernel 1/(1 + Δ²)) em três
   níveis de detalhe, combinados com pesos 1, 2 e 3:
   - velocidade lateral (5 faixas);
   - tempo de voo da bala (5) × velocidade lateral (5) × aceleração (3);
   - o anterior × espaço até a parede no sentido do movimento (4).

   Cada nível tem um decaimento próprio: quanto mais detalhado, mais rápido ele esquece. Assim o
   bot se adapta a quem muda de padrão.
2. **Guarda a situação para o KNN**: um vetor de 8 atributos normalizados (tempo de voo,
   velocidade lateral, velocidade de aproximação, aceleração, espaço até a parede para frente e
   para trás, tempo desde a última mudança de velocidade e distância percorrida nos últimos 10
   ticks), junto com o GuessFactor observado. O histórico guarda até 20.000 situações, e a busca
   usa K = n/10 vizinhos (de 1 a 40), com pesos por atributo.
3. **Pontua cada arma**: soma o peso da onda se o ângulo dela teria acertado (erro menor que o
   ângulo ocupado pelo tanque) e aplica um decaimento exponencial, que favorece o desempenho
   recente. Ondas de tiros reais pesam 1,0 e as virtuais 0,1. No início a mira circular tem uma
   pequena vantagem.
4. **Escolhe a melhor arma** (maior pontuação) para mirar no tick seguinte.

O conhecimento é guardado por nome do oponente e **persiste entre rounds**, porque o mesmo objeto
`Bot` vive a partida inteira. Assim o bot fica mais preciso ao longo da batalha.

O disparo só acontece quando o canhão está frio **e** já alinhado com a mira calculada no tick
anterior, com tolerância de max(0,8°, ângulo ocupado por 3/4 do tanque).

### 2.5 Gestão de energia (potência do tiro)

- **Duelo:** potência 3,0 abaixo de 140 px, 2,4 até 300 px e 1,95 acima disso, ajustada em ±0,4
  conforme a precisão acumulada (acima de 28% ou abaixo de 10%, depois de 15 tiros).
- **Melee:** mais agressivo (3,0 abaixo de 200 px, 2,4 até 450 px, 1,8 acima), porque há mais
  alvos no caminho da bala.
- **Nunca gasta mais que o necessário para matar.** Dano = 4P, mais 2(P−1) se P > 1. Isso dá a
  potência mínima letal.
- **Modo economia:** com energia abaixo de 25, potência limitada a energia/9; abaixo de 4,
  potência 0,1. No duelo, se o bot está com menos energia que o inimigo e abaixo de 15, a potência
  fica em no máximo 1,0. O bot nunca se desabilita atirando.

### 2.6 Movimento no duelo: órbita + wave surfing

- **Órbita perpendicular:** o rumo é o ângulo até o inimigo ± 90°, o que maximiza a velocidade
  angular relativa. Um desvio de até 30° aproxima ou afasta o bot para manter a distância ideal
  de 480 px. Abaixo de 180 px o desvio vai a 45°, para fugir.
- **Wall smoothing:** uma "vara" de 140 px é projetada à frente. Se ela sai da arena (margem de
  24 px), o rumo gira de 4° em 4° até caber.
- **Back-as-front:** o bot anda de ré quando isso exige girar menos.
- **Anti-rammer:** se o inimigo vem rápido na nossa direção e de perto por vários ticks seguidos,
  o bot passa a se afastar com mais força (30° a 70° de desvio) e nunca reduz a velocidade.
- **Inimigo desabilitado** (energia 0, sem balas a caminho): o bot se aproxima para não errar.
- **Detecção de disparo (H3):** queda de energia entre 0,1 e 3 entre dois scans consecutivos.
  Antes, o bot desconta o dano das nossas balas (que só aparece um turno depois), a energia que o
  inimigo ganhou ao nos acertar (3 × potência), batidas na parede e colisões entre tanques. Cada
  disparo detectado vira uma **onda inimiga** com a velocidade da bala (20 − 3 × potência), mirada
  na posição que o bot tinha dois ticks antes, que é a informação que o inimigo usou para mirar.
- **Surfing:** a cada tick, o agente **simula a própria física** (seção 2.2) até as **duas ondas
  mais próximas** passarem, para 5 opções: seguir, inverter, parar e meia velocidade nos dois
  sentidos. Para cada opção, soma o perigo dos bins cobertos pelo tanque quando a bala chegar,
  ponderado pelo dano da bala e pelo tempo até o impacto (a segunda onda pesa 0,4). Terminar perto
  demais do inimigo aumenta o perigo. A opção de menor perigo vence, e inverter tem uma pequena
  penalidade para evitar trocas à toa.
- **Aprendizado da esquiva:** quando o bot é atingido (`onHitByBullet`) ou uma bala inimiga colide
  com a nossa (`onBulletHitBullet`), ele identifica a onda correspondente e soma perigo no
  GuessFactor da bala: num histograma geral e num segmentado por tempo de voo e potência. Antes de
  qualquer dado, um *prior* assume mira direta (GF 0) e linear (GF ≈ +0,8).
- **Flattener:** se o inimigo acerta mais de 9% dos tiros (depois de 25 disparos detectados), o
  bot também passa a evitar os GuessFactors onde costuma estar quando as ondas passam. Isso deixa o
  movimento mais uniforme contra mira estatística.
- **Sem tiros a caminho:** inversões aleatórias (chance de 5% por tick, depois de 20 a 60 ticks
  sem inverter) para não ficar previsível.

### 2.7 Movimento no melee: risco mínimo

A cada 25 ticks, ou ao chegar ao destino, o bot sorteia 36 pontos ao seu redor e vai para o de
**menor risco**. O raio do sorteio é 80% da distância até o inimigo mais próximo, entre 100 e
220 px, e os pontos ficam a pelo menos 40 px das paredes. O risco de um ponto soma:

- **Cada inimigo:** energia / distância². O termo cresce quando o ponto fica na linha de tiro
  entre nós e aquele inimigo, e cai para 60% se o inimigo tem outro alvo mais perto do que nós
  (provavelmente não vai nos escolher).
- **A posição anterior**, para o bot não ficar parado no mesmo lugar.
- **O centro da arena**, porque é o ponto mais exposto no melee.

Esse risco é o mesmo campo de forças do **anti-gravidade**: cada inimigo repele com intensidade
energia / distância², e paredes e centro também repelem. A diferença é que, em vez de somar os
vetores de força e seguir a resultante, o bot avalia o campo em pontos candidatos e escolhe o de
menor "potencial". Isso evita mínimos locais e oscilações perto das paredes, um problema comum do
anti-gravidade clássico.

O destino atual só é trocado se um ponto novo for pelo menos 10% menos arriscado. O alvo é o
inimigo de menor custo distância × (0,6 + energia/100), com 20% de vantagem para o alvo atual
para evitar trocas constantes.

### 2.8 Diagnóstico

Ao fim de cada round o bot imprime a própria precisão, os acertos do inimigo sobre os disparos
detectados, os turnos perdidos, o maior tempo de processamento de um tick e a melhor arma contra
cada oponente. Com a variável `SENTINELA_LOG`, essas linhas também vão para um arquivo, que o
banco de testes usa.

## 3. Metodologia de testes

Foi criado um banco de testes automatizado ([arena/RunBattles.java](../arena/RunBattles.java))
que usa a *Battle Runner API* do Tank Royale para rodar batalhas **sem interface gráfica**, com
servidor embutido, e imprimir a pontuação oficial de cada bot. Assim cada mudança pode ser medida
de forma repetível, como recomendado ("meça cada mudança"):

```sh
sh scripts/battle.sh 20 all
```

Oponentes de referência: os bots de exemplo oficiais do Tank Royale (Walls, SpinBot, Corners,
Crazy, Fire, RamFire, TrackFire, VelociBot, MyFirstBot e Target). Arena padrão de 800 × 600 e
regras padrão.

Como os bots de exemplo são simples demais para diferenciar versões, a versão 2.0 também foi
medida contra **oponentes fortes** guardados em [arena/oponentes/](../arena/oponentes/), com o
programa [arena/Torneio.java](../arena/Torneio.java):

- **SentinelaV1:** a versão 1.0 deste bot, para medir se as mudanças melhoraram o resultado;
- **Ondulante:** wave surfing com mira GuessFactor multi-segmentada;
- **Padrao, Vizinho, Ariete e Enxame:** oponentes de referência com estilos diferentes.

```sh
java -cp tools/robocode-tankroyale-runner-1.4.0.jar arena/Torneio.java duel 20 7654 \
    bots/Sentinela arena/oponentes/SentinelaV1 arena/oponentes/Ondulante ...
```

### 3.1 Entrega

O comando `sh scripts/package.sh` gera a pasta `entrega/`:

- `entrega/Sentinela/`: o bot compilado (`Sentinela.jar` com a Bot API embutida), o
  `Sentinela.json` e os scripts `Sentinela.cmd` e `Sentinela.sh`. Basta copiar a pasta para um
  diretório de bots do Tank Royale, porque ela não depende de nenhuma outra;
- `entrega/codigo-fonte/`: o repositório completo;
- `entrega/Sentinela-entrega.zip`: tudo junto, com este relatório.

## 4. Resultados

### 4.1 Versão 2.0: duelos 1x1 contra oponentes fortes (20 rounds contra cada um)

| Oponente | Sentinela | Oponente | % dos pontos | Rounds vencidos | Dano causado / sofrido |
|---|---:|---:|---:|---:|---:|
| Enxame | 2719 | 273 | 90,9% | 20/20 | 1275 / 270 |
| Padrao | 2848 | 438 | 86,7% | 20/20 | 1373 / 438 |
| SentinelaV1 | 2058 | 802 | 72,0% | 15/20 | 986 / 471 |
| Ariete | 3662 | 2362 | 60,8% | 15/20 | 1868 / 1247 |
| Vizinho | 2086 | 1436 | 59,2% | 12/20 | 1187 / 859 |
| Ondulante | 1053 | 1852 | 36,2% | 6/20 | 637 / 870 |
| **Total** | **14426** | **7163** | **66,8%** | **88/120** | **7326 / 4155** |

### 4.2 Versão 2.0: melee contra os 6 oponentes fortes (7 bots, arena 1000 × 1000, 20 rounds)

| Posição | Bot | Total | Sobrevivência | Dano de bala | 1º lugares |
|---:|---|---:|---:|---:|---:|
| 1 | **Sentinela** | **7763** | **4950** | 1880 | **8** |
| 2 | Enxame | 6470 | 4250 | 1889 | 2 |
| 3 | SentinelaV1 | 6049 | 3800 | 1610 | 6 |
| 4 | Ariete | 4492 | 1250 | 1786 | 1 |
| 5 | Ondulante | 4285 | 2650 | 1310 | 1 |
| 6 | Vizinho | 4163 | 2900 | 1063 | 2 |
| 7 | Padrao | 2226 | 1200 | 713 | 0 |

### 4.3 Versão 1.0: duelos 1x1 contra os bots de exemplo (20 rounds contra cada oponente)

Estas medições (e as da seção 4.4) são da versão 1.0, que hoje está em
`arena/oponentes/SentinelaV1`.

| Oponente | Sentinela | Oponente | % dos pontos | Rounds vencidos |
|---|---:|---:|---:|---:|
| Walls | 3284 | 21 | 99,4% | 20/20 |
| SpinBot | 3342 | 0 | 100,0% | 20/20 |
| Corners | 3412 | 29 | 99,2% | 20/20 |
| Crazy | 3221 | 23 | 99,3% | 20/20 |
| Fire | 3519 | 12 | 99,7% | 20/20 |
| RamFire | 3605 | 18 | 99,5% | 20/20 |
| TrackFire | 3421 | 19 | 99,4% | 20/20 |
| VelociBot | 3111 | 51 | 98,4% | 20/20 |
| MyFirstBot | 3296 | 12 | 99,6% | 20/20 |
| Target | 3591 | 1 | 100,0% | 20/20 |
| **Total** | **33802** | **186** | **99,5%** | **200/200** |

### 4.4 Versão 1.0: melee, 8 bots (20 rounds)

| Posição | Bot | Total | Sobrevivência | Dano de bala | 1º lugares |
|---:|---|---:|---:|---:|---:|
| 1 | **Sentinela** | **13010** | **6250** | **4888** | **15** |
| 2 | SpinBot | 7791 | 4700 | 2586 | 3 |
| 3 | Walls | 5304 | 3700 | 1463 | 0 |
| 4 | RamFire | 5052 | 2100 | 1798 | 0 |
| 5 | TrackFire | 4813 | 2450 | 2187 | 2 |
| 6 | VelociBot | 4680 | 3200 | 974 | 0 |
| 7 | Crazy | 4486 | 3850 | 582 | 0 |
| 8 | Corners | 2575 | 1750 | 804 | 0 |

### 4.5 Análise

- **Versão 1.0, duelo contra os bots de exemplo:** o Sentinela venceu todos os 200 rounds e ficou com 99,5% dos pontos. Contra o
  VelociBot, que se move rápido e muda de direção, a pontuação do oponente foi a maior (51). Ali o
  movimento menos previsível do adversário exige mais da mira estatística.
- **Versão 1.0, melee contra os bots de exemplo:** 1º lugar, com 67% a mais de pontos que o 2º colocado. O Sentinela foi o melhor em
  **sobrevivência** (6250) e também em **dano de bala** (4888, quase o dobro do segundo). Isso
  apoia H1: o anti-gravidade com repulsão do centro mantém o bot vivo, e a mira agressiva converte
  dano em pontos.
- **Versão 2.0 contra oponentes fortes:** o Sentinela venceu 5 dos 6 adversários e ficou com
  66,8% dos pontos no total. Contra a própria versão 1.0 ganhou 15 de 20 rounds (72% dos pontos),
  o que mostra que a física exata, as duas ondas no surfing e as novas armas (KNN e anti-surfer)
  melhoraram o bot. O único adversário que o venceu foi o Ondulante, que também faz wave surfing:
  contra ele a mira estatística acerta menos e o duelo vira uma disputa de esquiva.
- **Versão 2.0 no melee forte:** 1º lugar com 20% a mais de pontos que o 2º (Enxame), a maior
  sobrevivência (4950) e 8 das 20 vitórias de round. O dano de bala ficou empatado com o do Enxame,
  então a vantagem veio do movimento de risco mínimo, que mantém o bot vivo por mais tempo (H1).
- **Limitação dos testes:** os bots de exemplo são simples (a maioria usa mira direta e movimento
  fixo). Contra adversários com mira estatística, o wave surfing e a seleção de armas devem fazer
  mais diferença, mas a margem de vitória tende a cair.

## 5. O que funcionou e o que pode melhorar

**Funcionou:**

- Modelar a física exata do servidor (ordem do turno, frenagem e inversão), o que deixou a
  previsão do surfing e da mira linear/circular coerente com o que acontece na arena.

- Desacoplar corpo, canhão e radar e usar só comandos não bloqueantes: o bot age nos três
  subsistemas a cada tick.
- Atirar apenas com o canhão alinhado à mira do tick anterior, o que evita tiros desperdiçados.
- Persistir o aprendizado entre rounds.

**Próximos passos:**

- Melhorar o duelo contra bots que também fazem wave surfing (como o Ondulante): por exemplo,
  dar mais peso à arma anti-surfer e testar outros segmentos para ela.
- Wave surfing com todas as ondas em voo (hoje são as duas mais próximas).
- Ajustar por algoritmo genético os pesos do anti-gravidade e a distância ideal, rodando batalhas
  automáticas pelo banco de testes.
- No melee, travar o radar em vários alvos de forma inteligente (*melee radar* ótimo) e detectar
  disparos de vários inimigos.
