package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.zone.ZoneType;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks that a block the rules do not allow is explained, on the real engine. The opponent
 * plays Storm Crow (flying) and Phantom Warrior (can't be blocked); the player has Grizzly Bears
 * and Giant Spider (reach).
 *
 * <pre>BlockReasonCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;bears and spiders deck&gt; &lt;crows and warriors deck&gt;</pre>
 */
public final class BlockReasonCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "AI", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        Game game = GameLogFile.current().game();
        long answered = -1;
        boolean tried = false, shown = false, rules = false;
        String shownText = null;
        int fails = 0;
        long deadline = System.currentTimeMillis() + 230_000;
        while (System.currentTimeMillis() < deadline && !(shown && rules)) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            int seat = Math.max(0, g.viewerSeat());
            View.Player mine = g.players().get(seat);

            // The rules themselves, asked of the real cards once all four are out. (The game thread is waiting for this answer.)
            if (!rules) {
                Card crow = null, warrior = null, bears = null, spider = null;
                for (Card c : game.getCardsIn(ZoneType.Battlefield)) {
                    if (c.getName().equals("Storm Crow")) crow = c;
                    if (c.getName().equals("Phantom Warrior")) warrior = c;
                    if (c.getName().equals("Grizzly Bears") && !c.isTapped()) bears = c;
                    if (c.getName().equals("Giant Spider") && !c.isTapped()) spider = c;
                }
                if (crow != null && warrior != null && bears != null && spider != null) {
                    rules = true;
                    String[][] expect = {
                            {BlockReasons.why(game, crow, bears, null), "Storm Crow has flying, and Grizzly Bears has neither flying nor reach."},
                            {BlockReasons.why(game, crow, spider, null), null},
                            {BlockReasons.why(game, warrior, spider, null), "Phantom Warrior can't be blocked: its own text says so."}};
                    for (String[] e : expect) {
                        boolean ok = e[1] == null ? e[0] == null : e[1].equals(e[0]);
                        System.out.println((ok ? "ok   " : "FAIL ") + (e[0] == null ? "(allowed)" : e[0]) + (ok ? "" : "   expected: " + e[1]));
                        if (!ok) fails++;
                    }
                }
            }

            if (p.kind() == View.PromptKind.DECLARE_BLOCKERS) {
                if (tried && !shown) { shown = p.text().startsWith("Not allowed: "); shownText = p.text(); }
                int bears = -1, attacker = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) continue;
                    if ("Grizzly Bears".equals(c.label())) bears = i;
                    if ("Storm Crow".equals(c.label()) || "Phantom Warrior".equals(c.label())) attacker = i;
                }
                if (!tried && bears >= 0 && attacker >= 0) { tried = true; me.respond(p.promptId(), List.of(bears, attacker)); continue; }
                me.respond(p.promptId(), List.of(0));
                continue;
            }
            if (p.kind() != View.PromptKind.PRIORITY) { me.respond(p.promptId(), p.min() == 0 ? List.of() : List.of(0)); continue; }
            int pick = 0;
            if (g.stack().isEmpty() && g.activeSeat() == seat && g.phase().startsWith("MAIN")) {
                int land = -1, creature = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) continue;
                    for (View.Card h : mine.hand()) if (h.id() == c.objectId()) { if (h.name().equals("Forest")) land = i; else creature = i; }
                }
                pick = land >= 0 ? land : Math.max(creature, 0);
            }
            me.respond(p.promptId(), List.of(pick));
        }
        System.out.println("In the block prompt after a refused block: " + (shownText == null ? "(no refused block was tried)" : shownText.substring(0, Math.min(150, shownText.length()))));
        boolean ok = shown && rules && fails == 0;
        System.out.println(ok ? "BLOCK REASON CHECK PASSED" : "BLOCK REASON CHECK FAILED" + (rules ? "" : " (the four creatures were never all out)"));
        System.exit(ok ? 0 : 1);
    }
}
