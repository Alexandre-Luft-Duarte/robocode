import dev.robocode.tankroyale.botapi.Bot;
import dev.robocode.tankroyale.botapi.events.*;
import dev.robocode.tankroyale.botapi.graphics.Color;

import java.util.*;

/**
 * Enxame: oponente de referencia FORTE para melee (benchmark).
 *
 * Movimento: minimum risk - a cada poucos ticks avalia ~32 pontos candidatos ao redor e vai para o
 * de menor risco (inimigos pesados pela energia, pelo quanto estao "mirando" em nos e pela
 * distancia; cantos e centro penalizados; repulsao do ultimo ponto visitado).
 * Mira: circular com escolha de alvo por distancia/energia; radar giratorio, que trava no duelo.
 */
public class Enxame extends Bot {
    public static void main(String[] a) { new Enxame().start(); }

    static final double R = 18;
    final Map<Integer, double[]> en = new HashMap<>(); // x,y,head,speed,energy,turn,lastSeen
    final Random rnd = new Random();
    double destX, destY, lastPX, lastPY;
    int targetId = -1, lastDest;

    public void run() {
        setBodyColor(Color.fromRgb(0x10, 0x40, 0x80));
        setTurretColor(Color.fromRgb(0xE0, 0x80, 0x10));
        setAdjustGunForBodyTurn(true);
        setAdjustRadarForGunTurn(true);
        setAdjustRadarForBodyTurn(true);
        en.clear(); targetId = -1;
        destX = getX(); destY = getY(); lastPX = getX(); lastPY = getY(); lastDest = -100;
        while (isRunning()) {
            int now = getTurnNumber();
            en.values().removeIf(v -> now - v[6] > 50);
            pickTarget(now);
            double[] t = en.get(targetId);
            if (getEnemyCount() == 1 && t != null && now - t[6] <= 2) {
                double rt = norm(ang(getX(), getY(), t[0], t[1]) - getRadarDirection());
                setTurnRadarLeft(rt + Math.signum(rt == 0 ? 1 : rt) * 20);
            } else {
                setTurnRadarLeft(Double.POSITIVE_INFINITY);
            }
            move(now);
            if (t != null && now - t[6] <= 3) gun(t);
            go();
        }
    }

    public void onScannedBot(ScannedBotEvent e) {
        int now = getTurnNumber();
        double[] v = en.get(e.getScannedBotId());
        double turn = 0;
        if (v != null && now - v[6] <= 2) turn = clamp(norm(e.getDirection() - v[2]) / (now - v[6]), -10, 10);
        en.put(e.getScannedBotId(), new double[]{e.getX(), e.getY(), e.getDirection(), e.getSpeed(), e.getEnergy(), turn, now});
    }

    public void onBotDeath(BotDeathEvent e) { en.remove(e.getVictimId()); }

    void pickTarget(int now) {
        double best = 1e18;
        int bid = -1;
        for (Map.Entry<Integer, double[]> m : en.entrySet()) {
            double[] v = m.getValue();
            if (now - v[6] > 12) continue;
            double c = dist(getX(), getY(), v[0], v[1]) * (0.5 + v[4] / 120);
            if (m.getKey() == targetId) c *= 0.75;
            if (c < best) { best = c; bid = m.getKey(); }
        }
        if (bid >= 0) targetId = bid;
    }

    void gun(double[] t) {
        double d = dist(getX(), getY(), t[0], t[1]);
        double power = getEnemyCount() > 2 ? (d < 300 ? 3 : 2.2) : (d < 200 ? 3 : 1.9);
        power = Math.min(power, t[4] <= 4 ? t[4] / 4 + 0.05 : (t[4] + 2) / 6 + 0.05);
        if (getEnergy() < 15) power = Math.min(power, getEnergy() / 8);
        power = clamp(power, 0.1, 3);
        if (getGunHeat() == 0 && Math.abs(getGunTurnRemaining()) < 2.5 && getEnergy() > power + 0.2) setFire(power);
        double bs = 20 - 3 * power;
        double x = t[0], y = t[1], h = t[2];
        for (int i = 1; i < 100; i++) {
            h += t[5];
            x = clamp(x + Math.cos(Math.toRadians(h)) * t[3], R, getArenaWidth() - R);
            y = clamp(y + Math.sin(Math.toRadians(h)) * t[3], R, getArenaHeight() - R);
            if (i * bs >= dist(getX(), getY(), x, y)) break;
        }
        setTurnGunLeft(norm(ang(getX(), getY(), x, y) - getGunDirection()));
    }

    void move(int now) {
        double distDest = dist(getX(), getY(), destX, destY);
        if (distDest < 20 || now - lastDest > 20 + rnd.nextInt(10)) {
            double bestRisk = risk(destX, destY) * 1.15;
            double bx = destX, by = destY;
            double nearest = 1e9;
            for (double[] v : en.values()) nearest = Math.min(nearest, dist(getX(), getY(), v[0], v[1]));
            double radius = clamp(nearest * 0.8, 100, 220);
            for (int i = 0; i < 32; i++) {
                double a = rnd.nextDouble() * 360;
                double r = radius * (0.5 + rnd.nextDouble() * 0.5);
                double px = clamp(getX() + Math.cos(Math.toRadians(a)) * r, 40, getArenaWidth() - 40);
                double py = clamp(getY() + Math.sin(Math.toRadians(a)) * r, 40, getArenaHeight() - 40);
                double rk = risk(px, py);
                if (rk < bestRisk) { bestRisk = rk; bx = px; by = py; }
            }
            if (bx != destX || by != destY) { lastPX = getX(); lastPY = getY(); }
            destX = bx; destY = by; lastDest = now;
        }
        double want = ang(getX(), getY(), destX, destY);
        double turn = norm(want - getDirection());
        double sign = 1;
        if (Math.abs(turn) > 90) { turn = norm(turn + 180); sign = -1; }
        setTurnLeft(turn);
        double target = (Math.abs(turn) > 60 ? 3 : 8) * sign;
        if (getSpeed() * sign < 0 && Math.abs(getSpeed()) > 2) target = 0;
        setTargetSpeed(target);
    }

    double risk(double px, double py) {
        double r = 0;
        for (Map.Entry<Integer, double[]> m : en.entrySet()) {
            double[] v = m.getValue();
            double d = dist(px, py, v[0], v[1]);
            // quanto do angulo de "linha de tiro" ele tem sobre nos
            double aim = Math.abs(Math.cos(Math.toRadians(ang(px, py, getX(), getY()) - ang(px, py, v[0], v[1]))));
            double closest = 1;
            for (double[] o : en.values()) {
                if (o != v && dist(o[0], o[1], v[0], v[1]) < d * 0.9) closest = 0.6;
            }
            r += Math.min(v[4], getEnergy() * 1.5 + 20) * (1 + aim) * closest / (d * d);
        }
        r += 0.25 / (dist(px, py, lastPX, lastPY) + 1) ;
        double cx = getArenaWidth() / 2.0, cy = getArenaHeight() / 2.0;
        if (en.size() > 1) r += 0.6 / Math.max(50, dist(px, py, cx, cy)) / Math.max(50, dist(px, py, cx, cy)) * 100;
        return r;
    }

    static double ang(double x1, double y1, double x2, double y2) { return Math.toDegrees(Math.atan2(y2 - y1, x2 - x1)); }
    static double dist(double x1, double y1, double x2, double y2) { return Math.hypot(x2 - x1, y2 - y1); }
    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    static double norm(double a) { a %= 360; if (a > 180) a -= 360; if (a < -180) a += 360; return a; }
}
