package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks what a player is shown when an opponent reveals a card from their hand, on the real engine.
 *
 * <pre>RevealHandCheck asked &lt;forgeDir&gt; &lt;dataDir&gt; &lt;lands deck&gt; &lt;Port Town deck&gt;</pre>
 * The opponent plays Port Town and reveals a land from their hand: this player must get a list
 * naming the card, headed "... revealed ... from their hand.", never a bare "Looking at cards in ...".
 *
 * <pre>RevealHandCheck passing &lt;forgeDir&gt; &lt;dataDir&gt; &lt;lands deck&gt; &lt;Port Town deck&gt;</pre>
 * The same while this player is passing until their next turn: they must not be stopped for it,
 * and the log must say what was revealed.
 */
public final class RevealHandCheck {
    public static void main(String[] args) throws Exception {
        boolean passing = args[0].equals("passing");
        ForgeBoot.boot(Path.of(args[1]), Path.of(args[2]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[3]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[4])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        String heading = null, bare = null, note = null;
        int lines = 0, stopsWhilePassing = 0;
        boolean passingOn = false;                               // the opponent may reveal before this player's first turn
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && (passing ? note == null : heading == null)) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (u.log() != null) for (String l : u.log()) if (l.contains("while you were passing") && l.contains("revealed")) note = l;
            if (p != null && p.kind() == View.PromptKind.PRIORITY && u.game() != null && u.game().activeSeat() == Math.max(0, u.game().viewerSeat()) && p.promptId() != answered) passingOn = false;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            if (p.text().toLowerCase().contains("looking at cards")) bare = p.text();
            if (p.kind() == View.PromptKind.SHOW) {
                if (passing && passingOn) stopsWhilePassing++;
                else if (p.text().contains("revealed") && p.text().contains("from their hand")) { heading = p.text(); lines = p.choices().size(); }
            }
            if (passing && p.kind() == View.PromptKind.PRIORITY && g.activeSeat() == Math.max(0, g.viewerSeat())) {
                me.setAutoPass(View.AutoPass.UNTIL_MY_NEXT_TURN);        // "pass until my next turn", asked for again each turn
                passingOn = true;
                continue;
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(0) : List.of());
        }
        boolean ok;
        if (passing) {
            System.out.println("stopped for a reveal while passing: " + stopsWhilePassing + " times; the log says: " + note);
            ok = stopsWhilePassing == 0 && note != null && bare == null;
        } else {
            System.out.println("list headed: " + heading + "  (" + lines + " card" + (lines == 1 ? "" : "s") + " listed)");
            if (bare != null) System.out.println("the bare wording was seen: " + bare);
            ok = heading != null && lines >= 1 && bare == null;
        }
        System.out.println(ok ? "REVEAL HAND CHECK PASSED" : "REVEAL HAND CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
