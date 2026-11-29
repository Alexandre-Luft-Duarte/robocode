import dev.robocode.tankroyale.runner.*;

import java.nio.file.*;
import java.util.*;

/**
 * Torneio contra oponentes fortes (sem interface grafica).
 *
 * Uso (na raiz do repositorio):
 *   java -cp tools/robocode-tankroyale-runner-1.4.0.jar arena/Torneio.java duel  ROUNDS PORTA BOT OPONENTE...
 *   java -cp tools/robocode-tankroyale-runner-1.4.0.jar arena/Torneio.java melee ROUNDS PORTA BOT OPONENTE...
 *
 * BOT e OPONENTE sao pastas de bot (ex.: bots/Sentinela, arena/oponentes/Ondulante). No melee, um
 * oponente pode ser repetido (ex.: Enxame Enxame Enxame) e a arena e 1000x1000 se ARENA=melee.
 */
public class Torneio {
    public static void main(String[] a) throws Exception {
        String mode = a[0];
        int rounds = Integer.parseInt(a[1]);
        int port = Integer.parseInt(a[2]);
        Path me = Paths.get(a[3]);
        List<Path> opps = new ArrayList<>();
        for (int i = 4; i < a.length; i++) opps.add(Paths.get(a[i]));
        java.util.logging.LogManager.getLogManager().reset();
        boolean big = "melee".equals(System.getenv("ARENA"));

        try (BattleRunner runner = BattleRunner.create(b -> {
            b.embeddedServer(port);
            b.suppressServerOutput();
            b.botConnectTimeout(java.time.Duration.ofSeconds(180));
        })) {
            if (mode.equals("duel")) {
                for (Path opp : opps) {
                    BattleSetup setup = BattleSetup.oneVsOne(s -> s.setNumberOfRounds(rounds));
                    BattleResults res = runner.runBattle(setup, List.of(BotEntry.of(me), BotEntry.of(opp)));
                    String myName = me.getFileName().toString();
                    BotResult us = res.getResults().stream().filter(r -> r.getName().equals(myName)).findFirst().orElseThrow();
                    BotResult them = res.getResults().stream().filter(r -> r != us).findFirst().orElseThrow();
                    System.out.printf("DUEL %-12s vs %-12s  nos=%6d eles=%6d  share=%5.1f%%  rounds=%d/%d  dano=%d/%d%n",
                            myName, them.getName(), us.getTotalScore(), them.getTotalScore(),
                            100.0 * us.getTotalScore() / Math.max(1, us.getTotalScore() + them.getTotalScore()),
                            us.getFirstPlaces(), rounds, us.getBulletDamage(), them.getBulletDamage());
                }
            } else {
                List<BotEntry> entries = new ArrayList<>();
                entries.add(BotEntry.of(me));
                for (Path p : opps) entries.add(BotEntry.of(p));
                BattleSetup setup = big
                        ? BattleSetup.melee(s -> { s.setNumberOfRounds(rounds); s.setMinNumberOfParticipants(2); })
                        : BattleSetup.classic(s -> s.setNumberOfRounds(rounds));
                BattleResults res = runner.runBattle(setup, entries);
                List<BotResult> sorted = new ArrayList<>(res.getResults());
                sorted.sort(Comparator.comparingInt(BotResult::getRank));
                System.out.printf("MELEE %s (%d rounds, arena %s)%n", me.getFileName(), rounds, big ? "1000x1000" : "800x600");
                for (BotResult r : sorted) {
                    System.out.printf("  %d. %-14s total=%6d surv=%6d dano=%6d 1os=%d%n", r.getRank(), r.getName(),
                            r.getTotalScore(), r.getSurvival(), r.getBulletDamage(), r.getFirstPlaces());
                }
            }
        }
        System.exit(0);
    }
}
