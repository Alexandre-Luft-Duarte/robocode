import dev.robocode.tankroyale.botapi.Bot;
import dev.robocode.tankroyale.botapi.events.*;
import dev.robocode.tankroyale.botapi.graphics.Color;

/**
 * Ariete: oponente de referencia agressivo (benchmark). Persegue o alvo pelo ponto de
 * interceptacao, atira forte a queima-roupa (mira circular) e tenta colidir (dano de colisao
 * conta em dobro na pontuacao). Testa se o nosso bot sabe fugir/lutar de perto.
 */
public class Ariete extends Bot {
    public static void main(String[] a) { new Ariete().start(); }

    double ex, ey, eHead, eSpeed, eTurn, eEnergy = 100;
    int lastScan = -100;

    public void run() {
        setBodyColor(Color.fromRgb(0x40, 0x40, 0x40));
        setTurretColor(Color.RED);
        setAdjustGunForBodyTurn(true);
        setAdjustRadarForGunTurn(true);
        setAdjustRadarForBodyTurn(true);
        lastScan = -100;
        setTurnRadarLeft(Double.POSITIVE_INFINITY);
        while (isRunning()) {
            int now = getTurnNumber();
            if (now - lastScan <= 2) {
                double rt = norm(ang(getX(), getY(), ex, ey) - getRadarDirection());
                setTurnRadarLeft(rt + Math.signum(rt == 0 ? 1 : rt) * 20);
                double d = dist(getX(), getY(), ex, ey);
                // ponto de interceptacao (alvo projetado pelo tempo que levamos para chegar)
                double t = Math.min(30, d / 8);
                double px = ex + Math.cos(Math.toRadians(eHead)) * eSpeed * t * 0.6;
                double py = ey + Math.sin(Math.toRadians(eHead)) * eSpeed * t * 0.6;
                px = clamp(px, 20, getArenaWidth() - 20);
                py = clamp(py, 20, getArenaHeight() - 20);
                double want = ang(getX(), getY(), px, py);
                double turn = norm(want - getDirection());
                double sign = 1;
                if (Math.abs(turn) > 90) { turn = norm(turn + 180); sign = -1; }
                setTurnLeft(turn);
                double target = 8 * sign;
                if (getSpeed() * sign < 0 && Math.abs(getSpeed()) > 2) target = 0;
                setTargetSpeed(target);

                double power = d < 120 ? 3 : d < 250 ? 2.5 : 1.2;
                if (getEnergy() < 15) power = Math.min(power, getEnergy() / 6);
                power = clamp(power, 0.1, 3);
                if (getGunHeat() == 0 && Math.abs(getGunTurnRemaining()) < 3 && getEnergy() > power + 0.2) setFire(power);
                setTurnGunLeft(norm(circular(20 - 3 * power) - getGunDirection()));
            } else {
                setTurnRadarLeft(45);
                setTargetSpeed(4);
                setTurnLeft(5);
            }
            go();
        }
    }

    double circular(double bs) {
        double x = ex, y = ey, h = eHead;
        for (int t = 1; t < 100; t++) {
            h += eTurn;
            x += Math.cos(Math.toRadians(h)) * eSpeed;
            y += Math.sin(Math.toRadians(h)) * eSpeed;
            x = clamp(x, 18, getArenaWidth() - 18);
            y = clamp(y, 18, getArenaHeight() - 18);
            if (t * bs >= dist(getX(), getY(), x, y)) break;
        }
        return ang(getX(), getY(), x, y);
    }

    public void onScannedBot(ScannedBotEvent e) {
        int now = getTurnNumber();
        eTurn = now - lastScan == 1 ? clamp(norm(e.getDirection() - eHead), -10, 10) : 0;
        ex = e.getX(); ey = e.getY(); eHead = e.getDirection(); eSpeed = e.getSpeed(); eEnergy = e.getEnergy();
        lastScan = now;
    }

    static double ang(double x1, double y1, double x2, double y2) { return Math.toDegrees(Math.atan2(y2 - y1, x2 - x1)); }
    static double dist(double x1, double y1, double x2, double y2) { return Math.hypot(x2 - x1, y2 - y1); }
    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    static double norm(double a) { a %= 360; if (a > 180) a -= 360; if (a < -180) a += 360; return a; }
}
