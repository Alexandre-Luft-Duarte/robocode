import dev.robocode.tankroyale.botapi.Bot;
import dev.robocode.tankroyale.botapi.events.*;
import dev.robocode.tankroyale.botapi.graphics.Color;

import java.util.*;

/**
 * Ondulante: oponente de referencia FORTE para duelos (benchmark).
 *
 * Movimento: wave surfing "verdadeiro" (avalia a cada tick seguir / inverter / parar contra as duas
 * ondas mais proximas, com previsao fisica exata do Tank Royale e estatistica segmentada).
 * Mira: GuessFactor com tres segmentacoes combinadas (rolling average) e ondas a cada tick.
 */
public class Ondulante extends Bot {
    public static void main(String[] a) { new Ondulante().start(); }

    static final int BINS = 47, MID = 23;
    static final double R = 18;
    // ---------------- memoria entre rounds
    final double[][] surfFlat = new double[1][BINS];
    final double[][][] surfDist = new double[5][3][BINS];
    final double[][] g1 = new double[5][BINS];
    final double[][][][] g2 = new double[5][5][3][BINS];
    final double[][][][][][] g3 = new double[5][5][3][4][4][BINS];
    final Random rnd = new Random();

    // ---------------- estado do round
    double ex, ey, eHead, eSpeed, eEnergy = 100, prevEx, prevEy, prevESpeed;
    int lastScan = -100, eLatDir = 1, eTsc = 0;
    double eLastV;
    final List<double[]> adjust = new ArrayList<>(); // {turn, amount}
    final List<Wave> eWaves = new ArrayList<>();
    final List<GWave> gWaves = new ArrayList<>();
    final Map<Integer, double[]> myHist = new HashMap<>(); // turn -> x,y,latDir
    int orbitDir = 1;

    public void run() {
        setBodyColor(Color.fromRgb(0x20, 0x60, 0x20));
        setTurretColor(Color.fromRgb(0x10, 0x30, 0x10));
        setRadarColor(Color.WHITE);
        setAdjustGunForBodyTurn(true);
        setAdjustRadarForGunTurn(true);
        setAdjustRadarForBodyTurn(true);
        eWaves.clear(); gWaves.clear(); adjust.clear(); myHist.clear();
        lastScan = -100; eEnergy = 100;
        setTurnRadarLeft(Double.POSITIVE_INFINITY);
        while (isRunning()) {
            int now = getTurnNumber();
            double lat = 0;
            if (lastScan > -100) {
                double ab = ang(ex, ey, getX(), getY());
                lat = getSpeed() * Math.sin(Math.toRadians(getDirection() - ab));
            }
            double[] prev = myHist.get(now - 1);
            int ld = lat > 0.5 ? 1 : lat < -0.5 ? -1 : (prev != null ? (int) prev[2] : 1);
            myHist.put(now, new double[]{getX(), getY(), ld});
            myHist.remove(now - 60);
            if (now - lastScan <= 2) {
                double rt = norm(ang(getX(), getY(), ex, ey) - getRadarDirection());
                setTurnRadarLeft(rt + Math.signum(rt == 0 ? 1 : rt) * 20);
                updateGunWaves(now);
                aimAndFire(now);
                surf(now);
            } else {
                setTurnRadarLeft(45);
            }
            eWaves.removeIf(w -> w.traveled(getTurnNumber()) > dist(w.sx, w.sy, getX(), getY()) + 40);
            go();
        }
    }

    // ================================================================== percepcao
    public void onScannedBot(ScannedBotEvent e) {
        int now = getTurnNumber();
        boolean had = now - lastScan <= 3;
        double drop = eEnergy - e.getEnergy();
        // eventos de bala do turno anterior so aparecem na energia deste scan
        for (Iterator<double[]> it = adjust.iterator(); it.hasNext(); ) {
            double[] a = it.next();
            if (a[0] < now) { drop += a[1]; it.remove(); }
        }
        prevEx = ex; prevEy = ey; prevESpeed = eSpeed;
        double newSpeed = e.getSpeed();
        if (had && Math.abs(prevESpeed) > 1 && newSpeed == 0 && nearWall(e.getX(), e.getY(), R + 2)) {
            drop -= Math.max(0, Math.abs(prevESpeed) / 2 - 1);
        }
        if (Math.abs(newSpeed - eLastV) > 0.5 || Math.signum(newSpeed) != Math.signum(eLastV)) eTsc = 0; else eTsc++;
        eLastV = newSpeed;
        ex = e.getX(); ey = e.getY(); eHead = e.getDirection(); eSpeed = newSpeed; eEnergy = e.getEnergy();
        if (had && now - lastScan == 1 && drop > 0.0999 && drop < 3.0001) {
            double[] ref = myHist.get(now - 2);
            if (ref == null) ref = myHist.get(now - 1);
            if (ref != null) {
                Wave w = new Wave();
                w.sx = prevEx; w.sy = prevEy; w.fireTurn = now - 1; w.power = drop;
                w.speed = 20 - 3 * drop;
                w.direct = ang(prevEx, prevEy, ref[0], ref[1]);
                w.latDir = (int) ref[2];
                eWaves.add(w);
            }
        }
        lastScan = now;
        spawnGunWave(now);
    }

    public void onBulletHit(BulletHitBotEvent e) {
        adjust.add(new double[]{getTurnNumber(), -e.getDamage()});
    }

    public void onHitByBullet(HitByBulletEvent e) {
        double p = e.getBullet().getPower();
        adjust.add(new double[]{getTurnNumber(), 3 * p});
        logHit(e.getBullet().getX(), e.getBullet().getY(), p);
    }

    public void onBulletHitBullet(BulletHitBulletEvent e) {
        logHit(e.getHitBullet().getX(), e.getHitBullet().getY(), e.getHitBullet().getPower());
    }

    public void onHitBot(HitBotEvent e) {
        eEnergy -= 0.6;
    }

    // ================================================================== surfing
    void logHit(double bx, double by, double power) {
        int now = getTurnNumber();
        Wave hit = null;
        double best = 50;
        for (Wave w : eWaves) {
            if (Math.abs(w.power - power) > 0.15) continue;
            double err = Math.abs(w.traveled(now) - dist(w.sx, w.sy, bx, by));
            if (err < best) { best = err; hit = w; }
        }
        if (hit == null) return;
        int b = hit.binOf(bx, by);
        int ds = distSeg(dist(hit.sx, hit.sy, bx, by) / hit.speed);
        addKernel(surfFlat[0], b, 1, 0);
        addKernel(surfDist[ds][hit.speedSeg()], b, 1, 0);
        eWaves.remove(hit);
    }

    void surf(int now) {
        Wave w1 = null, w2 = null;
        double t1 = 1e9, t2 = 1e9;
        for (Wave w : eWaves) {
            double rem = (dist(w.sx, w.sy, getX(), getY()) - w.traveled(now)) / w.speed;
            if (rem < -1) continue;
            if (rem < t1) { w2 = w1; t2 = t1; w1 = w; t1 = rem; }
            else if (rem < t2) { w2 = w; t2 = rem; }
        }
        if (w1 == null) {
            // sem ondas: orbita mantendo distancia, troca de sentido de vez em quando
            if (rnd.nextDouble() < 0.02) orbitDir = -orbitDir;
            driveOrbit(orbitDir, false);
            return;
        }
        double best = Double.MAX_VALUE;
        int bestDir = orbitDir;
        boolean bestStop = false;
        int[] dirs = {1, -1, orbitDir};
        boolean[] stops = {false, false, true};
        for (int i = 0; i < 3; i++) {
            double d = danger(w1, w2, dirs[i], stops[i], now);
            if (d < best) { best = d; bestDir = dirs[i]; bestStop = stops[i]; }
        }
        orbitDir = bestDir;
        driveOrbit(orbitDir, bestStop);
    }

    double danger(Wave w1, Wave w2, int dir, boolean stop, int now) {
        double[] s = {getX(), getY(), getDirection(), getSpeed()};
        int t = now;
        double d = 0;
        Wave[] ws = {w1, w2};
        for (int k = 0; k < 2; k++) {
            Wave w = ws[k];
            if (w == null) break;
            for (int i = 0; i < 120; i++) {
                if (w.traveled(t) > dist(w.sx, w.sy, s[0], s[1]) - R) break;
                step(s, w.sx, w.sy, dir, stop && k == 0);
                t++;
            }
            int b = w.binOf(s[0], s[1]);
            double flight = Math.max(1, (dist(w.sx, w.sy, s[0], s[1]) - w.traveled(now)) / w.speed);
            int ds = distSeg(dist(w.sx, w.sy, s[0], s[1]) / w.speed);
            double[] h1 = surfFlat[0], h2 = surfDist[ds][w.speedSeg()];
            int width = (int) Math.ceil(Math.toDegrees(Math.atan(R / dist(w.sx, w.sy, s[0], s[1]))) / mea(w.speed) * MID);
            double v = 0;
            for (int j = Math.max(0, b - width); j <= Math.min(BINS - 1, b + width); j++) v += h1[j] + 2 * h2[j];
            v += prior(b);
            d += v * (4 * w.power + Math.max(0, 2 * (w.power - 1))) / flight * (k == 0 ? 1 : 0.4);
        }
        double distE = dist(s[0], s[1], ex, ey);
        d *= 1 + Math.max(0, (250 - distE) / 150);
        return d;
    }

    static double prior(int b) {
        return 0.4 / (1 + Math.abs(b - MID)) + 0.15 / (1 + Math.abs(b - (MID + 18)));
    }

    /** Um passo da fisica do Tank Royale (velocidade nova, move na direcao antiga, depois gira). */
    void step(double[] s, double sx, double sy, int dir, boolean stop) {
        double want = orbitHeading(s[0], s[1], sx, sy, dir);
        double turn = norm(want - s[2]);
        double sign = 1;
        if (Math.abs(turn) > 90) { turn = norm(turn + 180); sign = -1; }
        double target = stop ? 0 : 8 * sign;
        if (!stop && s[3] * sign < 0 && Math.abs(s[3]) > 2) target = 0;
        s[3] = trSpeed(s[3], target);
        s[0] += Math.cos(Math.toRadians(s[2])) * s[3];
        s[1] += Math.sin(Math.toRadians(s[2])) * s[3];
        double mt = 10 - 0.75 * Math.abs(s[3]);
        s[2] += clamp(turn, -mt, mt);
        s[0] = clamp(s[0], R, getArenaWidth() - R);
        s[1] = clamp(s[1], R, getArenaHeight() - R);
    }

    double orbitHeading(double x, double y, double sx, double sy, int dir) {
        // off > 0 afasta da fonte, off < 0 aproxima (mantem ~480 px)
        double d = dist(x, y, sx, sy);
        double off = clamp((480 - d) / 8, -30, 30);
        if (d < 180) off = 45;
        return wallSmooth(x, y, ang(x, y, sx, sy) + dir * (90 + off), dir);
    }

    void driveOrbit(int dir, boolean stop) {
        double want = orbitHeading(getX(), getY(), ex, ey, dir);
        Wave w = null;
        double tt = 1e9;
        for (Wave x : eWaves) {
            double rem = dist(x.sx, x.sy, getX(), getY()) - x.traveled(getTurnNumber());
            if (rem > 0 && rem < tt) { tt = rem; w = x; }
        }
        if (w != null) want = orbitHeading(getX(), getY(), w.sx, w.sy, dir);
        double turn = norm(want - getDirection());
        double sign = 1;
        if (Math.abs(turn) > 90) { turn = norm(turn + 180); sign = -1; }
        setTurnLeft(turn);
        double target = stop ? 0 : 8 * sign;
        if (!stop && getSpeed() * sign < 0 && Math.abs(getSpeed()) > 2) target = 0;
        setTargetSpeed(target);
    }

    double wallSmooth(double x, double y, double h, int dir) {
        for (int i = 0; i < 60; i++) {
            double px = x + Math.cos(Math.toRadians(h)) * 140, py = y + Math.sin(Math.toRadians(h)) * 140;
            if (px > 24 && py > 24 && px < getArenaWidth() - 24 && py < getArenaHeight() - 24) return h;
            h -= dir * 4;
        }
        return h;
    }

    // ================================================================== mira
    void spawnGunWave(int now) {
        double dist = dist(getX(), getY(), ex, ey);
        double power = power(dist);
        double speed = 20 - 3 * power;
        double ab = ang(getX(), getY(), ex, ey);
        double lat = eSpeed * Math.sin(Math.toRadians(eHead - ab));
        if (Math.abs(lat) > 0.3) eLatDir = lat > 0 ? 1 : -1;
        GWave g = new GWave();
        g.sx = getX(); g.sy = getY(); g.fireTurn = now; g.speed = speed; g.direct = ab; g.latDir = eLatDir;
        g.weight = 0.2;
        g.ds = distSeg(dist / speed);
        double al = Math.abs(lat);
        g.ls = al < 1 ? 0 : al < 3 ? 1 : al < 5 ? 2 : al < 7 ? 3 : 4;
        double acc = Math.abs(eSpeed) - Math.abs(prevESpeed);
        g.as = acc < -0.5 ? 0 : acc > 0.5 ? 2 : 1;
        // fracao do angulo de escape maximo disponivel antes da parede
        double m = mea(speed);
        int ws = 3;
        for (int i = 1; i <= 4; i++) {
            double a = ab + eLatDir * m * i / 4.0;
            double px = getX() + Math.cos(Math.toRadians(a)) * dist, py = getY() + Math.sin(Math.toRadians(a)) * dist;
            if (px < R || py < R || px > getArenaWidth() - R || py > getArenaHeight() - R) { ws = i - 1; break; }
        }
        g.ws = ws;
        g.ts = eTsc < 8 ? 0 : eTsc < 25 ? 1 : eTsc < 60 ? 2 : 3;
        gWaves.add(g);
    }

    void updateGunWaves(int now) {
        for (Iterator<GWave> it = gWaves.iterator(); it.hasNext(); ) {
            GWave g = it.next();
            double d = dist(g.sx, g.sy, ex, ey);
            if ((now - g.fireTurn) * g.speed < d - R) continue;
            double gf = clamp(norm(ang(g.sx, g.sy, ex, ey) - g.direct) / mea(g.speed) * g.latDir, -1, 1);
            int b = (int) Math.round(gf * MID) + MID;
            addKernel(g1[g.ls], b, g.weight, 0.002);
            addKernel(g2[g.ds][g.ls][g.as], b, g.weight, 0.01);
            addKernel(g3[g.ds][g.ls][g.as][g.ws][g.ts], b, g.weight, 0.03);
            it.remove();
        }
    }

    void aimAndFire(int now) {
        GWave g = gWaves.isEmpty() ? null : gWaves.get(gWaves.size() - 1);
        if (g == null || g.fireTurn != now) return;
        double dist = dist(getX(), getY(), ex, ey);
        double power = power(dist);
        if (getGunHeat() == 0 && getEnergy() > power + 0.1 && Math.abs(getGunTurnRemaining()) < 2.5) {
            if (setFire(power)) g.weight = 1;
        }
        int best = MID;
        double bv = -1;
        double[] a = g1[g.ls], b = g2[g.ds][g.ls][g.as], c = g3[g.ds][g.ls][g.as][g.ws][g.ts];
        for (int i = 0; i < BINS; i++) {
            double v = a[i] + 2 * b[i] + 3 * c[i];
            if (v > bv) { bv = v; best = i; }
        }
        double aim = g.direct + g.latDir * (best - MID) / (double) MID * mea(g.speed);
        setTurnGunLeft(norm(aim - getGunDirection()));
    }

    double power(double dist) {
        double p = dist < 140 ? 3 : dist < 300 ? 2.4 : 1.95;
        p = Math.min(p, eEnergy <= 4 ? eEnergy / 4 + 0.05 : (eEnergy + 2) / 6 + 0.05);
        if (getEnergy() < 20) p = Math.min(p, getEnergy() / 10);
        return clamp(p, 0.1, 3);
    }

    // ================================================================== util
    static void addKernel(double[] h, int b, double w, double decay) {
        for (int i = 0; i < BINS; i++) h[i] = h[i] * (1 - decay) + w / (1 + (i - b) * (i - b));
    }

    static int distSeg(double flight) {
        return flight < 15 ? 0 : flight < 25 ? 1 : flight < 35 ? 2 : flight < 45 ? 3 : 4;
    }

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

    boolean nearWall(double x, double y, double m) {
        return x < m || y < m || x > getArenaWidth() - m || y > getArenaHeight() - m;
    }

    static double mea(double speed) { return Math.toDegrees(Math.asin(8 / speed)); }
    static double ang(double x1, double y1, double x2, double y2) { return Math.toDegrees(Math.atan2(y2 - y1, x2 - x1)); }
    static double dist(double x1, double y1, double x2, double y2) { return Math.hypot(x2 - x1, y2 - y1); }
    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    static double norm(double a) { a %= 360; if (a > 180) a -= 360; if (a < -180) a += 360; return a; }

    static class Wave {
        double sx, sy, speed, power, direct;
        int fireTurn, latDir;
        double traveled(int t) { return (t - fireTurn) * speed; }
        int binOf(double x, double y) {
            double gf = clamp(norm(ang(sx, sy, x, y) - direct) / mea(speed) * latDir, -1, 1);
            return (int) Math.round(gf * MID) + MID;
        }
        int speedSeg() { return power < 1.5 ? 0 : power < 2.5 ? 1 : 2; }
    }

    static class GWave {
        double sx, sy, speed, direct, weight;
        int fireTurn, latDir, ds, ls, as, ws, ts;
    }
}
