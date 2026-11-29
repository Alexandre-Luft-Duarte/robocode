import dev.robocode.tankroyale.botapi.Bot;
import dev.robocode.tankroyale.botapi.events.*;
import dev.robocode.tankroyale.botapi.graphics.Color;

import java.util.*;

/**
 * Sentinela - bot para Robocode Tank Royale (Java).
 *
 * Arquitetura de agente (perceber -> estimar -> decidir -> agir), com uma maquina de estados:
 *
 *   DUELO (1 inimigo)  : radar travado, movimento orbital com "wave surfing" (aprende onde o
 *                        inimigo acerta e escolhe a rota menos perigosa) e mira com selecao
 *                        online entre 4 armas virtuais (direta, linear, circular, GuessFactor).
 *   MELEE (2+ inimigos): radar girando 360, movimento anti-gravidade (inimigos e paredes repelem,
 *                        centro da arena penalizado), alvo = inimigo mais proximo/fraco.
 *
 * Convencoes do Tank Royale: angulos em graus, 0 = Leste, crescendo no sentido anti-horario;
 * origem (0,0) no canto inferior esquerdo. Por isso usamos cos/sin "matematicos" diretamente.
 */
public class SentinelaV1 extends Bot {

    public static void main(String[] args) {
        new SentinelaV1().start();
    }

    // ------------------------------------------------------------------ constantes
    static final double BOT_HALF = 18;          // o tanque e um quadrado/circulo de 36 px
    static final double WALL_MARGIN = 26;       // distancia minima do centro do bot a parede
    static final double WALL_STICK = 130;       // "vara" usada no wall smoothing
    static final double IDEAL_DIST_DUEL = 420;  // distancia preferida no duelo
    static final int GF_BINS = 31;              // bins do histograma de GuessFactor (impar)
    static final int GF_MID = GF_BINS / 2;
    static final int DIST_SEGS = 5, LAT_SEGS = 4, ACC_SEGS = 3;

    // Armas virtuais: o bot "atira" com todas em pensamento e mede qual teria acertado.
    static final int GUN_HEAD_ON = 0, GUN_LINEAR = 1, GUN_CIRCULAR = 2, GUN_GF = 3, GUN_COUNT = 4;
    static final String[] GUN_NAMES = {"head-on", "linear", "circular", "guessfactor"};

    // ------------------------------------------------------------------ memoria entre rounds
    // O mesmo objeto Bot vive a partida inteira, entao estes campos acumulam aprendizado.
    final Map<String, EnemyStats> statsByName = new HashMap<>();
    final double[] surfDanger = new double[GF_BINS]; // onde ja fomos atingidos (duelo)

    {
        // Prior: antes de aprender, assume que o inimigo mira direto (GF 0) ou linear (GF ~ +0.8).
        for (int i = 0; i < GF_BINS; i++) {
            surfDanger[i] = 0.6 / (Math.pow(i - GF_MID, 2) + 1)
                    + 0.3 / (Math.pow(i - (GF_MID + 0.8 * GF_MID), 2) + 1);
        }
    }
    final Random rnd = new Random();
    int shotsFired, shotsHit, roundsPlayed;

    // ------------------------------------------------------------------ estado do round
    enum Mode { DUEL, MELEE }

    Mode mode;
    final Map<Integer, Enemy> enemies = new HashMap<>();
    Enemy target;
    final List<GunWave> gunWaves = new ArrayList<>();
    final List<EnemyWave> enemyWaves = new ArrayList<>();
    int moveDir = 1;               // sentido da orbita (+1 anti-horario, -1 horario)
    int lastMoveChange;
    double lastX, lastY;           // nossa posicao no tick anterior (fonte das ondas inimigas)
    double enemyGainSinceScan;     // energia que o inimigo ganhou nos acertando (corrige deteccao)
    double damageDealtSinceScan;   // dano que causamos desde o ultimo scan (corrige deteccao)
    double randX, randY;           // ponto aleatorio de "ruido" do anti-gravidade
    int randPointTurn;

    // ================================================================== ciclo de vida
    @Override
    public void run() {
        setBodyColor(Color.fromRgb(0x1B, 0x26, 0x3B));
        setTurretColor(Color.fromRgb(0xFF, 0xB0, 0x00));
        setRadarColor(Color.fromRgb(0x38, 0xC6, 0xF4));
        setBulletColor(Color.fromRgb(0xFF, 0xB0, 0x00));
        setScanColor(Color.fromRgb(0x38, 0xC6, 0xF4));

        // Corpo, canhao e radar giram de forma independente.
        setAdjustGunForBodyTurn(true);
        setAdjustRadarForGunTurn(true);
        setAdjustRadarForBodyTurn(true);

        enemies.clear();
        gunWaves.clear();
        enemyWaves.clear();
        target = null;
        lastX = getX();
        lastY = getY();
        roundsPlayed++;

        while (isRunning()) {
            think();
            lastX = getX();
            lastY = getY();
            go();
        }
    }

    /** Um tick do agente: perceber/estimar ja ocorreu nos eventos; aqui decidimos e agimos. */
    void think() {
        int now = getTurnNumber();
        mode = getEnemyCount() > 1 ? Mode.MELEE : Mode.DUEL;

        selectTarget(now);
        updateGunWaves(now);
        updateEnemyWaves(now);

        doRadar(now);
        doGun(now);
        if (mode == Mode.DUEL) moveDuel(now);
        else moveMelee(now);
    }

    // ================================================================== percepcao
    @Override
    public void onScannedBot(ScannedBotEvent e) {
        int now = getTurnNumber();
        Enemy en = enemies.computeIfAbsent(e.getScannedBotId(), id -> new Enemy(id));
        if (en.name == null) en.name = safeName(e.getScannedBotId());

        boolean hadPrev = en.lastSeen >= 0;
        double prevEnergy = en.energy;
        double prevX = en.x, prevY = en.y, prevSpeed = en.speed;
        int dt = Math.max(1, now - en.lastSeen);

        if (hadPrev) {
            double dHead = normRel(e.getDirection() - en.direction);
            en.turnRate = clamp(dHead / dt, -10, 10);
            en.accel = (Math.abs(e.getSpeed()) - Math.abs(en.speed)) / dt;
        } else {
            en.turnRate = 0;
            en.accel = 0;
        }
        en.x = e.getX();
        en.y = e.getY();
        en.direction = e.getDirection();
        en.speed = e.getSpeed();
        en.energy = e.getEnergy();
        en.lastSeen = now;
        en.alive = true;

        // Deteccao de disparo inimigo: queda de energia entre 0.1 e 3 nao explicada por nossos
        // tiros, colisoes com parede ou ganho de energia ao nos acertar.
        if (mode == Mode.DUEL && hadPrev && dt <= 2) {
            double drop = prevEnergy - en.energy - damageDealtSinceScan + enemyGainSinceScan;
            boolean hitWall = Math.abs(prevSpeed) > 2 && en.speed == 0 && nearWall(en.x, en.y, 30);
            if (!hitWall && drop >= 0.099 && drop <= 3.01) {
                spawnEnemyWave(drop, prevX, prevY, now - 1);
            }
        }
        damageDealtSinceScan = 0;
        enemyGainSinceScan = 0;

        // Uma onda de mira por tick em que vemos o alvo (alimenta o aprendizado das armas).
        if (target == null || target.id == en.id || mode == Mode.DUEL) {
            if (target == null) target = en;
            if (target.id == en.id) spawnGunWave(en, now);
        }
    }

    @Override
    public void onBulletHit(BulletHitBotEvent e) {
        shotsHit++;
        damageDealtSinceScan += e.getDamage();
        Enemy en = enemies.get(e.getVictimId());
        if (en != null) en.energy = e.getEnergy();
    }

    @Override
    public void onHitByBullet(HitByBulletEvent e) {
        enemyGainSinceScan += 3 * e.getBullet().getPower();
        learnFromEnemyBullet(e.getBullet().getX(), e.getBullet().getY(), e.getBullet().getPower());
    }

    @Override
    public void onBulletHitBullet(BulletHitBulletEvent e) {
        // A bala inimiga que colidiu com a nossa tambem revela para onde ela estava indo.
        var b = e.getHitBullet();
        learnFromEnemyBullet(b.getX(), b.getY(), b.getPower());
    }

    @Override
    public void onHitBot(HitBotEvent e) {
        // Colisao: troca o sentido da orbita para nao ficar empurrando.
        if (mode == Mode.DUEL && !e.isRammed()) flipDirection(getTurnNumber());
    }

    @Override
    public void onHitWall(HitWallEvent e) {
        flipDirection(getTurnNumber());
    }

    @Override
    public void onBotDeath(BotDeathEvent e) {
        Enemy en = enemies.remove(e.getVictimId());
        if (target != null && en != null && target.id == en.id) target = null;
        gunWaves.removeIf(w -> w.enemy.id == e.getVictimId());
    }

    @Override
    public void onRoundEnded(RoundEndedEvent e) {
        if (shotsFired > 0) {
            if (false) System.out.printf("[SentinelaV1] round %d: precisao acumulada %.1f%% | armas: %s%n",
                    e.getRoundNumber(), 100.0 * shotsHit / shotsFired, gunReport());
        }
    }

    // ================================================================== estimativa / alvo
    void selectTarget(int now) {
        enemies.values().removeIf(en -> now - en.lastSeen > 60); // informacao velha demais
        if (target != null && !enemies.containsKey(target.id)) target = null;
        if (mode == Mode.DUEL) {
            if (target == null && !enemies.isEmpty()) target = enemies.values().iterator().next();
            return;
        }
        // Melee: menor "custo" = distancia ponderada pela energia (prefere perto e fraco).
        Enemy best = null;
        double bestCost = Double.MAX_VALUE;
        for (Enemy en : enemies.values()) {
            if (now - en.lastSeen > 15) continue;
            double cost = dist(getX(), getY(), en.x, en.y) * (0.6 + en.energy / 100.0);
            if (target != null && en.id == target.id) cost *= 0.8; // histerese: evita trocar toda hora
            if (cost < bestCost) {
                bestCost = cost;
                best = en;
            }
        }
        if (best != null) target = best;
    }

    // ================================================================== radar
    void doRadar(int now) {
        if (mode == Mode.DUEL && target != null && now - target.lastSeen <= 2) {
            // Radar lock: gira ate passar um pouco do alvo; no proximo tick inverte.
            double turn = normRel(directionTo(target.x, target.y) - getRadarDirection());
            double extra = Math.toDegrees(Math.atan(36.0 / Math.max(1, distanceTo(target.x, target.y))));
            turn += Math.signum(turn == 0 ? 1 : turn) * Math.max(extra, 8);
            setTurnRadarLeft(turn);
        } else if (mode == Mode.MELEE && target != null && now - target.lastSeen <= 1
                && getGunHeat() / getGunCoolingRate() < 4 && enemies.size() >= getEnemyCount()) {
            // Melee: com o canhao quase pronto e o mapa atualizado, trava no alvo para mirar melhor.
            double turn = normRel(directionTo(target.x, target.y) - getRadarDirection());
            turn += Math.signum(turn == 0 ? 1 : turn) * 20;
            setTurnRadarLeft(turn);
        } else {
            setTurnRadarLeft(Double.POSITIVE_INFINITY); // varredura continua 360
        }
    }

    // ================================================================== mira e disparo
    void doGun(int now) {
        if (target == null || now - target.lastSeen > 3) {
            // Sem alvo: aponta o canhao para o centro enquanto o radar procura.
            setTurnGunLeft(normRel(directionTo(getArenaWidth() / 2.0, getArenaHeight() / 2.0) - getGunDirection()));
            return;
        }
        Enemy en = target;
        double dist = distanceTo(en.x, en.y);
        double power = choosePower(en, dist);

        // 1) Dispara se o canhao ja esta alinhado com a mira calculada no tick anterior.
        if (getGunHeat() == 0 && en.aimAngle != null && power >= 0.1 && getEnergy() > 0.3) {
            double tolerance = Math.max(1.0, Math.toDegrees(Math.atan(BOT_HALF * 0.8 / dist)));
            if (Math.abs(normRel(en.aimAngle - getGunDirection())) <= tolerance) {
                if (setFire(power)) {
                    shotsFired++;
                    GunWave w = lastGunWave(en);
                    if (w != null) w.weight = 1.0; // onda "real" vale mais no aprendizado
                }
            }
        }

        // 2) Calcula a nova mira com a arma virtual de melhor desempenho contra este inimigo.
        EnemyStats st = stats(en);
        GunWave w = lastGunWave(en);
        double aim;
        if (w != null && w.fireTurn == now) {
            aim = w.angles[st.bestGun()];
        } else {
            aim = aimCircular(en, power);
        }
        en.aimAngle = aim;
        setTurnGunLeft(normRel(aim - getGunDirection()));
    }

    /** Gestao de energia: forca do tiro conforme distancia, precisao e energia de cada um. */
    double choosePower(Enemy en, double dist) {
        double hitRate = shotsFired >= 10 ? (double) shotsHit / shotsFired : 0.2;
        double power;
        if (mode == Mode.MELEE) {
            power = dist < 200 ? 3.0 : dist < 450 ? 2.4 : 1.8;
        } else {
            power = dist < 140 ? 3.0 : dist < 300 ? 2.4 : dist < 500 ? 1.9 : 1.5;
            if (hitRate > 0.30) power += 0.4;
            else if (hitRate < 0.12) power -= 0.4;
        }
        // Nao gasta mais do que o necessario para matar.
        double killPower = en.energy <= 4 ? en.energy / 4.0 : (en.energy + 2) / 6.0;
        power = Math.min(power, killPower + 0.1);
        // Economia quando estamos fracos: nunca se desabilitar atirando.
        double me = getEnergy();
        if (me < 25) power = Math.min(power, me / 8.0);
        if (me < 5) power = Math.min(power, 0.1);
        if (mode == Mode.DUEL && me < en.energy && me < 15) power = Math.min(power, 1.0);
        return clamp(power, 0.1, 3.0);
    }

    GunWave lastGunWave(Enemy en) {
        for (int i = gunWaves.size() - 1; i >= 0; i--) {
            if (gunWaves.get(i).enemy.id == en.id) return gunWaves.get(i);
        }
        return null;
    }

    /** Cria uma onda virtual com o angulo que cada arma escolheria agora. */
    void spawnGunWave(Enemy en, int now) {
        double dist = distanceTo(en.x, en.y);
        double power = choosePower(en, dist);
        double bulletSpeed = calcBulletSpeed(power);
        double absBearing = directionTo(en.x, en.y);
        double latVel = en.speed * Math.sin(Math.toRadians(en.direction - absBearing));
        if (Math.abs(latVel) > 0.1) en.latDir = latVel > 0 ? 1 : -1;

        GunWave w = new GunWave();
        w.enemy = en;
        w.srcX = getX();
        w.srcY = getY();
        w.fireTurn = now;
        w.bulletSpeed = bulletSpeed;
        w.directAngle = absBearing;
        w.latDir = en.latDir;
        w.weight = 0.25;
        w.distSeg = (int) clamp(dist / 160, 0, DIST_SEGS - 1);
        double absLat = Math.abs(latVel);
        w.latSeg = absLat < 1 ? 0 : absLat < 3.5 ? 1 : absLat < 6.5 ? 2 : 3;
        w.accSeg = en.accel < -0.5 ? 0 : en.accel > 0.5 ? 2 : 1;

        EnemyStats st = stats(en);
        double maxEsc = maxEscapeAngle(bulletSpeed);
        w.angles[GUN_HEAD_ON] = absBearing;
        w.angles[GUN_LINEAR] = predictAngle(en, bulletSpeed, false);
        w.angles[GUN_CIRCULAR] = predictAngle(en, bulletSpeed, true);
        int bin = st.bestBin(w.distSeg, w.latSeg, w.accSeg);
        double gf = (bin - GF_MID) / (double) GF_MID;
        w.angles[GUN_GF] = absBearing + w.latDir * gf * maxEsc;

        gunWaves.add(w);
    }

    /** Quando a onda alcanca o inimigo, registramos onde ele realmente estava (aprendizado). */
    void updateGunWaves(int now) {
        Iterator<GunWave> it = gunWaves.iterator();
        while (it.hasNext()) {
            GunWave w = it.next();
            Enemy en = w.enemy;
            double traveled = (now - w.fireTurn) * w.bulletSpeed;
            double d = dist(w.srcX, w.srcY, en.x, en.y);
            if (now - en.lastSeen > 1) {
                if (traveled > d + 200) it.remove();
                continue;
            }
            if (traveled < d - BOT_HALF) continue;

            double actual = absAngle(w.srcX, w.srcY, en.x, en.y);
            double maxEsc = maxEscapeAngle(w.bulletSpeed);
            double gf = clamp(normRel(actual - w.directAngle) / maxEsc * w.latDir, -1, 1);
            int bin = (int) Math.round(gf * GF_MID) + GF_MID;

            EnemyStats st = stats(en);
            st.addGf(w.distSeg, w.latSeg, w.accSeg, bin, w.weight);

            double hitTol = Math.toDegrees(Math.atan(BOT_HALF / d));
            for (int g = 0; g < GUN_COUNT; g++) {
                boolean hit = Math.abs(normRel(w.angles[g] - actual)) <= hitTol;
                st.gunScore[g] = st.gunScore[g] * 0.985 + (hit ? w.weight : 0);
            }
            it.remove();
        }
    }

    /** Mira linear (turnRate=0) ou circular: simula o inimigo tick a tick ate a bala chegar. */
    double predictAngle(Enemy en, double bulletSpeed, boolean circular) {
        double x = en.x, y = en.y, h = en.direction, v = en.speed;
        double turn = circular ? en.turnRate : 0;
        double myX = getX(), myY = getY();
        double minX = BOT_HALF, minY = BOT_HALF;
        double maxX = getArenaWidth() - BOT_HALF, maxY = getArenaHeight() - BOT_HALF;
        for (int t = 1; t < 120; t++) {
            h += turn;
            x += Math.cos(Math.toRadians(h)) * v;
            y += Math.sin(Math.toRadians(h)) * v;
            if (x < minX || x > maxX || y < minY || y > maxY) {
                x = clamp(x, minX, maxX);
                y = clamp(y, minY, maxY);
                break; // vai bater na parede: para ali
            }
            if (t * bulletSpeed >= dist(myX, myY, x, y)) break;
        }
        return absAngle(myX, myY, x, y);
    }

    double aimCircular(Enemy en, double power) {
        return predictAngle(en, calcBulletSpeed(power), true);
    }

    // ================================================================== movimento: duelo
    void moveDuel(int now) {
        if (target == null) {
            // Sem informacao: anda em direcao ao centro com cuidado.
            driveTo(getArenaWidth() / 2.0, getArenaHeight() / 2.0, 6);
            return;
        }
        double ex = target.x, ey = target.y;
        EnemyWave wave = nextWave();
        boolean stop = false;

        if (wave != null) {
            // Wave surfing: na primeira vez que esta onda e a mais proxima, decide a rota
            // (seguir, inverter ou frear) pela menor probabilidade aprendida de ser atingido.
            if (!wave.decided) {
                decideSurf(wave, ex, ey, now);
                wave.decided = true;
            }
            if (wave.choiceDir != moveDir) {
                moveDir = wave.choiceDir;
                lastMoveChange = now;
            }
            stop = wave.choiceStop;
        } else if (now - lastMoveChange > 25 + rnd.nextInt(40)) {
            // Sem tiros vindo: inversoes aleatorias para nao ser previsivel.
            if (rnd.nextDouble() < 0.35) flipDirection(now);
            lastMoveChange = now;
        }

        double dist = distanceTo(ex, ey);
        double heading = orbitHeading(getX(), getY(), ex, ey, moveDir, dist);
        // Se a parede obriga a girar demais, e melhor inverter o sentido da orbita.
        if (Math.abs(normRel(heading - rawOrbit(getX(), getY(), ex, ey, moveDir, dist))) > 85) {
            if (wave == null && now - lastMoveChange > 8) {
                flipDirection(now);
                heading = orbitHeading(getX(), getY(), ex, ey, moveDir, dist);
            }
        }
        drive(heading, stop ? 0 : 8);
    }

    double rawOrbit(double x, double y, double ex, double ey, int dir, double dist) {
        double bearing = absAngle(x, y, ex, ey);
        // offset > 0 aproxima, < 0 afasta. Mantem a distancia ideal.
        double offset = clamp((dist - IDEAL_DIST_DUEL) / 12.0, -30, 25);
        if (dist < 150) offset = -40;
        return bearing + dir * (90 - offset);
    }

    double orbitHeading(double x, double y, double ex, double ey, int dir, double dist) {
        return wallSmooth(x, y, rawOrbit(x, y, ex, ey, dir, dist), -dir);
    }

    EnemyWave nextWave() {
        EnemyWave best = null;
        double bestTime = Double.MAX_VALUE;
        int now = getTurnNumber();
        for (EnemyWave w : enemyWaves) {
            double remaining = dist(w.srcX, w.srcY, getX(), getY()) - (now - w.fireTurn) * w.speed;
            if (remaining < -BOT_HALF) continue;
            double t = remaining / w.speed;
            if (t < bestTime) {
                bestTime = t;
                best = w;
            }
        }
        return best;
    }

    void decideSurf(EnemyWave w, double ex, double ey, int now) {
        double[] dangers = new double[3];
        int[] dirs = {moveDir, -moveDir, moveDir};
        boolean[] stops = {false, false, true};
        for (int i = 0; i < 3; i++) {
            double[] p = simulate(w, dirs[i], stops[i], ex, ey, now);
            double gf = waveGf(w, p[0], p[1]);
            dangers[i] = dangerAt(gf, w.srcX, w.srcY, p[0], p[1]) + rnd.nextDouble() * 0.05;
            if (stops[i]) dangers[i] += 0.02; // leve preferencia por continuar em movimento
        }
        int best = 0;
        for (int i = 1; i < 3; i++) if (dangers[i] < dangers[best]) best = i;
        w.choiceDir = dirs[best];
        w.choiceStop = stops[best];
    }

    /** Precise prediction simplificada: simula nossa fisica (aceleracao, giro, paredes). */
    double[] simulate(EnemyWave w, int dir, boolean stop, double ex, double ey, int now) {
        double x = getX(), y = getY(), h = getDirection(), v = getSpeed();
        for (int t = 0; t < 150; t++) {
            double traveled = (now + t - w.fireTurn) * w.speed;
            if (traveled >= dist(w.srcX, w.srcY, x, y) - BOT_HALF) break;
            double dist = dist(x, y, ex, ey);
            double want = orbitHeading(x, y, ex, ey, dir, dist);
            double turn = normRel(want - h);
            double sign = 1;
            if (Math.abs(turn) > 90) {
                turn = normRel(turn + 180);
                sign = -1;
            }
            double maxTurn = 10 - 0.75 * Math.abs(v);
            h += clamp(turn, -maxTurn, maxTurn);
            double targetV = stop ? 0 : 8 * sign;
            v = stepVelocity(v, targetV);
            x = clamp(x + Math.cos(Math.toRadians(h)) * v, BOT_HALF, getArenaWidth() - BOT_HALF);
            y = clamp(y + Math.sin(Math.toRadians(h)) * v, BOT_HALF, getArenaHeight() - BOT_HALF);
        }
        return new double[]{x, y};
    }

    static double stepVelocity(double v, double target) {
        if (v == target) return v;
        if (v * target < 0 || Math.abs(target) < Math.abs(v)) {
            // freando (2 px/tick^2)
            if (v > target) return Math.max(target, v - 2);
            return Math.min(target, v + 2);
        }
        // acelerando (1 px/tick^2)
        if (v < target) return Math.min(target, v + 1);
        return Math.max(target, v - 1);
    }

    double waveGf(EnemyWave w, double x, double y) {
        double ang = absAngle(w.srcX, w.srcY, x, y);
        return clamp(normRel(ang - w.directAngle) / maxEscapeAngle(w.speed) * w.latDir, -1, 1);
    }

    double dangerAt(double gf, double sx, double sy, double x, double y) {
        int center = (int) Math.round(gf * GF_MID) + GF_MID;
        double d = dist(sx, sy, x, y);
        // largura do bot em bins: quanto mais perto, mais bins ele "ocupa"
        int width = (int) clamp(Math.round(Math.toDegrees(Math.atan(BOT_HALF / d))
                / maxEscapeAngle(14) * GF_MID), 1, 4);
        double sum = 0;
        for (int b = center - width; b <= center + width; b++) {
            if (b >= 0 && b < GF_BINS) sum += surfDanger[b];
        }
        return sum / (2 * width + 1);
    }

    void spawnEnemyWave(double power, double srcX, double srcY, int fireTurn) {
        EnemyWave w = new EnemyWave();
        w.srcX = srcX;
        w.srcY = srcY;
        w.fireTurn = fireTurn;
        w.power = power;
        w.speed = calcBulletSpeed(power);
        w.directAngle = absAngle(srcX, srcY, lastX, lastY);
        double latVel = getSpeed() * Math.sin(Math.toRadians(getDirection() - absAngle(srcX, srcY, getX(), getY())));
        w.latDir = latVel >= 0 ? 1 : -1;
        enemyWaves.add(w);
    }

    void updateEnemyWaves(int now) {
        enemyWaves.removeIf(w -> (now - w.fireTurn) * w.speed > dist(w.srcX, w.srcY, getX(), getY()) + 50);
    }

    /** Aprendizado da esquiva: marca no histograma o GuessFactor em que a bala nos atingiu. */
    void learnFromEnemyBullet(double bx, double by, double power) {
        int now = getTurnNumber();
        double speed = calcBulletSpeed(power);
        EnemyWave hit = null;
        double bestErr = 60;
        for (EnemyWave w : enemyWaves) {
            if (Math.abs(w.power - power) > 0.15) continue;
            double err = Math.abs((now - w.fireTurn) * speed - dist(w.srcX, w.srcY, bx, by));
            if (err < bestErr) {
                bestErr = err;
                hit = w;
            }
        }
        if (hit == null) return;
        double gf = waveGf(hit, bx, by);
        int idx = (int) Math.round(gf * GF_MID) + GF_MID;
        for (int i = 0; i < GF_BINS; i++) {
            surfDanger[i] += 1.0 / (Math.pow(i - idx, 2) + 1);
        }
        enemyWaves.remove(hit);
    }

    // ================================================================== movimento: melee
    void moveMelee(int now) {
        double x = getX(), y = getY();
        double fx = 0, fy = 0;
        double w = getArenaWidth(), h = getArenaHeight();

        // Inimigos repelem com forca ~ energia / distancia^2.
        for (Enemy en : enemies.values()) {
            if (now - en.lastSeen > 40) continue;
            double d = Math.max(30, dist(x, y, en.x, en.y));
            double force = (60 + en.energy) * 900 / (d * d);
            double a = Math.toRadians(absAngle(en.x, en.y, x, y));
            fx += Math.cos(a) * force;
            fy += Math.sin(a) * force;
        }
        // Paredes repelem forte quando perto.
        double wallK = 5000;
        fx += wallK / Math.pow(Math.max(5, x - WALL_MARGIN), 2);
        fx -= wallK / Math.pow(Math.max(5, w - x - WALL_MARGIN), 2);
        fy += wallK / Math.pow(Math.max(5, y - WALL_MARGIN), 2);
        fy -= wallK / Math.pow(Math.max(5, h - y - WALL_MARGIN), 2);
        // Centro da arena e o lugar mais perigoso no melee.
        double dc = Math.max(40, dist(x, y, w / 2, h / 2));
        double ac = Math.toRadians(absAngle(w / 2, h / 2, x, y));
        fx += Math.cos(ac) * 25000 / (dc * dc) * 4;
        fy += Math.sin(ac) * 25000 / (dc * dc) * 4;
        // Ponto aleatorio atrativo: entropia controlada.
        if (now - randPointTurn > 30 || dist(x, y, randX, randY) < 60) {
            randX = WALL_MARGIN + 60 + rnd.nextDouble() * (w - 2 * WALL_MARGIN - 120);
            randY = WALL_MARGIN + 60 + rnd.nextDouble() * (h - 2 * WALL_MARGIN - 120);
            randPointTurn = now;
        }
        double ar = Math.toRadians(absAngle(x, y, randX, randY));
        fx += Math.cos(ar) * 0.6;
        fy += Math.sin(ar) * 0.6;
        // Perto do alvo, adiciona componente perpendicular para nao andar direto na mira dele.
        if (target != null) {
            double ap = Math.toRadians(absAngle(x, y, target.x, target.y) + 90 * moveDir);
            fx += Math.cos(ap) * 0.4;
            fy += Math.sin(ap) * 0.4;
            if (now - lastMoveChange > 20 + rnd.nextInt(30)) flipDirection(now);
        }

        double heading = Math.toDegrees(Math.atan2(fy, fx));
        heading = wallSmooth(x, y, heading, rnd.nextBoolean() ? 1 : -1);
        drive(heading, 8);
    }

    // ================================================================== atuadores e utilitarios
    /** Dirige no rumo desejado, usando re quando girar menos (back-as-front). */
    void drive(double heading, double speed) {
        double turn = normRel(heading - getDirection());
        double sign = 1;
        if (Math.abs(turn) > 90) {
            turn = normRel(turn + 180);
            sign = -1;
        }
        setTurnLeft(turn);
        // Em curvas fechadas reduz a velocidade para girar mais rapido.
        double v = speed;
        if (Math.abs(turn) > 45 && speed > 0) v = Math.min(v, 4);
        setTargetSpeed(v * sign);
    }

    void driveTo(double tx, double ty, double speed) {
        drive(wallSmooth(getX(), getY(), absAngle(getX(), getY(), tx, ty), 1), speed);
    }

    /** Wall smoothing: gira o rumo ate que uma "vara" a frente nao saia da arena. */
    double wallSmooth(double x, double y, double heading, int rotate) {
        double h = heading;
        for (int i = 0; i < 72; i++) {
            double px = x + Math.cos(Math.toRadians(h)) * WALL_STICK;
            double py = y + Math.sin(Math.toRadians(h)) * WALL_STICK;
            if (inField(px, py)) return h;
            h += rotate * 5;
        }
        return heading;
    }

    boolean inField(double x, double y) {
        return x > WALL_MARGIN && y > WALL_MARGIN
                && x < getArenaWidth() - WALL_MARGIN && y < getArenaHeight() - WALL_MARGIN;
    }

    boolean nearWall(double x, double y, double margin) {
        return x < margin || y < margin || x > getArenaWidth() - margin || y > getArenaHeight() - margin;
    }

    void flipDirection(int now) {
        moveDir = -moveDir;
        lastMoveChange = now;
    }

    EnemyStats stats(Enemy en) {
        String key = en.name != null ? en.name : ("#" + en.id);
        return statsByName.computeIfAbsent(key, k -> new EnemyStats());
    }

    String safeName(int id) {
        try {
            String n = getBotName(id);
            return n != null ? n : "#" + id;
        } catch (Exception ex) {
            return "#" + id;
        }
    }

    String gunReport() {
        StringBuilder sb = new StringBuilder();
        for (var entry : statsByName.entrySet()) {
            EnemyStats st = entry.getValue();
            sb.append(entry.getKey()).append("->").append(GUN_NAMES[st.bestGun()]).append(' ');
        }
        return sb.toString().trim();
    }

    static double maxEscapeAngle(double bulletSpeed) {
        return Math.toDegrees(Math.asin(8.0 / bulletSpeed));
    }

    static double absAngle(double x1, double y1, double x2, double y2) {
        double a = Math.toDegrees(Math.atan2(y2 - y1, x2 - x1));
        return a < 0 ? a + 360 : a;
    }

    static double normRel(double a) {
        a %= 360;
        if (a > 180) a -= 360;
        if (a < -180) a += 360;
        return a;
    }

    static double dist(double x1, double y1, double x2, double y2) {
        return Math.hypot(x2 - x1, y2 - y1);
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ================================================================== modelos de dados
    static class Enemy {
        final int id;
        String name;
        double x, y, direction, speed, energy = 100, turnRate, accel;
        int lastSeen = -1;
        int latDir = 1;
        boolean alive;
        Double aimAngle;

        Enemy(int id) {
            this.id = id;
        }
    }

    /** Conhecimento aprendido sobre um inimigo (persiste entre rounds). */
    static class EnemyStats {
        final double[][][][] gf = new double[DIST_SEGS][LAT_SEGS][ACC_SEGS][GF_BINS];
        final double[] gfAll = new double[GF_BINS];
        // Prior: comeca confiando um pouco mais na mira circular.
        final double[] gunScore = {0.0, 0.5, 1.0, 0.0};

        void addGf(int d, int l, int a, int bin, double weight) {
            for (int i = 0; i < GF_BINS; i++) {
                double k = weight / (Math.pow(i - bin, 2) + 1); // suavizacao (kernel)
                gf[d][l][a][i] += k;
                gfAll[i] += k;
            }
        }

        int bestBin(int d, int l, int a) {
            double[] seg = gf[d][l][a];
            double total = 0;
            for (double v : seg) total += v;
            double[] use = total > 3 ? seg : gfAll;
            int best = GF_MID;
            for (int i = 0; i < GF_BINS; i++) if (use[i] > use[best]) best = i;
            return best;
        }

        int bestGun() {
            int best = GUN_CIRCULAR;
            for (int g = 0; g < GUN_COUNT; g++) if (gunScore[g] > gunScore[best]) best = g;
            return best;
        }
    }

    static class GunWave {
        Enemy enemy;
        double srcX, srcY, bulletSpeed, directAngle, weight;
        int fireTurn, latDir, distSeg, latSeg, accSeg;
        final double[] angles = new double[GUN_COUNT];
    }

    static class EnemyWave {
        double srcX, srcY, speed, power, directAngle;
        int fireTurn, latDir;
        boolean decided, choiceStop;
        int choiceDir = 1;
    }
}
