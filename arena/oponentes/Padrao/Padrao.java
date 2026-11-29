import dev.robocode.tankroyale.botapi.Bot;
import dev.robocode.tankroyale.botapi.events.*;
import dev.robocode.tankroyale.botapi.graphics.Color;

import java.util.*;

/**
 * Padrao: oponente de referencia FORTE (benchmark).
 *
 * Mira: pattern matching simbolico (historico de velocidade e giro do alvo, persistente entre
 * rounds). Encontra o maior trecho do passado igual aos ultimos ticks e "reproduz" o que o alvo fez
 * depois, ate a bala chegar. Destroi movimentos deterministicos/periodicos.
 * Movimento: stop-and-go reativo (anda um trecho curto perpendicular a cada tiro inimigo detectado,
 * com sentido e tamanho aleatorios) + orbita aleatoria quando o inimigo nao atira.
 */
public class Padrao extends Bot {
    public static void main(String[] a) { new Padrao().start(); }

    static final double R = 18;
    final StringBuilder hist = new StringBuilder();
    final List<double[]> moves = new ArrayList<>(); // velocidade, delta de direcao
    final Random rnd = new Random();

    double ex, ey, eHead, eSpeed, eEnergy = 100;
    int lastScan = -100;
    final List<double[]> adjust = new ArrayList<>();
    int moveDir = 1, goUntil = -1, lastFlip;

    public void run() {
        setBodyColor(Color.fromRgb(0x80, 0x10, 0x10));
        setTurretColor(Color.fromRgb(0xF0, 0xF0, 0xF0));
        setAdjustGunForBodyTurn(true);
        setAdjustRadarForGunTurn(true);
        setAdjustRadarForBodyTurn(true);
        lastScan = -100; eEnergy = 100; adjust.clear(); goUntil = -1;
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
        double drop = eEnergy - e.getEnergy();
        for (Iterator<double[]> it = adjust.iterator(); it.hasNext(); ) {
            double[] a = it.next();
            if (a[0] < now) { drop += a[1]; it.remove(); }
        }
        boolean consecutive = now - lastScan == 1;
        double dh = consecutive ? norm(e.getDirection() - eHead) : 0;
        if (consecutive) {
            record(e.getSpeed(), dh);
        } else if (lastScan > 0) {
            for (int i = 0; i < Math.min(30, now - lastScan); i++) record(e.getSpeed(), 0);
        }
        ex = e.getX(); ey = e.getY(); eHead = e.getDirection(); eSpeed = e.getSpeed(); eEnergy = e.getEnergy();
        lastScan = now;
        if (consecutive && drop > 0.0999 && drop < 3.0001) onEnemyFire(now, drop);

        double dist = dist(getX(), getY(), ex, ey);
        double power = dist < 150 ? 3 : dist < 350 ? 2.4 : 1.9;
        power = Math.min(power, eEnergy <= 4 ? eEnergy / 4 + 0.05 : (eEnergy + 2) / 6 + 0.05);
        if (getEnergy() < 20) power = Math.min(power, getEnergy() / 10);
        power = clamp(power, 0.1, 3);
        if (getGunHeat() == 0 && getEnergy() > power + 0.1 && Math.abs(getGunTurnRemaining()) < 2) setFire(power);
        double aim = predict(20 - 3 * power);
        setTurnGunLeft(norm(aim - getGunDirection()));
    }

    void record(double v, double dh) {
        moves.add(new double[]{v, dh});
        hist.append((char) (('A' + (int) Math.round(v + 8)) * 32 + (int) Math.round(clamp(dh, -10, 10) + 10)));
    }

    /** Pattern matching: maior sufixo repetido no historico, depois reproduz o movimento. */
    double predict(double bulletSpeed) {
        int n = hist.length();
        int matchEnd = -1;
        if (n > 40) {
            int maxLen = Math.min(30, n - 1);
            for (int len = maxLen; len >= 3 && matchEnd < 0; len--) {
                String key = hist.substring(n - len);
                int idx = hist.lastIndexOf(key, n - len - 1);
                if (idx >= 0) matchEnd = idx + len;
            }
        }
        double x = ex, y = ey, h = eHead;
        double mx = getX(), my = getY();
        if (matchEnd < 0) {
            // sem padrao ainda: mira linear
            for (int t = 1; t < 100; t++) {
                x += Math.cos(Math.toRadians(h)) * eSpeed;
                y += Math.sin(Math.toRadians(h)) * eSpeed;
                if (t * bulletSpeed >= dist(mx, my, x, y)) break;
            }
        } else {
            int i = matchEnd;
            for (int t = 1; t < 120; t++) {
                if (i >= moves.size()) i = matchEnd; // repete o trecho
                double[] m = moves.get(i++);
                x += Math.cos(Math.toRadians(h)) * m[0];
                y += Math.sin(Math.toRadians(h)) * m[0];
                h += m[1];
                x = clamp(x, R, getArenaWidth() - R);
                y = clamp(y, R, getArenaHeight() - R);
                if (t * bulletSpeed >= dist(mx, my, x, y)) break;
            }
        }
        return ang(mx, my, x, y);
    }

    void onEnemyFire(int now, double power) {
        double speed = 20 - 3 * power;
        double dist = dist(getX(), getY(), ex, ey);
        // anda o suficiente para sair da mira direta/linear, com aleatoriedade
        int ticks = (int) Math.min(dist / speed - 2, 10 + rnd.nextInt(14));
        if (rnd.nextDouble() < 0.35 && now - lastFlip > 10) { moveDir = -moveDir; lastFlip = now; }
        goUntil = now + Math.max(4, ticks);
    }

    void move(int now) {
        double dist = dist(getX(), getY(), ex, ey);
        boolean going = now < goUntil;
        if (!going && rnd.nextDouble() < 0.03) goUntil = now + 8 + rnd.nextInt(20); // tambem anda as vezes
        double off = clamp((500 - dist) / 8, -30, 35);
        double want = ang(getX(), getY(), ex, ey) + moveDir * (90 + off);
        double sm = smooth(want, moveDir);
        if (Math.abs(norm(sm - want)) > 75 && now - lastFlip > 15) {
            moveDir = -moveDir;
            lastFlip = now;
            sm = smooth(ang(getX(), getY(), ex, ey) + moveDir * (90 + off), moveDir);
        }
        double turn = norm(sm - getDirection());
        double sign = 1;
        if (Math.abs(turn) > 90) { turn = norm(turn + 180); sign = -1; }
        setTurnLeft(turn);
        double target = going ? 8 * sign : 0;
        if (target != 0 && getSpeed() * sign < 0 && Math.abs(getSpeed()) > 2) target = 0;
        setTargetSpeed(target);
    }

    double smooth(double h, int dir) {
        for (int i = 0; i < 60; i++) {
            double px = getX() + Math.cos(Math.toRadians(h)) * 120, py = getY() + Math.sin(Math.toRadians(h)) * 120;
            if (px > 24 && py > 24 && px < getArenaWidth() - 24 && py < getArenaHeight() - 24) return h;
            h -= dir * 4;
        }
        return h;
    }

    public void onBulletHit(BulletHitBotEvent e) { adjust.add(new double[]{getTurnNumber(), -e.getDamage()}); }
    public void onHitByBullet(HitByBulletEvent e) { adjust.add(new double[]{getTurnNumber(), 3 * e.getBullet().getPower()}); }
    public void onHitBot(HitBotEvent e) { eEnergy -= 0.6; }
    public void onHitWall(HitWallEvent e) { moveDir = -moveDir; lastFlip = getTurnNumber(); }

    static double ang(double x1, double y1, double x2, double y2) { return Math.toDegrees(Math.atan2(y2 - y1, x2 - x1)); }
    static double dist(double x1, double y1, double x2, double y2) { return Math.hypot(x2 - x1, y2 - y1); }
    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    static double norm(double a) { a %= 360; if (a > 180) a -= 360; if (a < -180) a += 360; return a; }
}
