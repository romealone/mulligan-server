package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks stops and passing ahead on the real engine.
 *
 * <p>Part one: with a stop only in my own first main phase, the game never waits for me
 * anywhere else while the stack is empty. Part two: after "Pass until my next turn" the next
 * time I am given priority is in a later turn of my own, and the table says it is passing
 * for me in between.
 *
 * <pre>StopsCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;my deck&gt; &lt;AI deck&gt;</pre> (an AI deck of lands only, so the game lasts)
 */
public final class StopsCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "AI", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        int mainStops = 0, elsewhere = 0, withStack = 0;
        boolean stopsSet = false, passed = false, sawPassing = false, partTwoOk = false;
        int passedInTurn = -1;
        String wrong = null;
        long deadline = System.currentTimeMillis() + 170_000;
        while (System.currentTimeMillis() < deadline) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (u.game() != null && passed && u.game().autoPass() == View.AutoPass.UNTIL_MY_NEXT_TURN) sawPassing = true;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            int seat = Math.max(0, g.viewerSeat());
            if (!stopsSet && g.players().size() == 2) { me.setStops(List.of(seat + ":MAIN1")); stopsSet = true; }
            if (p.kind() != View.PromptKind.PRIORITY) { me.respond(p.promptId(), p.min() == 0 ? List.of() : List.of(0)); continue; }
            boolean myMain = g.activeSeat() == seat && g.phase().equals("MAIN1");
            if (passed) {
                // The first priority after "pass until my next turn".
                partTwoOk = g.activeSeat() == seat && g.turn() > passedInTurn && g.autoPass() == View.AutoPass.OFF;
                if (!partTwoOk) wrong = "after passing ahead in turn " + passedInTurn + " the game next waited in turn " + g.turn()
                        + " (" + g.phase() + ", seat " + g.activeSeat() + "'s turn), pass-ahead " + g.autoPass();
                break;
            }
            if (!g.stack().isEmpty()) withStack++;
            else if (myMain) mainStops++;
            else { elsewhere++; if (wrong == null) wrong = "waited with an empty stack in " + g.phase() + " of seat " + g.activeSeat() + "'s turn " + g.turn(); }
            // Play a land or a card when the game offers one; after a few turns, pass ahead instead.
            int pick = 0;
            if (myMain && g.stack().isEmpty() && mainStops >= 4 && g.turn() >= 4) {
                for (int i = 0; i < p.choices().size(); i++) if ("Pass until my next turn".equals(p.choices().get(i).label())) pick = i;
                if (pick == 0) { wrong = "no \"Pass until my next turn\" button"; break; }
                passed = true; passedInTurn = g.turn();
            } else if (myMain && g.stack().isEmpty()) {
                int land = -1, creature = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    Long id = p.choices().get(i).objectId();
                    if (id == null) continue;
                    for (View.Card h : g.players().get(seat).hand()) if (h.id() == id) {
                        if (h.name().equals("Forest")) land = i;
                        else if (!h.name().equals("Giant Growth") && !h.name().equals("Rancor")) creature = i;
                    }
                }
                pick = land >= 0 ? land : Math.max(creature, 0);
            }
            me.respond(p.promptId(), List.of(pick));
        }
        System.out.println("Stops in my main phase: " + mainStops + "; stops anywhere else with an empty stack: " + elsewhere
                + "; stops to respond to something: " + withStack + "; table said it was passing: " + sawPassing);
        boolean ok = mainStops >= 4 && elsewhere == 0 && partTwoOk && sawPassing && wrong == null;
        if (wrong != null) System.out.println("Problem: " + wrong);
        System.out.println(ok ? "STOPS CHECK PASSED" : "STOPS CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
