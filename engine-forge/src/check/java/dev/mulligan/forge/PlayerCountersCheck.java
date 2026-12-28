package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Checks that counters on a player reach the table, on the real engine.
 *
 * <pre>PlayerCountersCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Glistener Elf deck&gt; &lt;lands deck&gt;</pre>
 * This player attacks with a creature with infect; the opponent must then be shown with
 * poison counters, and this player with none.
 */
public final class PlayerCountersCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1, poison = 0;
        boolean mineClean = true;
        String name = "";
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && poison == 0) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            View.Game g = u.game();
            if (g != null) {
                int seat = Math.max(0, g.viewerSeat());
                for (Map.Entry<String, Long> c : g.players().get(1 - seat).counters().entrySet())
                    if (c.getKey().toLowerCase().contains("poison")) { poison = c.getValue(); name = c.getKey(); }
                if (!g.players().get(seat).counters().isEmpty()) mineClean = false;
            }
            if (p == null || p.promptId() == answered || g == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            int seat = Math.max(0, g.viewerSeat());
            int pick = 0;
            if (p.kind() == View.PromptKind.DECLARE_ATTACKERS || p.text().startsWith("Choose your attackers")) {
                for (int i = 0; i < p.choices().size(); i++) if (String.valueOf(p.choices().get(i).label()).startsWith("Attack with all")) pick = i;
            } else if (p.kind() == View.PromptKind.PRIORITY && g.stack().isEmpty() && g.activeSeat() == seat && g.phase().startsWith("MAIN")) {
                int land = -1, creature = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null || String.valueOf(c.label()).contains(":")) continue;
                    for (View.Card h : g.players().get(seat).hand()) if (h.id() == c.objectId()) { if (h.name().equals("Forest")) land = i; else creature = i; }
                }
                pick = land >= 0 ? land : Math.max(creature, 0);
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(pick) : List.of());
        }
        System.out.println("the opponent is shown with " + poison + " \"" + name + "\" counters; this player with none: " + mineClean);
        boolean ok = poison >= 1 && mineClean;
        System.out.println(ok ? "PLAYER COUNTERS CHECK PASSED" : "PLAYER COUNTERS CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
