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
 * The same while this player is passing until their next turn: the card is shown for a moment
 * and the game goes on without an answer, and the log says what was revealed.
 */
public final class RevealHandCheck {
    public static void main(String[] args) throws Exception {
        boolean passing = args[0].equals("passing");
        ForgeBoot.boot(Path.of(args[1]), Path.of(args[2]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = passing ? 1500 : 0;      // passing: the card is held on show for a moment, then the game goes on by itself
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[3]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[4])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        String heading = null, bare = null, note = null;
        int lines = 0, stopsWhilePassing = 0, timedShows = 0;
        boolean wentOn = false, canLookUp = false;
        boolean passingOn = false;                               // the opponent may reveal before this player's first turn
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && (passing ? note == null || !wentOn : heading == null)) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (u.log() != null) for (String l : u.log()) if (l.contains("while you were passing") && l.contains("revealed")) note = l;
            if (p != null && p.kind() == View.PromptKind.PRIORITY && u.game() != null && u.game().activeSeat() == Math.max(0, u.game().viewerSeat()) && p.promptId() != answered) passingOn = false;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            if (p.text().toLowerCase().contains("looking at cards")) bare = p.text();
            if (passing && p.kind() == View.PromptKind.SHOW && p.timeoutMillis() > 0) {
                timedShows++;                                        // left unanswered on purpose: it has to go away by itself
                continue;
            }
            if (timedShows > 0) wentOn = true;                       // another question after it: the game did not wait for us
            if (p.kind() == View.PromptKind.SHOW) {
                if (passing && passingOn) stopsWhilePassing++;
                else if (p.text().contains("revealed") && p.text().contains("from their hand")) {
                    heading = p.text(); lines = p.choices().size();
                    canLookUp = lines > 0 && me.card(p.choices().get(0).label()) != null;       // the table can draw the card and show it large
                }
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
            System.out.println("made to answer a reveal while passing: " + stopsWhilePassing + " times; shown for a moment instead: " + timedShows
                    + " times, and the game went on by itself: " + wentOn + "; the log says: " + note);
            ok = stopsWhilePassing == 0 && timedShows >= 1 && wentOn && note != null && bare == null;
        } else {
            System.out.println("list headed: " + heading + "  (" + lines + " card" + (lines == 1 ? "" : "s") + " listed)");
            if (bare != null) System.out.println("the bare wording was seen: " + bare);
            System.out.println("the revealed card can be looked up by the table: " + canLookUp);
            ok = heading != null && lines >= 1 && bare == null && canLookUp;
        }
        System.out.println(ok ? "REVEAL HAND CHECK PASSED" : "REVEAL HAND CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
