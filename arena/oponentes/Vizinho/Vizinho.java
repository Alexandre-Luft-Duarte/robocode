import dev.robocode.tankroyale.botapi.Bot;
import dev.robocode.tankroyale.botapi.events.*;
import dev.robocode.tankroyale.botapi.graphics.Color;

import java.util.*;

/**
 * Vizinho: oponente de referencia FORTE (benchmark).
 *
 * Mira: KNN / "dynamic clustering" - guarda um vetor de atributos do alvo a cada tick e, quando a onda
 * quebra, o GuessFactor real. Para mirar, busca os K vizinhos mais proximos da situacao atual e
 * escolhe o angulo de maior densidade (kernel).
 * Movimento: orbita aleatoria "achatada" (inversoes e paradas instantaneas em intervalos aleatorios
 * proporcionais ao tempo de voo da bala), com controle de distancia e wall smoothing.
 */
public class Vizinho extends Bot {
    public static void main(String[] a) { new Vizinho().start(); }

    static final double R = 18;
    static final double[] W = {3, 4, 1.5, 2, 2.5, 1, 2, 2};
    final List<double[]> log = new ArrayList<>(); // features..., gf
    final Random rnd = new Random();

    double ex, ey, eHead, eSpeed, eEnergy = 100, prevESpeed;
    int lastScan = -100, latDir = 1, tsc;
    final ArrayDeque<double[]> ePos = new ArrayDeque<>();
    final List<GWave> waves = new ArrayList<>();
    int moveDir = 1, nextFlip, stopUntil = -1;

    public void run() {
        setBodyColor(Color.fromRgb(0x60, 0x20, 0x60));
        setTurretColor(Color.fromRgb(0xC0, 0xC0, 0x20));
        setAdjustGunForBodyTurn(true);
        setAdjustRadarForGunTurn(true);
        setAdjustRadarForBodyTurn(true);
        waves.clear(); ePos.clear(); lastScan = -100; eEnergy = 100; nextFlip = 20;
        setTurnRadarLeft(Double.POSITIVE_INFINITY);
        while (isRunning()) {
            int now = getTurnNumber();
            if (now - lastScan <= 2) {
                double rt = norm(ang(getX(), getY(), ex, ey) - getRadarDirection());
                setTurnRadarLeft(rt + Math.signum(rt == 0 ? 1 : rt) * 20);
                move(now);
            } else {
                setTurnRadarLeft(45);
            }
            go();
        }
    }

    public void onScannedBot(ScannedBotEvent e) {
        int now = getTurnNumber();
        prevESpeed = eSpeed;
        double s = e.getSpeed();
        if (Math.abs(s - eSpeed) > 0.5 || Math.signum(s) != Math.signum(eSpeed)) tsc = 0; else tsc++;
        ex = e.getX(); ey = e.getY(); eHead = e.getDirection(); eSpeed = s; eEnergy = e.getEnergy();
        lastScan = now;
        ePos.addLast(new double[]{ex, ey});
        if (ePos.size() > 11) ePos.removeFirst();
        updateWaves(now);
        double dist = dist(getX(), getY(), ex, ey);
        double power = power(dist);
        GWave g = newWave(now, power, dist);
        // dispara com o canhao alinhado no tick anterior
        if (getGunHeat() == 0 && getEnergy() > power + 0.1 && Math.abs(getGunTurnRemaining()) < 2) setFire(power);
        double aim = g.direct + g.latDir * bestGf(g.f, dist) * mea(g.speed);
        setTurnGunLeft(norm(aim - getGunDirection()));
    }

    GWave newWave(int now, double power, double dist) {
        double speed = 20 - 3 * power;
        double ab = ang(getX(), getY(), ex, ey);
        double lat = eSpeed * Math.sin(Math.toRadians(eHead - ab));
        double adv = -eSpeed * Math.cos(Math.toRadians(eHead - ab));
        if (Math.abs(lat) > 0.3) latDir = lat > 0 ? 1 : -1;
        GWave g = new GWave();
        g.sx = getX(); g.sy = getY(); g.fireTurn = now; g.speed = speed; g.direct = ab; g.latDir = latDir;
        double bft = dist / speed;
        double moved = ePos.size() > 1 ? dist(ePos.getFirst()[0], ePos.getFirst()[1], ex, ey) : 0;
        g.f = new double[]{
                Math.min(1, bft / 80), Math.abs(lat) / 8, (adv + 8) / 16,
                clamp((Math.abs(eSpeed) - Math.abs(prevESpeed) + 2) / 3, 0, 1),
                wallRoom(ab, dist, latDir, speed) / 1.5, wallRoom(ab, dist, -latDir, speed) / 1.5,
                Math.min(1, tsc / bft), Math.min(1, moved / 80)};
        waves.add(g);
        return g;
    }

    double wallRoom(double ab, double dist, int dir, double speed) {
        double m = mea(speed);
        for (int i = 1; i <= 15; i++) {
            double a = ab + dir * m * i / 10.0;
            double px = getX() + Math.cos(Math.toRadians(a)) * dist, py = getY() + Math.sin(Math.toRadians(a)) * dist;
            if (px < R || py < R || px > getArenaWidth() - R || py > getArenaHeight() - R) return (i - 1) / 10.0;
        }
        return 1.5;
    }

    void updateWaves(int now) {
        for (Iterator<GWave> it = waves.iterator(); it.hasNext(); ) {
            GWave g = it.next();
            double d = dist(g.sx, g.sy, ex, ey);
            if ((now - g.fireTurn) * g.speed < d - R) continue;
            double gf = clamp(norm(ang(g.sx, g.sy, ex, ey) - g.direct) / mea(g.speed) * g.latDir, -1, 1);
            double[] p = Arrays.copyOf(g.f, g.f.length + 1);
            p[g.f.length] = gf;
            log.add(p);
            if (log.size() > 25000) log.remove(0);
            it.remove();
        }
    }

    double bestGf(double[] f, double dist) {
        int n = log.size();
        if (n == 0) return 0;
        int k = (int) clamp(n / 10, 1, 40);
        // selecao parcial dos K mais proximos
        PriorityQueue<double[]> pq = new PriorityQueue<>((a, b) -> Double.compare(b[0], a[0]));
        for (double[] p : log) {
            double d = 0;
            for (int i = 0; i < f.length; i++) { double x = (p[i] - f[i]) * W[i]; d += x * x; }
            if (pq.size() < k) pq.add(new double[]{d, p[f.length]});
            else if (d < pq.peek()[0]) { pq.poll(); pq.add(new double[]{d, p[f.length]}); }
        }
        double bw = Math.toDegrees(Math.atan(R / dist)) / mea(20 - 3 * power(dist));
        double best = 0, bv = -1;
        for (double[] a : pq) {
            double dens = 0;
            for (double[] b : pq) {
                double u = (a[1] - b[1]) / bw;
                dens += Math.exp(-0.5 * u * u) / (1 + Math.sqrt(b[0]));
            }
            if (dens > bv) { bv = dens; best = a[1]; }
        }
        return best;
    }

    double power(double dist) {
        double p = dist < 150 ? 3 : 1.9;
        p = Math.min(p, eEnergy <= 4 ? eEnergy / 4 + 0.05 : (eEnergy + 2) / 6 + 0.05);
        if (getEnergy() < 20) p = Math.min(p, getEnergy() / 10);
        return clamp(p, 0.1, 3);
    }

    // ================================================================== movimento
    void move(int now) {
        double dist = dist(getX(), getY(), ex, ey);
        double bft = dist / 14.0;
        if (now >= nextFlip) {
            double r = rnd.nextDouble();
            if (r < 0.2) stopUntil = now + 2 + rnd.nextInt(8);
            else moveDir = -moveDir;
            nextFlip = now + (int) (bft * (0.25 + rnd.nextDouble() * 1.1));
        }
        double off = clamp((520 - dist) / 8, -30, 35);
        double want = ang(getX(), getY(), ex, ey) + moveDir * (90 + off);
        double sm = smooth(want, moveDir);
        if (Math.abs(norm(sm - want)) > 70 && now > nextFlip - 1000) {
            // encurralado: inverte
            moveDir = -moveDir;
            want = ang(getX(), getY(), ex, ey) + moveDir * (90 + off);
            sm = smooth(want, moveDir);
            nextFlip = now + (int) (bft * (0.3 + rnd.nextDouble()));
        }
        double turn = norm(sm - getDirection());
        double sign = 1;
        if (Math.abs(turn) > 90) { turn = norm(turn + 180); sign = -1; }
        setTurnLeft(turn);
        double target = now < stopUntil ? 0 : 8 * sign;
        if (target != 0 && getSpeed() * sign < 0 && Math.abs(getSpeed()) > 2) target = 0;
        setTargetSpeed(target);
    }

    double smooth(double h, int dir) {
        for (int i = 0; i < 60; i++) {
            double px = getX() + Math.cos(Math.toRadians(h)) * 130, py = getY() + Math.sin(Math.toRadians(h)) * 130;
            if (px > 24 && py > 24 && px < getArenaWidth() - 24 && py < getArenaHeight() - 24) return h;
            h -= dir * 4;
        }
        return h;
    }

    public void onHitWall(HitWallEvent e) { moveDir = -moveDir; }

    static double mea(double speed) { return Math.toDegrees(Math.asin(8 / speed)); }
    static double ang(double x1, double y1, double x2, double y2) { return Math.toDegrees(Math.atan2(y2 - y1, x2 - x1)); }
    static double dist(double x1, double y1, double x2, double y2) { return Math.hypot(x2 - x1, y2 - y1); }
    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    static double norm(double a) { a %= 360; if (a > 180) a -= 360; if (a < -180) a += 360; return a; }

    static class GWave {
        double sx, sy, speed, direct;
        int fireTurn, latDir;
        double[] f;
    }
}
