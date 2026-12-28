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
 * Checks picking several things one click at a time (proliferate), on the real engine.
 *
 * <pre>SelectSeveralCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Arcbound Worker and Steady Progress deck&gt; &lt;lands deck&gt;</pre>
 * The player proliferates with two creatures that each have a counter. Before anything is picked
 * the finishing button reads "Select none"; after clicking the creature it is marked as
 * selected and the button reads "Select this 1"; clicking it again takes it back out; with two
 * picked it reads "Select these 2"; and accepting gives both another counter.
 */
public final class SelectSeveralCheck {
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
        boolean sawNone = false, sawMarked = false, sawOne = false, sawUnmarked = false, sawBoth = false, accepted = false;
        int clicks = 0, counters = 0;
        long deadline = System.currentTimeMillis() + 230_000;
        while (System.currentTimeMillis() < deadline) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (accepted) {
                int least = 99;
                for (Card c : game.getCardsIn(ZoneType.Battlefield)) if (c.getName().equals("Arcbound Worker")) least = Math.min(least, c.getCounters(CounterEnumType.P1P1));
                counters = least == 99 ? 0 : least;
                if (counters >= 2) break;
            }
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            int seat = Math.max(0, g.viewerSeat());
            View.Player mine = g.players().get(seat);

            // The proliferate question: a finishing button that starts "Select", and my two Workers to click.
            int finish = -1;
            java.util.List<Integer> mineToClick = new java.util.ArrayList<>();
            int markedCount = 0;
            for (int i = 0; i < p.choices().size(); i++) {
                View.Choice c = p.choices().get(i);
                String label = String.valueOf(c.label());
                if (c.objectId() == null && c.seat() == null && label.startsWith("Select ")) finish = i;
                if (c.objectId() != null && label.endsWith("Arcbound Worker")) { mineToClick.add(i); if (label.startsWith(TableWords.SELECTED)) markedCount++; }
            }
            if (!accepted && finish >= 0 && mineToClick.size() >= 2 && p.kind() != View.PromptKind.PRIORITY) {
                String button = p.choices().get(finish).label();
                int first = mineToClick.get(0), second = mineToClick.get(1);
                if (clicks == 0) { sawNone = button.equals("Select none") && markedCount == 0; clicks++; me.respond(p.promptId(), List.of(first)); continue; }
                if (clicks == 1) { sawMarked = markedCount == 1; sawOne = button.equals("Select this 1"); clicks++; me.respond(p.promptId(), List.of(first)); continue; }   // take it back out
                if (clicks == 2) { sawUnmarked = markedCount == 0 && button.equals("Select none"); clicks++; me.respond(p.promptId(), List.of(first)); continue; }      // and in again
                if (clicks == 3) { clicks++; me.respond(p.promptId(), List.of(second)); continue; }
                sawBoth = markedCount == 2 && button.equals("Select these 2");
                accepted = true;
                me.respond(p.promptId(), List.of(finish));
                continue;
            }
            int pick = 0;
            if (p.kind() == View.PromptKind.PRIORITY && g.stack().isEmpty() && g.activeSeat() == seat && g.phase().startsWith("MAIN")) {
                int land = -1, creature = -1, spell = -1;
                long workers = game.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Arcbound Worker")).count();
                long lands = game.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Island") && !c.isTapped()).count();
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null || String.valueOf(c.label()).contains(":")) continue;
                    for (View.Card h : mine.hand()) if (h.id() == c.objectId()) {
                        if (h.name().equals("Island")) land = i; else if (h.name().equals("Arcbound Worker")) creature = i; else spell = i;
                    }
                }
                pick = land >= 0 ? land : workers < 2 && creature >= 0 ? creature : workers >= 2 && lands >= 3 && spell >= 0 && !accepted ? spell : 0;
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(pick) : List.of());
        }
        System.out.println("button said \"Select none\" first: " + sawNone + "; after a click the creature was marked: " + sawMarked + " and the button said \"Select this 1\": " + sawOne
                + "; a second click took it back out: " + sawUnmarked + "; with both picked it said \"Select these 2\": " + sawBoth + "; fewest counters on a Worker after accepting: " + counters);
        boolean ok = sawNone && sawMarked && sawOne && sawUnmarked && sawBoth && counters >= 2;
        System.out.println(ok ? "SELECT SEVERAL CHECK PASSED" : "SELECT SEVERAL CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
