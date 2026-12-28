package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks how another player's choice for a card reaches this player, on the real engine.
 *
 * <pre>ChosenCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;lands deck&gt; &lt;Herald's Horn deck&gt;</pre>
 * The opponent casts Herald's Horn and chooses a creature type. This player must not be asked
 * anything about it; the log must say what was picked; and the Horn on the table must carry
 * the choice as a note ("info:Chosen type: ...") for the box shown with the large card.
 */
public final class ChosenCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        String note = null, logLine = null, asked = null;
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && (note == null || logLine == null)) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            View.Game g = u.game();
            if (g != null) {
                for (View.PermanentGroup pg : g.players().get(1 - Math.max(0, g.viewerSeat())).battlefield())
                    if (pg.name().equals("Herald's Horn")) for (String key : pg.counters().keySet()) if (key.startsWith(View.INFO + "Chosen type: ")) note = key;
            }
            if (u.log() != null) for (String l : u.log()) if (l.contains(" picked ") && l.contains("Herald's Horn")) logLine = l;
            if (p == null || p.promptId() == answered || g == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            if (p.kind() != View.PromptKind.PRIORITY && p.text().contains(" picked ")) asked = p.text();
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(0) : List.of());
        }
        System.out.println("the Horn carries: " + note + "; the log says: " + logLine + "; asked about it: " + (asked == null ? "no" : asked));
        boolean ok = note != null && logLine != null && asked == null;
        System.out.println(ok ? "CHOSEN CHECK PASSED" : "CHOSEN CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
