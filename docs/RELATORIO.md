# Relatório técnico: Sentinela

**Disciplina:** Inteligência Artificial, trabalho final (competição Robocode)
**Plataforma:** Robocode Tank Royale 1.4.0, Java (compatível com Java 11+)
**Equipe:** [nomes dos integrantes]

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
  está quase pronto. Movimento anti-gravidade, alvo escolhido por custo (distância × energia).

A troca é automática: quando sobra um só oponente no melee, o bot passa a se comportar como no
duelo.

### 2.2 Radar

- **Duelo:** *radar lock*. A cada tick o radar gira até o ângulo do alvo mais uma margem
  (o maior entre 8° e o ângulo que o tanque ocupa), e inverte no tick seguinte. Assim o alvo é
  escaneado em todos os ticks.
- **Melee:** varredura contínua para manter o mapa de todos os inimigos atualizado. Quando o canhão
  está a menos de 4 ticks de esfriar, o radar trava no alvo para a mira usar dados novos.

### 2.3 Mira: armas virtuais com aprendizado online

A cada tick em que o alvo é visto, o agente cria uma **onda virtual** (*gun wave*) que sai da
posição do bot na velocidade da bala. A onda guarda o ângulo que cada uma das 4 armas escolheria
naquele momento:

| Arma | Modelo do oponente |
|---|---|
| Head-on | Fica parado: mira na posição atual |
| Linear | Velocidade e direção constantes: simula tick a tick até a bala alcançar o alvo |
| Circular | Velocidade e taxa de giro constantes: projeta a trajetória em arco |
| GuessFactor | Estatística: histograma do "fator de deslocamento" (−1 a +1) em que o inimigo é encontrado |

Quando a onda chega ao inimigo, o agente sabe onde ele realmente estava. Com isso:

1. **Atualiza o histograma de GuessFactor** (31 bins, suavizados por um kernel), separado por
   segmentos: distância (5 faixas), velocidade lateral (4) e aceleração (3). Se um segmento ainda
   tem poucos dados, usa o histograma geral.
2. **Pontua cada arma**: soma 1 se o ângulo dela teria acertado (erro menor que o ângulo ocupado
   pelo tanque) e aplica um decaimento exponencial (fator 0,985). O peso favorece o desempenho
   recente.
3. **Escolhe a melhor arma** (maior pontuação) para mirar no tick seguinte.

As ondas de tiros reais pesam 1,0 e as virtuais 0,25. O conhecimento é guardado por nome do
oponente e **persiste entre rounds**, porque o mesmo objeto `Bot` vive a partida inteira. Assim o
bot fica mais preciso ao longo da batalha.

O disparo só acontece quando o canhão está frio **e** já alinhado com a mira calculada no tick
anterior, dentro de uma tolerância proporcional ao tamanho do alvo.

### 2.4 Gestão de energia (potência do tiro)

- **Duelo:** potência 3,0 abaixo de 140 px, 2,4 até 300 px, 1,9 até 500 px e 1,5 acima disso,
  ajustada em ±0,4 conforme a precisão acumulada (acima de 30% ou abaixo de 12%).
- **Melee:** mais agressivo (3,0 / 2,4 / 1,8), porque há mais alvos no caminho da bala.
- **Nunca gasta mais que o necessário para matar.** Dano = 4P, mais 2(P−1) se P > 1. Isso dá a
  potência mínima letal.
- **Modo economia:** com energia abaixo de 25, potência limitada a energia/8; abaixo de 5,
  potência 0,1. O bot nunca se desabilita atirando.

### 2.5 Movimento no duelo: órbita + wave surfing

- **Órbita perpendicular:** o rumo é o ângulo até o inimigo ± 90°, o que maximiza a velocidade
  angular relativa. Um desvio de até 25° aproxima ou afasta o bot para manter a distância ideal
  de 420 px.
- **Wall smoothing:** uma "vara" de 130 px é projetada à frente; se ela sai da arena, o rumo gira
  de 5° em 5° até caber. Se o giro necessário passa de 85°, o bot inverte o sentido da órbita.
- **Back-as-front:** o bot anda de ré quando isso exige girar menos.
- **Detecção de disparo (H3):** queda de energia entre 0,1 e 3, descontando o dano que causamos,
  a energia que o inimigo ganhou ao nos acertar (3 × potência) e batidas na parede. Cada disparo
  detectado vira uma **onda inimiga** com a velocidade da bala (20 − 3 × potência).
- **Surfing:** quando uma onda se torna a mais próxima, o agente **simula a própria física**
  (aceleração de 1 px/tick, frenagem de 2 px/tick, giro máximo de 10 − 0,75 × |v|, paredes) para
  3 opções: *seguir*, *inverter* e *frear*. Para cada uma, calcula o GuessFactor em que estaria
  quando a bala chegar e escolhe a de **menor perigo** no histograma `surfDanger`.
- **Aprendizado da esquiva:** quando o bot é atingido (`onHitByBullet`) ou uma bala inimiga colide
  com a nossa (`onBulletHitBullet`), ele identifica a onda correspondente e soma perigo no
  GuessFactor da bala. Antes de qualquer dado, um *prior* assume mira direta (GF 0) e linear
  (GF ≈ +0,8).
- **Sem tiros a caminho:** inversões aleatórias (probabilidade de 35% a cada 25–65 ticks) para
  não ficar previsível.

### 2.6 Movimento no melee: anti-gravidade

O rumo é a direção da soma de forças virtuais:

- **Inimigos repelem** com força proporcional a (60 + energia) / distância².
- **Paredes repelem** com força proporcional a 1 / distância² (com margem de 26 px).
- **O centro da arena repele**, porque é o ponto mais exposto no melee.
- **Um ponto aleatório atrai** levemente e é trocado a cada 30 ticks (entropia controlada).
- **Uma componente perpendicular ao alvo** evita andar direto para dentro da mira dele.

O resultado passa pelo mesmo wall smoothing do duelo.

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

## 4. Resultados

### 4.1 Duelos 1x1 (20 rounds contra cada oponente)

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

### 4.2 Melee, 8 bots (20 rounds)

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

### 4.3 Análise

- **Duelo:** o Sentinela venceu todos os 200 rounds e ficou com 99,5% dos pontos. Contra o
  VelociBot, que se move rápido e muda de direção, a pontuação do oponente foi a maior (51). Ali o
  movimento menos previsível do adversário exige mais da mira estatística.
- **Melee:** 1º lugar, com 67% a mais de pontos que o 2º colocado. O Sentinela foi o melhor em
  **sobrevivência** (6250) e também em **dano de bala** (4888, quase o dobro do segundo). Isso
  apoia H1: o anti-gravidade com repulsão do centro mantém o bot vivo, e a mira agressiva converte
  dano em pontos.
- **Limitação dos testes:** os bots de exemplo são simples (a maioria usa mira direta e movimento
  fixo). Contra adversários com mira estatística, o wave surfing e a seleção de armas devem fazer
  mais diferença, mas a margem de vitória tende a cair.

## 5. O que funcionou e o que pode melhorar

**Funcionou:**

- Desacoplar corpo, canhão e radar e usar só comandos não bloqueantes: o bot age nos três
  subsistemas a cada tick.
- Atirar apenas com o canhão alinhado à mira do tick anterior, o que evita tiros desperdiçados.
- Persistir o aprendizado entre rounds.

**Próximos passos:**

- Wave surfing completo, com todas as ondas em voo ponderadas por tempo de chegada (hoje só a
  próxima onda decide a rota).
- Mira estatística por KNN (vizinhos mais próximos), com mais atributos (distância até a parede,
  tempo desde a última inversão).
- Ajustar por algoritmo genético os pesos do anti-gravidade e a distância ideal, rodando batalhas
  automáticas pelo banco de testes.
- No melee, travar o radar em vários alvos de forma inteligente (*melee radar* ótimo) e detectar
  disparos de vários inimigos.
