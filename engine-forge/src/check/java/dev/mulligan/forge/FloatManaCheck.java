package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks floating mana on the real engine, with the play that needs it: tap a Forest for mana,
 * change your mind and click it again to untap it and take the mana back, tap it once more,
 * then play Simic Growth Chamber and return that same (now tapped) Forest to hand, then spend
 * the floating mana on Llanowar Elves.
 *
 * <pre>FloatManaCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;forest, growth chamber and elves deck&gt; &lt;lands-only deck&gt;</pre>
 */
public final class FloatManaCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = args.length > 4 && args[4].equals("undo");      // the take-back must work with the table's Undo on or off
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "AI", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        int step = 0;            // 0 nothing yet, 1 Forest tapped for mana, 2 Chamber played, 3 Forest returned, 4 Elves cast
        boolean stopsSet = false;
        int forestTurn = -1;     // the turn the Forest was played: the Chamber needs a later turn's land drop
        String problem = null;
        long deadline = System.currentTimeMillis() + 150_000;
        while (System.currentTimeMillis() < deadline && problem == null) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            int seat = Math.max(0, g.viewerSeat());
            if (!stopsSet) { me.setStops(List.of(seat + ":MAIN1")); stopsSet = true; }
            View.Player mine = g.players().get(seat);
            int forests = 0, chambers = 0, elves = 0;
            for (View.PermanentGroup pg : mine.battlefield()) {
                if (pg.name().equals("Forest")) forests += pg.count();
                if (pg.name().equals("Simic Growth Chamber")) chambers += pg.count();
                if (pg.name().equals("Llanowar Elves")) elves += pg.count();
            }
            int floating = mine.manaPool().getOrDefault("G", 0);
            boolean handForest = false, handChamber = false, handElves = false;
            for (View.Card h : mine.hand()) {
                handForest |= h.name().equals("Forest"); handChamber |= h.name().equals("Simic Growth Chamber"); handElves |= h.name().equals("Llanowar Elves");
            }
            if (step == 4 && elves == 0 && (p.kind() != View.PromptKind.PRIORITY || !g.stack().isEmpty())) {     // paying for the Elves: let the game pay, which must use the floating mana
                me.respond(p.promptId(), List.of(0));
                continue;
            }
            if (step == 4) {
                boolean ok = elves == 1 && forests == 0 && chambers == 1;
                System.out.println("Forest tapped for mana, untapped again (mana taken back), tapped once more, returned to hand by Simic Growth Chamber, and the floating mana paid for Llanowar Elves: "
                        + "Forests on the battlefield " + forests + ", Growth Chambers " + chambers + ", Elves " + elves);
                System.out.println(ok ? "FLOAT MANA CHECK PASSED" : "FLOAT MANA CHECK FAILED");
                System.exit(ok ? 0 : 1);
            }
            if (p.kind() != View.PromptKind.PRIORITY) {
                int pick = -1;
                if (step == 2) {                                   // which land goes back: the Forest
                    for (int i = 0; i < p.choices().size(); i++) if ("Forest".equals(p.choices().get(i).label()) && p.choices().get(i).objectId() != null) pick = i;
                    if (pick >= 0) step = 3;
                }
                me.respond(p.promptId(), pick >= 0 ? List.of(pick) : p.min() == 0 ? List.of() : List.of(0));
                continue;
            }
            boolean myMain = g.activeSeat() == seat && g.phase().equals("MAIN1") && g.stack().isEmpty();
            int pick = 0;
            if (myMain) {
                if (step == 3 && floating != 1) problem = "after the Forest went back to hand the floating mana was " + floating + ", not 1";
                if (step == 10 && floating != 1) problem = "tapping the Forest did not show 1 floating green mana (shown: " + mine.manaPool() + ")";
                if (step == 11 && floating != 0) problem = "taking the mana back left " + floating + " floating";
                if (step == 1 && floating != 1) problem = "tapping the Forest did not show 1 floating green mana (shown: " + mine.manaPool() + ")";
                String want = step == 0 && forests == 0 && handForest ? "hand:Forest"
                        : step == 0 && forests == 1 && handChamber && handElves && g.turn() != forestTurn ? "Tap for mana: Forest"
                        : step == 10 ? "Take back mana: Forest" : step == 11 ? "Tap for mana: Forest"
                        : step == 1 ? "hand:Simic Growth Chamber" : step == 3 ? "hand:Llanowar Elves" : null;
                if (want != null) {
                    pick = -1;
                    for (int i = 0; i < p.choices().size() && pick < 0; i++) {
                        View.Choice c = p.choices().get(i);
                        if (c.objectId() == null) continue;
                        if (want.startsWith("hand:")) { for (View.Card h : mine.hand()) if (h.id() == c.objectId() && h.name().equals(want.substring(5))) pick = i; }
                        else if (want.equals(c.label())) pick = i;
                    }
                    if (pick < 0) { problem = "the game did not offer \"" + want + "\" (step " + step + ")"; break; }
                    if (want.equals("hand:Forest")) forestTurn = g.turn();
                    if (want.startsWith("Take back")) step = 11;
                    else if (want.startsWith("Tap for mana")) step = step == 0 ? 10 : 1;
                    else if (want.endsWith("Chamber")) step = 2;
                    else if (want.endsWith("Elves")) step = 4;
                }
            }
            me.respond(p.promptId(), List.of(pick));
        }
        System.out.println("FLOAT MANA CHECK FAILED: " + (problem != null ? problem : "the game did not get far enough (step " + step + ")"));
        System.exit(1);
    }
}
