package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.zone.ZoneType;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks choosing the value of X by typing it, on the real engine.
 *
 * <pre>NumberCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Endless One deck&gt; &lt;lands deck&gt;</pre>
 * Casting Endless One ({X}; enters with X +1/+1 counters) with three lands must ask for a
 * number with nothing to click, only a range. A number below zero is not taken; 2 is accepted, and the creature arrives with two counters, which the
 * table data shows on it.
 */
public final class NumberCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        Game game = GameLogFile.current().game();
        long answered = -1;
        boolean askedToType = false, refused = false, accepted = false, shownOnTable = false;
        String range = "";
        int counters = -1;
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && !shownOnTable) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (accepted && u.game() != null) {
                for (Card c : game.getCardsIn(ZoneType.Battlefield)) if (c.getName().equals("Endless One")) counters = c.getCounters(CounterEnumType.P1P1);
                for (View.PermanentGroup pg : u.game().players().get(Math.max(0, u.game().viewerSeat())).battlefield())
                    if (pg.name().equals("Endless One") && pg.power() == 2 && pg.counters().values().contains(2)) shownOnTable = true;
            }
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            int seat = Math.max(0, g.viewerSeat());
            if (p.kind() == View.PromptKind.CHOOSE_NUMBER && p.choices().isEmpty()) {
                askedToType = true;
                range = p.numberMin() + " to " + (p.numberMax() >= Integer.MAX_VALUE ? "any" : String.valueOf(p.numberMax()));
                refused = !me.respond(p.promptId(), List.of(-4));                // a number below zero is not taken
                accepted = me.respond(p.promptId(), List.of(2));
                continue;
            }
            int pick = 0;
            if (p.kind() == View.PromptKind.PRIORITY && g.stack().isEmpty() && g.activeSeat() == seat && g.phase().startsWith("MAIN")) {
                int land = -1, creature = -1;
                long lands = game.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Forest") && !c.isTapped() && c.getController().getName().equals("You")).count();
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null || String.valueOf(c.label()).contains(":")) continue;
                    for (View.Card h : g.players().get(seat).hand()) if (h.id() == c.objectId()) { if (h.name().equals("Forest")) land = i; else creature = i; }
                }
                pick = land >= 0 ? land : lands >= 3 && creature >= 0 && !accepted ? creature : 0;
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(pick) : List.of());
        }
        System.out.println("asked to type a number: " + askedToType + " (range " + range + "); a number below zero was refused: " + refused
                + "; counters on Endless One after typing 2: " + counters + "; the table shows a 2/2 with 2 counters: " + shownOnTable);
        boolean ok = askedToType && refused && counters == 2 && shownOnTable;
        System.out.println(ok ? "NUMBER CHECK PASSED" : "NUMBER CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
