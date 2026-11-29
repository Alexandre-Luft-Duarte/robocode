import dev.robocode.tankroyale.runner.*;

import java.nio.file.*;
import java.util.*;

/**
 * Banco de testes automatizado: roda batalhas sem interface grafica e imprime a pontuacao.
 *
 * Uso (a partir da raiz do repositorio, depois de rodar setup):
 *   java -cp "tools/robocode-tankroyale-runner-1.4.0.jar" arena/RunBattles.java [rounds] [modo]
 *
 * modo: "duel" (Sentinela contra cada bot de referencia, 1x1), "melee" (todos contra todos) ou "all".
 */
public class RunBattles {

    static final Path MY_BOT = Paths.get("bots/Sentinela");
    static final Path SAMPLES = Paths.get("tools/sample-bots");
    static final String[] OPPONENTS = {
            "Walls", "SpinBot", "Corners", "Crazy", "Fire", "RamFire", "TrackFire", "VelociBot", "MyFirstBot", "Target"
    };

    public static void main(String[] args) throws Exception {
        int rounds = args.length > 0 ? Integer.parseInt(args[0]) : 10;
        String mode = args.length > 1 ? args[1] : "all";
        java.util.logging.LogManager.getLogManager().reset(); // silencia os logs do runner

        try (BattleRunner runner = BattleRunner.create(b -> {
            b.embeddedServer();
            b.suppressServerOutput();
            b.botConnectTimeout(java.time.Duration.ofSeconds(180)); // o bot compila do fonte ao subir
        })) {
            if (!mode.equals("melee")) {
                System.out.printf("%n=== DUELOS 1x1 (%d rounds cada) ===%n", rounds);
                System.out.printf("%-12s %8s %8s %8s %6s%n", "Oponente", "Nos", "Eles", "Share", "1os");
                int totalUs = 0, totalThem = 0;
                for (String opp : OPPONENTS) {
                    BattleSetup setup = BattleSetup.oneVsOne(s -> s.setNumberOfRounds(rounds));
                    BattleResults res = runner.runBattle(setup,
                            List.of(BotEntry.of(MY_BOT), BotEntry.of(SAMPLES.resolve(opp))));
                    BotResult us = find(res, "Sentinela");
                    BotResult them = res.getResults().stream().filter(r -> r != us).findFirst().orElseThrow();
                    totalUs += us.getTotalScore();
                    totalThem += them.getTotalScore();
                    System.out.printf("%-12s %8d %8d %7.1f%% %3d/%d%n", opp, us.getTotalScore(), them.getTotalScore(),
                            100.0 * us.getTotalScore() / Math.max(1, us.getTotalScore() + them.getTotalScore()),
                            us.getFirstPlaces(), rounds);
                }
                System.out.printf("%-12s %8d %8d %7.1f%%%n", "TOTAL", totalUs, totalThem,
                        100.0 * totalUs / Math.max(1, totalUs + totalThem));
            }
            if (!mode.equals("duel")) {
                System.out.printf("%n=== MELEE, todos contra todos (%d rounds) ===%n", rounds);
                List<BotEntry> entries = new ArrayList<>();
                entries.add(BotEntry.of(MY_BOT));
                for (String opp : new String[]{"Walls", "SpinBot", "Corners", "Crazy", "RamFire", "TrackFire", "VelociBot"}) {
                    entries.add(BotEntry.of(SAMPLES.resolve(opp)));
                }
                BattleSetup setup = BattleSetup.classic(s -> s.setNumberOfRounds(rounds));
                BattleResults res = runner.runBattle(setup, entries);
                List<BotResult> sorted = new ArrayList<>(res.getResults());
                sorted.sort(Comparator.comparingInt(BotResult::getRank));
                System.out.printf("%-4s %-12s %7s %7s %7s %5s%n", "Pos", "Bot", "Total", "Surv", "Dano", "1os");
                for (BotResult r : sorted) {
                    System.out.printf("%-4d %-12s %7d %7d %7d %5d%n", r.getRank(), r.getName(), r.getTotalScore(),
                            r.getSurvival(), r.getBulletDamage(), r.getFirstPlaces());
                }
            }
        }
        System.exit(0);
    }

    static BotResult find(BattleResults res, String name) {
        return res.getResults().stream().filter(r -> r.getName().equals(name)).findFirst().orElseThrow();
    }
}
