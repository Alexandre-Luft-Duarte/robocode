import dev.robocode.tankroyale.botapi.Bot;
import dev.robocode.tankroyale.botapi.events.*;
import dev.robocode.tankroyale.botapi.graphics.Color;

import java.util.*;

/**
 * Sentinela - bot para Robocode Tank Royale (Java).
 *
 * Arquitetura de agente (perceber -> estimar -> decidir -> agir), com uma maquina de estados:
 *
 *   DUELO (1 inimigo)  : radar travado, wave surfing com previsao fisica exata do Tank Royale
 *                        (avalia seguir / inverter / parar contra as duas ondas mais proximas) e mira
 *                        com selecao online entre 6 armas virtuais (direta, linear, circular,
 *                        GuessFactor segmentado, KNN e anti-surfer).
 *   MELEE (2+ inimigos): radar girando 360, movimento de risco minimo (inimigos, paredes, cantos e
 *                        centro), alvo = inimigo mais proximo/fraco.
 *
 * Convencoes do Tank Royale: angulos em graus, 0 = Leste, crescendo no sentido anti-horario;
 * origem (0,0) no canto inferior esquerdo. Por isso usamos cos/sin "matematicos" diretamente.
 *
 * Fisica do servidor 1.4.0 (medida empiricamente e conferida no codigo do servidor):
 *   - a cada turno: dispara (com o canhao do turno anterior) -> nova velocidade -> anda na direcao
 *     ANTIGA -> gira corpo/canhao/radar -> colisoes -> radar -> balas andam e colidem;
 *   - velocidade alvo 0 PARA NA HORA; inverter direto (+8 -> -8) e lento (8 -> 3 -> 0.5 -> -0.75),
 *     entao para inverter mandamos 0 primeiro;
 *   - o radar le a energia ANTES das colisoes de bala do turno: dano que causamos/sofremos so
 *     aparece no scan do turno seguinte (importante para detectar disparos).
 */
public class Sentinela extends Bot {

    public static void main(String[] args) {
        new Sentinela().start();
    }

    // ------------------------------------------------------------------ constantes
    static final double BOT_HALF = 18;          // o tanque e um circulo de raio 18
    static final double WALL_MARGIN = 24;       // distancia minima do centro do bot a parede
    static final double WALL_STICK = 140;       // "vara" usada no wall smoothing
    static final double IDEAL_DIST_DUEL = 480;  // distancia preferida no duelo
    static final int BINS = 47;                 // bins dos histogramas de GuessFactor (impar)
    static final int MID = BINS / 2;
    static final int DIST_SEGS = 5, LAT_SEGS = 5, ACC_SEGS = 3, WALL_SEGS = 4;

    // Armas virtuais: o bot "atira" com todas em pensamento e mede qual teria acertado.
    static final int GUN_HEAD_ON = 0, GUN_LINEAR = 1, GUN_CIRCULAR = 2, GUN_GF = 3, GUN_KNN = 4, GUN_AS = 5;
    static final int GUN_COUNT = 6;
    static final String[] GUN_NAMES = {"head-on", "linear", "circular", "guessfactor", "knn", "anti-surfer"};
    static final double[] KNN_W = {3, 4, 1.5, 2, 2.5, 1, 2, 2};

    // ------------------------------------------------------------------ memoria entre rounds
    // O mesmo objeto Bot vive a partida inteira, entao estes campos acumulam aprendizado.
    final Map<String, EnemyStats> statsByName = new HashMap<>();
    final double[] surfFlat = new double[BINS];                 // onde ja fomos atingidos
    final double[][][] surfSeg = new double[DIST_SEGS][3][BINS]; // ... por tempo de voo e potencia
    final double[] surfVisit = new double[BINS];                // onde estavamos quando as ondas passaram
    double hitsLogged, visitsLogged;
    final Random rnd = new Random();
    int shotsFired, shotsHit, enemyShots, enemyHits, skippedTurns, slowTurns;
    double maxThinkMs;

    // ------------------------------------------------------------------ estado do round
    enum Mode { DUEL, MELEE }

    Mode mode;
    final Map<Integer, Enemy> enemies = new HashMap<>();
    Enemy target;
    final List<GunWave> gunWaves = new ArrayList<>();
    final List<EnemyWave> enemyWaves = new ArrayList<>();
    final Map<Integer, double[]> myHist = new HashMap<>(); // turno -> {x, y, sentido lateral}
    int moveDir = 1;               // sentido da orbita (+1 anti-horario, -1 horario)
    boolean rammer;                // o inimigo do duelo esta tentando colidir?
    int lastMoveChange;
    double destX, destY, lastDestX, lastDestY;
    int lastDestTurn;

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
        myHist.clear();
        target = null;
        destX = lastDestX = getX();
        destY = lastDestY = getY();
        lastDestTurn = -100;

        while (isRunning()) {
            long t0 = System.nanoTime();
            recordMyState();
            think();
            double ms = (System.nanoTime() - t0) / 1e6;
            maxThinkMs = Math.max(maxThinkMs, ms);
            if (ms > 15) slowTurns++;
            go();
        }
    }

    /** Guarda nossa posicao e sentido lateral (em relacao ao alvo) para referenciar as ondas inimigas. */
    void recordMyState() {
        int now = getTurnNumber();
        double[] prev = myHist.get(now - 1);
        int ld = prev != null ? (int) prev[2] : 1;
        if (target != null) {
            double lat = getSpeed() * Math.sin(Math.toRadians(getDirection() - absAngle(target.x, target.y, getX(), getY())));
            if (Math.abs(lat) > 0.5) ld = lat > 0 ? 1 : -1;
        }
        myHist.put(now, new double[]{getX(), getY(), ld});
        myHist.remove(now - 80);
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
        Enemy en = enemies.computeIfAbsent(e.getScannedBotId(), Enemy::new);
        if (en.name == null) en.name = safeName(e.getScannedBotId());

        boolean hadPrev = en.lastSeen >= 0;
        int dt = Math.max(1, now - en.lastSeen);
        double drop = en.energy - e.getEnergy();
        // Dano de bala do turno anterior so aparece agora (o radar le a energia antes das balas).
        for (Iterator<double[]> it = en.pendingAdj.iterator(); it.hasNext(); ) {
            double[] a = it.next();
            if (a[0] < now) {
                drop += a[1];
                it.remove();
            }
        }
        if (hadPrev && Math.abs(en.speed) > 1 && e.getSpeed() == 0 && nearWall(e.getX(), e.getY(), BOT_HALF + 2)) {
            drop -= Math.max(0, Math.abs(en.speed) / 2 - 1); // dano de batida na parede
        }

        double prevX = en.x, prevY = en.y;
        if (hadPrev) {
            double dHead = normRel(e.getDirection() - en.direction);
            en.turnRate = clamp(dHead / dt, -10, 10);
            en.accel = (Math.abs(e.getSpeed()) - Math.abs(en.speed)) / dt;
        } else {
            en.turnRate = 0;
            en.accel = 0;
        }
        if (Math.abs(e.getSpeed() - en.speed) > 0.5 || Math.signum(e.getSpeed()) != Math.signum(en.speed)) en.tsc = 0;
        else en.tsc += dt;
        en.x = e.getX();
        en.y = e.getY();
        en.direction = e.getDirection();
        en.speed = e.getSpeed();
        en.energy = e.getEnergy();
        en.lastSeen = now;
        en.trail.addLast(new double[]{en.x, en.y});
        if (en.trail.size() > 11) en.trail.removeFirst();

        // Deteccao de disparo inimigo: queda de energia entre 0.1 e 3 nao explicada por outra causa.
        if (getEnemyCount() <= 1 && hadPrev && dt == 1 && drop > 0.0999 && drop < 3.0001) {
            spawnEnemyWave(drop, prevX, prevY, now - 1);
        }

        // Uma onda de mira por tick em que vemos o alvo (alimenta o aprendizado das armas).
        if (target == null) target = en;
        if (target.id == en.id) spawnGunWave(en, now);
    }

    @Override
    public void onBulletHit(BulletHitBotEvent e) {
        shotsHit++;
        Enemy en = enemies.get(e.getVictimId());
        if (en != null) en.pendingAdj.add(new double[]{getTurnNumber(), -e.getDamage()});
    }

    @Override
    public void onBulletFired(BulletFiredEvent e) {
        shotsFired++;
    }

    @Override
    public void onHitByBullet(HitByBulletEvent e) {
        enemyHits++;
        Enemy en = enemies.get(e.getBullet().getOwnerId());
        if (en != null) en.pendingAdj.add(new double[]{getTurnNumber(), 3 * e.getBullet().getPower()});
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
        // Colisao custa 0.6 aos dois (ja aparece no scan deste turno).
        Enemy en = enemies.get(e.getVictimId());
        if (en != null) en.energy -= 0.6;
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
    public void onSkippedTurn(SkippedTurnEvent e) {
        skippedTurns++;
    }

    @Override
    public void onRoundEnded(RoundEndedEvent e) {
        String line = String.format("[Sentinela] round %d: nossa precisao %.1f%% | inimigo acertou %d de %d tiros detectados"
                        + " | turnos perdidos %d (lentos %d, max %.1f ms) | armas: %s%n",
                e.getRoundNumber(), 100.0 * shotsHit / Math.max(1, shotsFired), enemyHits, enemyShots,
                skippedTurns, slowTurns, maxThinkMs, gunReport());
        System.out.print(line);
        String logFile = System.getenv("SENTINELA_LOG"); // diagnostico opcional para o banco de testes
        if (logFile != null) {
            try (java.io.FileWriter fw = new java.io.FileWriter(logFile, true)) {
                fw.write(line);
            } catch (java.io.IOException ignored) {
            }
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
        //    (o servidor dispara com a direcao atual do canhao, antes de aplicar o giro deste turno)
        if (getGunHeat() == 0 && en.aimAngle != null && power >= 0.1 && getEnergy() > power + 0.1) {
            double tolerance = Math.max(0.8, Math.toDegrees(Math.atan(BOT_HALF * 0.75 / dist)));
            if (Math.abs(normRel(en.aimAngle - getGunDirection())) <= tolerance) {
                if (setFire(power) && en.aimWave != null) en.aimWave.weight = 1.0; // onda "real"
            }
        }

        // 2) Calcula a nova mira com a arma virtual de melhor desempenho contra este inimigo.
        EnemyStats st = stats(en);
        GunWave w = lastGunWave(en);
        double aim;
        if (w != null && w.fireTurn == now + 1) {
            aim = w.angles[st.bestGun()];
            en.aimWave = w;
        } else {
            aim = predictAngle(en, calcBulletSpeed(power), true, getX(), getY());
            en.aimWave = null;
        }
        en.aimAngle = aim;
        setTurnGunLeft(normRel(aim - getGunDirection()));
    }

    /** Gestao de energia: forca do tiro conforme distancia, precisao e energia de cada um. */
    double choosePower(Enemy en, double dist) {
        double hitRate = shotsFired >= 15 ? (double) shotsHit / shotsFired : 0.18;
        double power;
        if (mode == Mode.MELEE) {
            power = dist < 200 ? 3.0 : dist < 450 ? 2.4 : 1.8;
        } else {
            power = dist < 140 ? 3.0 : dist < 300 ? 2.4 : 1.95;
            if (hitRate > 0.28) power += 0.4;
            else if (hitRate < 0.10) power -= 0.4;
        }
        // Nao gasta mais do que o necessario para matar.
        double killPower = en.energy <= 4 ? en.energy / 4.0 : (en.energy + 2) / 6.0;
        power = Math.min(power, killPower + 0.05);
        // Economia quando estamos fracos: nunca se desabilitar atirando.
        double me = getEnergy();
        if (me < 25) power = Math.min(power, me / 9.0);
        if (me < 4) power = Math.min(power, 0.1);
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
        // A bala mirada agora so sai no proximo turno, da posicao que teremos entao: a onda parte dali.
        double srcX = getX() + Math.cos(Math.toRadians(getDirection())) * getSpeed();
        double srcY = getY() + Math.sin(Math.toRadians(getDirection())) * getSpeed();
        double dist = dist(srcX, srcY, en.x, en.y);
        double power = choosePower(en, dist);
        double bulletSpeed = calcBulletSpeed(power);
        double absBearing = absAngle(srcX, srcY, en.x, en.y);
        double latVel = en.speed * Math.sin(Math.toRadians(en.direction - absBearing));
        double advVel = -en.speed * Math.cos(Math.toRadians(en.direction - absBearing));
        if (Math.abs(latVel) > 0.3) en.latDir = latVel > 0 ? 1 : -1;

        GunWave w = new GunWave();
        w.enemy = en;
        w.srcX = srcX;
        w.srcY = srcY;
        w.fireTurn = now + 1;
        w.bulletSpeed = bulletSpeed;
        w.directAngle = absBearing;
        w.latDir = en.latDir;
        w.weight = 0.1;
        double flight = dist / bulletSpeed;
        w.distSeg = (int) clamp(flight / 12, 0, DIST_SEGS - 1);
        double absLat = Math.abs(latVel);
        w.latSeg = absLat < 1 ? 0 : absLat < 3 ? 1 : absLat < 5 ? 2 : absLat < 7 ? 3 : 4;
        w.accSeg = en.accel < -0.5 ? 0 : en.accel > 0.5 ? 2 : 1;
        double fwd = wallRoom(srcX, srcY, absBearing, dist, en.latDir, bulletSpeed);
        double rev = wallRoom(srcX, srcY, absBearing, dist, -en.latDir, bulletSpeed);
        w.wallSeg = fwd < 0.35 ? 0 : fwd < 0.7 ? 1 : fwd < 1.05 ? 2 : 3;
        double moved = en.trail.size() > 1 ? dist(en.trail.getFirst()[0], en.trail.getFirst()[1], en.x, en.y) : 0;
        w.features = new double[]{
                Math.min(1, flight / 80), absLat / 8, (advVel + 8) / 16, clamp((en.accel + 2) / 3, 0, 1),
                fwd / 1.5, rev / 1.5, Math.min(1, en.tsc / flight), Math.min(1, moved / 80)};

        EnemyStats st = stats(en);
        double maxEsc = maxEscapeAngle(bulletSpeed);
        w.angles[GUN_HEAD_ON] = absBearing;
        w.angles[GUN_LINEAR] = predictAngle(en, bulletSpeed, false, srcX, srcY);
        w.angles[GUN_CIRCULAR] = predictAngle(en, bulletSpeed, true, srcX, srcY);
        w.angles[GUN_GF] = absBearing + w.latDir * st.bestGf(w) * maxEsc;
        w.angles[GUN_KNN] = absBearing + w.latDir * st.knnGf(w.features, Math.toDegrees(Math.atan(BOT_HALF / dist)) / maxEsc) * maxEsc;
        w.angles[GUN_AS] = absBearing + w.latDir * st.antiSurferGf(w) * maxEsc;

        gunWaves.add(w);
    }

    /** Fracao do angulo de escape maximo que o alvo tem antes de bater na parede (0 a 1.5). */
    double wallRoom(double sx, double sy, double absBearing, double dist, int dir, double bulletSpeed) {
        double m = maxEscapeAngle(bulletSpeed);
        for (int i = 1; i <= 15; i++) {
            double a = Math.toRadians(absBearing + dir * m * i / 10.0);
            double px = sx + Math.cos(a) * dist, py = sy + Math.sin(a) * dist;
            if (px < BOT_HALF || py < BOT_HALF || px > getArenaWidth() - BOT_HALF || py > getArenaHeight() - BOT_HALF) {
                return (i - 1) / 10.0;
            }
        }
        return 1.5;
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
            if (traveled < d) continue;

            double actual = absAngle(w.srcX, w.srcY, en.x, en.y);
            double maxEsc = maxEscapeAngle(w.bulletSpeed);
            double gf = clamp(normRel(actual - w.directAngle) / maxEsc * w.latDir, -1, 1);
            int bin = (int) Math.round(gf * MID) + MID;

            EnemyStats st = stats(en);
            st.learn(w, bin, gf);

            double hitTol = Math.toDegrees(Math.atan(BOT_HALF / d));
            for (int g = 0; g < GUN_COUNT; g++) {
                boolean hit = Math.abs(normRel(w.angles[g] - actual)) <= hitTol;
                st.gunScore[g] = st.gunScore[g] * (1 - 0.03 * w.weight) + (hit ? w.weight : 0);
            }
            it.remove();
        }
    }

    /** Mira linear (turnRate=0) ou circular: simula o inimigo tick a tick ate a bala chegar. */
    double predictAngle(Enemy en, double bulletSpeed, boolean circular, double myX, double myY) {
        double x = en.x, y = en.y, h = en.direction, v = en.speed;
        double turn = circular ? en.turnRate : 0;
        double minX = BOT_HALF, minY = BOT_HALF;
        double maxX = getArenaWidth() - BOT_HALF, maxY = getArenaHeight() - BOT_HALF;
        for (int t = 1; t < 120; t++) {
            x += Math.cos(Math.toRadians(h)) * v; // anda na direcao antiga, depois gira
            y += Math.sin(Math.toRadians(h)) * v;
            h += turn;
            if (x < minX || x > maxX || y < minY || y > maxY) {
                x = clamp(x, minX, maxX);
                y = clamp(y, minY, maxY);
                break; // vai bater na parede: para ali
            }
            if ((t - 1) * bulletSpeed >= dist(myX, myY, x, y)) break; // a bala sai 1 turno depois
        }
        return absAngle(myX, myY, x, y);
    }

    // ================================================================== movimento: duelo
    void moveDuel(int now) {
        if (target == null) {
            driveTo(getArenaWidth() / 2.0, getArenaHeight() / 2.0, 6);
            return;
        }
        if (target.energy == 0 && enemyWaves.isEmpty()) {
            // Inimigo desabilitado: chega perto para nao errar.
            driveTo(target.x, target.y, 8);
            return;
        }
        // Deteccao de rammer: vem na nossa direcao, rapido, de perto.
        double distE = distanceTo(target.x, target.y);
        double adv = -target.speed * Math.cos(Math.toRadians(target.direction - absAngle(getX(), getY(), target.x, target.y)));
        target.ramScore = target.ramScore * 0.95 + (adv > 4.5 && distE < 350 ? 0.05 : 0);
        rammer = target.ramScore > 0.45;
        EnemyWave w1 = null, w2 = null;
        double t1 = Double.MAX_VALUE, t2 = Double.MAX_VALUE;
        for (EnemyWave w : enemyWaves) {
            double t = (dist(w.srcX, w.srcY, getX(), getY()) - w.traveled(now)) / w.speed;
            if (t < -1) continue;
            if (t < t1) { w2 = w1; t2 = t1; w1 = w; t1 = t; }
            else if (t < t2) { w2 = w; t2 = t; }
        }
        if (w1 == null) {
            // Sem tiros vindo: orbita com inversoes aleatorias para nao ser previsivel.
            if (now - lastMoveChange > 20 + rnd.nextInt(40) && rnd.nextDouble() < 0.05) flipDirection(now);
            driveOrbit(target.x, target.y, moveDir, 8);
            return;
        }
        // Wave surfing "verdadeiro": a cada tick escolhe a opcao de menor perigo.
        // Opcoes: seguir, inverter, parar (instantaneo no Tank Royale) e meia velocidade nos dois sentidos.
        int[] dirs = {moveDir, -moveDir, moveDir, moveDir, -moveDir};
        double[] speeds = {8, 8, 0, 4, 4};
        double best = Double.MAX_VALUE;
        int bi = 0;
        for (int i = 0; i < 5; i++) {
            if (rammer && speeds[i] < 8) continue; // contra rammer, parar e suicidio
            double d = surfDanger(w1, w2, dirs[i], speeds[i], now);
            if (dirs[i] != moveDir) d *= 1.02; // leve preferencia por nao inverter a toa
            if (d < best) {
                best = d;
                bi = i;
            }
        }
        if (dirs[bi] != moveDir) flipDirection(now);
        driveOrbit(w1.srcX, w1.srcY, moveDir, speeds[bi]);
    }

    /** Perigo de uma opcao: simula a nossa fisica ate cada onda passar e consulta o histograma. */
    double surfDanger(EnemyWave w1, EnemyWave w2, int dir, double maxSpeed, int now) {
        double[] s = {getX(), getY(), getDirection(), getSpeed()};
        int t = now;
        double total = 0;
        EnemyWave[] ws = {w1, w2};
        for (int k = 0; k < 2 && ws[k] != null; k++) {
            EnemyWave w = ws[k];
            for (int i = 0; i < 130; i++) {
                if (w.traveled(t) > dist(w.srcX, w.srcY, s[0], s[1]) - BOT_HALF) break;
                step(s, w.srcX, w.srcY, dir, k == 0 ? maxSpeed : 8);
                t++;
            }
            double d = dist(w.srcX, w.srcY, s[0], s[1]);
            int center = w.binOf(s[0], s[1]);
            int width = (int) Math.ceil(Math.toDegrees(Math.atan(BOT_HALF / d)) / maxEscapeAngle(w.speed) * MID);
            double[] seg = surfSeg[(int) clamp(d / w.speed / 12, 0, DIST_SEGS - 1)][w.powerSeg()];
            // Flattener: se o inimigo acerta muito, tambem evita onde costumamos estar.
            double visitScale = flattenerOn() ? hitsLogged / Math.max(1.0, visitsLogged) : 0;
            double v = 0;
            for (int b = Math.max(0, center - width); b <= Math.min(BINS - 1, center + width); b++) {
                v += surfFlat[b] + 2 * seg[b] + prior(b) + 1.5 * visitScale * surfVisit[b];
            }
            double flight = Math.max(1, (d - w.traveled(now)) / w.speed);
            total += v * bulletDamage(w.power) / flight * (k == 0 ? 1 : 0.4);
        }
        // Ficar perto demais do inimigo aumenta o perigo (menos tempo de reacao).
        double de = dist(s[0], s[1], target.x, target.y);
        return total * (1 + Math.max(0, (260 - de) / 140));
    }

    /** Prior antes de aprender: inimigo mira direto (GF 0) ou linear (GF ~ +0.8). */
    static double prior(int b) {
        return 0.25 / (1 + Math.abs(b - MID)) + 0.1 / (1 + Math.abs(b - (MID + 18)));
    }

    /** Um tick da fisica do Tank Royale: nova velocidade, anda na direcao antiga, depois gira. */
    void step(double[] s, double sx, double sy, int dir, double maxSpeed) {
        double want = orbitHeading(s[0], s[1], sx, sy, dir);
        double turn = normRel(want - s[2]);
        double sign = 1;
        if (Math.abs(turn) > 90) {
            turn = normRel(turn + 180);
            sign = -1;
        }
        s[3] = trSpeed(s[3], maxSpeed == 0 ? 0 : speedCommand(s[3], maxSpeed * sign));
        s[0] += Math.cos(Math.toRadians(s[2])) * s[3];
        s[1] += Math.sin(Math.toRadians(s[2])) * s[3];
        double maxTurn = 10 - 0.75 * Math.abs(s[3]);
        s[2] += clamp(turn, -maxTurn, maxTurn);
        double cx = clamp(s[0], BOT_HALF, getArenaWidth() - BOT_HALF);
        double cy = clamp(s[1], BOT_HALF, getArenaHeight() - BOT_HALF);
        if (cx != s[0] || cy != s[1]) s[3] = 0;
        s[0] = cx;
        s[1] = cy;
    }

    /** Para inverter o sentido, mandar velocidade 0 primeiro e mais rapido que mandar -8 direto. */
    static double speedCommand(double v, double wanted) {
        return (v * wanted < 0 && Math.abs(v) > 2) ? 0 : wanted;
    }

    /** Rumo de orbita ao redor de (sx,sy): perpendicular, com desvio para manter a distancia ideal. */
    double orbitHeading(double x, double y, double sx, double sy, int dir) {
        double d = dist(x, y, sx, sy);
        double off = clamp((IDEAL_DIST_DUEL - d) / 8, -30, 30); // > 0 afasta, < 0 aproxima
        if (d < 180) off = 45;
        if (rammer) off = clamp((600 - d) / 5, 30, 70);
        return wallSmooth(x, y, absAngle(x, y, sx, sy) + dir * (90 + off), dir);
    }

    void driveOrbit(double sx, double sy, int dir, double maxSpeed) {
        double heading = orbitHeading(getX(), getY(), sx, sy, dir);
        double turn = normRel(heading - getDirection());
        double sign = 1;
        if (Math.abs(turn) > 90) {
            turn = normRel(turn + 180);
            sign = -1;
        }
        setTurnLeft(turn);
        setTargetSpeed(maxSpeed == 0 ? 0 : speedCommand(getSpeed(), maxSpeed * sign));
    }

    void spawnEnemyWave(double power, double srcX, double srcY, int fireTurn) {
        // O inimigo mirou com informacao de ~2 ticks atras (o canhao dispara antes de girar).
        double[] ref = myHist.get(fireTurn - 1);
        if (ref == null) ref = myHist.get(fireTurn);
        if (ref == null) return;
        EnemyWave w = new EnemyWave();
        w.srcX = srcX;
        w.srcY = srcY;
        w.fireTurn = fireTurn;
        w.power = power;
        w.speed = calcBulletSpeed(power);
        w.directAngle = absAngle(srcX, srcY, ref[0], ref[1]);
        w.latDir = (int) ref[2];
        enemyWaves.add(w);
        enemyShots++;
    }

    void updateEnemyWaves(int now) {
        for (EnemyWave w : enemyWaves) {
            // Registra onde estavamos quando cada onda passou (estatistica do flattener).
            if (!w.visited && w.traveled(now) > dist(w.srcX, w.srcY, getX(), getY())) {
                w.visited = true;
                int b = w.binOf(getX(), getY());
                for (int i = 0; i < BINS; i++) surfVisit[i] = surfVisit[i] * 0.995 + 1.0 / (1 + (i - b) * (i - b));
                visitsLogged = visitsLogged * 0.995 + 1;
            }
        }
        enemyWaves.removeIf(w -> w.traveled(now) > dist(w.srcX, w.srcY, getX(), getY()) + 50);
    }

    boolean flattenerOn() {
        return enemyShots >= 25 && enemyHits > 0.09 * enemyShots;
    }

    /** Aprendizado da esquiva: marca no histograma o GuessFactor em que a bala nos atingiu. */
    void learnFromEnemyBullet(double bx, double by, double power) {
        int now = getTurnNumber();
        EnemyWave hit = null;
        double bestErr = 50;
        for (EnemyWave w : enemyWaves) {
            if (Math.abs(w.power - power) > 0.15) continue;
            double err = Math.abs(w.traveled(now) - dist(w.srcX, w.srcY, bx, by));
            if (err < bestErr) {
                bestErr = err;
                hit = w;
            }
        }
        if (hit == null) return;
        int idx = hit.binOf(bx, by);
        double[] seg = surfSeg[(int) clamp(dist(hit.srcX, hit.srcY, bx, by) / hit.speed / 12, 0, DIST_SEGS - 1)][hit.powerSeg()];
        for (int i = 0; i < BINS; i++) {
            double k = 1.0 / (1 + Math.pow(i - idx, 2));
            surfFlat[i] += k;
            seg[i] += k;
        }
        hitsLogged++;
        enemyWaves.remove(hit);
    }

    // ================================================================== movimento: melee
    void moveMelee(int now) {
        double distDest = dist(getX(), getY(), destX, destY);
        if (distDest < 25 || now - lastDestTurn > 25) {
            // Risco minimo: sorteia pontos ao redor e vai para o menos perigoso.
            double nearest = 1e9;
            for (Enemy en : enemies.values()) nearest = Math.min(nearest, dist(getX(), getY(), en.x, en.y));
            double radius = clamp(nearest * 0.8, 100, 220);
            double bestRisk = meleeRisk(destX, destY, now) * 1.1;
            double bx = destX, by = destY;
            for (int i = 0; i < 36; i++) {
                double a = Math.toRadians(rnd.nextDouble() * 360);
                double r = radius * (0.4 + rnd.nextDouble() * 0.6);
                double px = clamp(getX() + Math.cos(a) * r, 40, getArenaWidth() - 40);
                double py = clamp(getY() + Math.sin(a) * r, 40, getArenaHeight() - 40);
                double risk = meleeRisk(px, py, now);
                if (risk < bestRisk) {
                    bestRisk = risk;
                    bx = px;
                    by = py;
                }
            }
            if (bx != destX || by != destY) {
                lastDestX = getX();
                lastDestY = getY();
            }
            destX = bx;
            destY = by;
            lastDestTurn = now;
        }
        driveTo(destX, destY, 8);
    }

    double meleeRisk(double px, double py, int now) {
        double risk = 0;
        for (Enemy en : enemies.values()) {
            if (now - en.lastSeen > 40) continue;
            double d = dist(px, py, en.x, en.y);
            // Inimigo que esta mais perto de nos do que de qualquer outro tende a nos escolher.
            double focus = 1;
            for (Enemy o : enemies.values()) {
                if (o != en && dist(o.x, o.y, en.x, en.y) < d * 0.9) {
                    focus = 0.6;
                    break;
                }
            }
            double lineOfFire = Math.abs(Math.cos(Math.toRadians(absAngle(px, py, getX(), getY()) - absAngle(px, py, en.x, en.y))));
            risk += Math.min(en.energy, getEnergy() * 1.5 + 20) * (1 + lineOfFire) * focus / (d * d);
        }
        risk += 0.25 / (dist(px, py, lastDestX, lastDestY) + 1);
        double dc = Math.max(50, dist(px, py, getArenaWidth() / 2.0, getArenaHeight() / 2.0));
        risk += 60.0 / (dc * dc);
        return risk;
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
        if (Math.abs(turn) > 60 && speed > 0) v = Math.min(v, 3);
        setTargetSpeed(speedCommand(getSpeed(), v * sign));
    }

    void driveTo(double tx, double ty, double speed) {
        drive(wallSmooth(getX(), getY(), absAngle(getX(), getY(), tx, ty), 1), speed);
    }

    /** Wall smoothing: gira o rumo ate que uma "vara" a frente nao saia da arena. */
    double wallSmooth(double x, double y, double heading, int dir) {
        double h = heading;
        for (int i = 0; i < 60; i++) {
            double px = x + Math.cos(Math.toRadians(h)) * WALL_STICK;
            double py = y + Math.sin(Math.toRadians(h)) * WALL_STICK;
            if (inField(px, py)) return h;
            h -= dir * 4;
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
            sb.append(entry.getKey()).append("->").append(GUN_NAMES[entry.getValue().bestGun()]).append(' ');
        }
        return sb.toString().trim();
    }

    /** Regra de velocidade do servidor Tank Royale 1.4.0. */
    static double trSpeed(double s, double t) {
        if (s < 0) return -trSpeed(-s, -t);
        if (s > 0) {
            if (Math.signum(s) == Math.signum(t)) {
                double d = t - s;
                return d >= 0 ? Math.min(s + Math.min(d, 1), 8) : Math.max(s + Math.max(d, -2), -8);
            }
            if (t == 0) return 0;
            return s / 2 - 1;
        }
        double d = t - s;
        double m = Math.min(Math.abs(d), 1);
        return d >= 0 ? Math.min(s + m, 8) : Math.max(s - m, -8);
    }

    static double bulletDamage(double p) {
        return 4 * p + Math.max(0, 2 * (p - 1));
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
        double x, y, direction, speed, energy = 100, turnRate, accel, ramScore;
        int lastSeen = -1, tsc;
        int latDir = 1;
        Double aimAngle;
        GunWave aimWave;
        final List<double[]> pendingAdj = new ArrayList<>(); // {turno, ajuste de energia}
        final ArrayDeque<double[]> trail = new ArrayDeque<>();

        Enemy(int id) {
            this.id = id;
        }
    }

    /** Conhecimento aprendido sobre um inimigo (persiste entre rounds). */
    static class EnemyStats {
        final double[][] gfLat = new double[LAT_SEGS][BINS];
        final double[][][][] gfMid = new double[DIST_SEGS][LAT_SEGS][ACC_SEGS][BINS];
        final double[][][][][] gfFine = new double[DIST_SEGS][LAT_SEGS][ACC_SEGS][WALL_SEGS][BINS];
        final double[][][] antiSurf = new double[DIST_SEGS][LAT_SEGS][BINS];
        final List<double[]> knnLog = new ArrayList<>();
        // Prior: comeca confiando um pouco mais na mira circular.
        final double[] gunScore = {0.0, 0.3, 0.6, 0.4, 0.5, 0.0};

        void learn(GunWave w, int bin, double gf) {
            addKernel(gfLat[w.latSeg], bin, w.weight, 0.002);
            addKernel(gfMid[w.distSeg][w.latSeg][w.accSeg], bin, w.weight, 0.01);
            addKernel(gfFine[w.distSeg][w.latSeg][w.accSeg][w.wallSeg], bin, w.weight, 0.02);
            if (w.weight >= 1) addKernel(antiSurf[w.distSeg][w.latSeg], bin, 1, 0.3); // so tiros reais, memoria curta
            double[] p = Arrays.copyOf(w.features, w.features.length + 1);
            p[w.features.length] = gf;
            knnLog.add(p);
            if (knnLog.size() > 20000) knnLog.remove(0);
        }

        static void addKernel(double[] h, int b, double weight, double decay) {
            for (int i = 0; i < BINS; i++) h[i] = h[i] * (1 - decay * weight) + weight / (1 + (i - b) * (i - b));
        }

        double bestGf(GunWave w) {
            double[] a = gfLat[w.latSeg], b = gfMid[w.distSeg][w.latSeg][w.accSeg];
            double[] c = gfFine[w.distSeg][w.latSeg][w.accSeg][w.wallSeg];
            int best = MID;
            double bv = -1;
            for (int i = 0; i < BINS; i++) {
                double v = a[i] + 2 * b[i] + 3 * c[i];
                if (v > bv) {
                    bv = v;
                    best = i;
                }
            }
            return (best - MID) / (double) MID;
        }

        double antiSurferGf(GunWave w) {
            double[] a = antiSurf[w.distSeg][w.latSeg];
            int best = MID;
            for (int i = 0; i < BINS; i++) if (a[i] > a[best]) best = i;
            return (best - MID) / (double) MID;
        }

        /** KNN: K vizinhos mais proximos da situacao atual e o GuessFactor de maior densidade. */
        double knnGf(double[] f, double bandwidth) {
            int n = knnLog.size();
            if (n == 0) return 0;
            int k = (int) clamp(n / 10, 1, 40);
            PriorityQueue<double[]> pq = new PriorityQueue<>((x, y) -> Double.compare(y[0], x[0]));
            for (double[] p : knnLog) {
                double d = 0;
                for (int i = 0; i < f.length; i++) {
                    double x = (p[i] - f[i]) * KNN_W[i];
                    d += x * x;
                }
                if (pq.size() < k) pq.add(new double[]{d, p[f.length]});
                else if (d < pq.peek()[0]) {
                    pq.poll();
                    pq.add(new double[]{d, p[f.length]});
                }
            }
            double best = 0, bv = -1;
            for (double[] a : pq) {
                double dens = 0;
                for (double[] b : pq) {
                    double u = (a[1] - b[1]) / Math.max(0.02, bandwidth);
                    dens += Math.exp(-0.5 * u * u) / (1 + Math.sqrt(b[0]));
                }
                if (dens > bv) {
                    bv = dens;
                    best = a[1];
                }
            }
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
        int fireTurn, latDir, distSeg, latSeg, accSeg, wallSeg;
        double[] features;
        final double[] angles = new double[GUN_COUNT];
    }

    static class EnemyWave {
        double srcX, srcY, speed, power, directAngle;
        int fireTurn, latDir;
        boolean visited;

        double traveled(int t) {
            return (t - fireTurn) * speed;
        }

        int binOf(double x, double y) {
            double gf = clamp(normRel(absAngle(srcX, srcY, x, y) - directAngle) / maxEscapeAngle(speed) * latDir, -1, 1);
            return (int) Math.round(gf * MID) + MID;
        }

        int powerSeg() {
            return power < 1.5 ? 0 : power < 2.5 ? 1 : 2;
        }
    }
}
