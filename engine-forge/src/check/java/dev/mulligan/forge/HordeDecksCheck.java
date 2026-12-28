package dev.mulligan.forge;

import forge.model.FModel;

import java.nio.file.Path;

/**
 * Checks the Horde decks that come with Mulligan against the real card list.
 *
 * <pre>HordeDecksCheck &lt;forgeDir&gt; &lt;dataDir&gt;</pre>
 * Every deck must be exactly 100 cards, 60 of them rank and file, with every name known to the
 * engine, and must cut down to the right size for one, two and three survivors.
 */
public final class HordeDecksCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        boolean ok = true;
        for (HordeDecks.List d : HordeDecks.ALL) {
            int total = 0, rank = 0;
            StringBuilder unknown = new StringBuilder();
            for (String line : d.cards().split("\n")) {
                line = line.strip();
                if (line.isEmpty()) continue;
                int n = Integer.parseInt(line.substring(0, line.indexOf(' ')));
                String name = line.substring(line.indexOf(' ') + 1).strip();
                total += n;
                if (d.rankAndFile().contains(name)) rank += n;
                if (FModel.getMagicDb().getCommonCards().getCard(name) == null) unknown.append(" [").append(name).append("]");
            }
            StringBuilder sizes = new StringBuilder();
            for (int survivors = 1; survivors <= 3; survivors++) {
                int cut = 0;
                for (String line : Horde.library(d, survivors, new java.util.Random(7)).split("\n")) if (!line.isBlank()) cut += Integer.parseInt(line.substring(0, line.indexOf(' ')));
                sizes.append(cut).append(survivors < 3 ? "/" : "");
                if (cut != Horde.size(survivors)) ok = false;
            }
            boolean good = total == 100 && rank == 60 && unknown.length() == 0;
            ok &= good;
            System.out.println((good ? "ok   " : "BAD  ") + d.name() + ": " + total + " cards, " + rank + " rank and file, sizes " + sizes + (unknown.length() > 0 ? ", unknown:" + unknown : ""));
        }
        System.out.println(ok ? "HORDE DECKS CHECK PASSED" : "HORDE DECKS CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
