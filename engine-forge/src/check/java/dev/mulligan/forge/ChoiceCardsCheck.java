package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;
import forge.game.Game;
import forge.game.zone.ZoneType;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks that cards offered by name in a question can be looked at, on the real engine.
 *
 * <pre>ChoiceCardsCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Anticipate deck&gt; &lt;lands deck&gt;</pre>
 * Anticipate shows the top three cards of the player's library and asks which to keep. Each
 * of the three must come with its name, and the table must be able to look each one up, so that
 * pointing at its button can show the card.
 */
public final class ChoiceCardsCheck {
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
        int offered = 0, known = 0;
        String question = "";
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && offered == 0) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            int seat = Math.max(0, g.viewerSeat());
            int pick = 0;
            if (p.kind() == View.PromptKind.PRIORITY && g.stack().isEmpty() && g.activeSeat() == seat && g.phase().startsWith("MAIN")) {
                int land = -1, spell = -1;
                long islands = game.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Island") && !c.isTapped() && c.getController().getName().equals("You")).count();
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null || String.valueOf(c.label()).contains(":")) continue;
                    for (View.Card h : g.players().get(seat).hand()) if (h.id() == c.objectId()) { if (h.name().equals("Island")) land = i; else if (h.name().equals("Anticipate")) spell = i; }
                }
                pick = land >= 0 ? land : islands >= 2 && spell >= 0 ? spell : 0;
            } else if (p.kind() != View.PromptKind.PRIORITY && p.text().toLowerCase().contains("hand") && !g.stack().isEmpty()) {
                // "Choose card(s) to put into hand": the top three of the library.
                int cards = 0, can = 0;
                for (View.Choice c : p.choices()) if (c.objectId() != null) { cards++; if (me.card(c.label()) != null) can++; }
                if (cards >= 2) { offered = cards; known = can; question = p.text(); }
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(pick) : List.of());
        }
        System.out.println("\"" + question + "\" offered " + offered + " cards; the table can look up " + known + " of them");
        boolean ok = offered >= 2 && known == offered;
        System.out.println(ok ? "CHOICE CARDS CHECK PASSED" : "CHOICE CARDS CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
