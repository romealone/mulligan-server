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
 * Checks what a player is shown of an opponent's library, on the real engine.
 *
 * <pre>LibraryTopCheck revealed &lt;forgeDir&gt; &lt;dataDir&gt; &lt;lands deck&gt; &lt;Courser of Kruphix deck&gt;</pre>
 * The opponent plays with the top card of their library revealed: this player must see that
 * card, marked as shown to everyone, and it must be the card that is really on top.
 *
 * <pre>LibraryTopCheck private &lt;forgeDir&gt; &lt;dataDir&gt; &lt;lands deck&gt; &lt;Vizier of the Menagerie deck&gt;</pre>
 * The opponent may look at their own top card: this player must never be shown it.
 */
public final class LibraryTopCheck {
    public static void main(String[] args) throws Exception {
        boolean revealed = args[0].equals("revealed");
        String creature = revealed ? "Courser of Kruphix" : "Vizier of the Menagerie";
        ForgeBoot.boot(Path.of(args[1]), Path.of(args[2]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[3]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[4])))));
        SeatLink me = table.humanSeats().get(0);
        Game game = GameLogFile.current().game();
        long answered = -1;
        int withCreature = 0, shown = 0, shownPublic = 0, rightCard = 0, shownBefore = 0;
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && withCreature < 12) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            View.Player theirs = g.players().get(1 - Math.max(0, g.viewerSeat()));
            // Compare with the real game only while nothing is moving: the stack is empty.
            boolean out = false;
            for (Card c : game.getCardsIn(ZoneType.Battlefield)) if (c.getName().equals(creature)) out = true;
            if (g.stack().isEmpty() && game.getStack().isEmpty()) {
                forge.game.player.Player alex = null;
                for (forge.game.player.Player pl : game.getPlayers()) if (pl.getName().startsWith("Alex")) alex = pl;
                Card top = alex == null || alex.getCardsIn(ZoneType.Library).isEmpty() ? null : alex.getCardsIn(ZoneType.Library).get(0);
                if (out && top != null) {
                    withCreature++;
                    if (!theirs.libraryTop().isEmpty()) {
                        shown++;
                        if (theirs.libraryTopPublic()) shownPublic++;
                        if (theirs.libraryTop().get(0).name().equals(top.getName())) rightCard++;
                    }
                } else if (!out && !theirs.libraryTop().isEmpty()) shownBefore++;
            }
            me.respond(p.promptId(), p.min() == 0 ? List.of() : List.of(0));
        }
        System.out.println("looks with " + creature + " out: " + withCreature + "; top card shown: " + shown + " (to everyone: " + shownPublic
                + ", the right card: " + rightCard + "); shown without it: " + shownBefore);
        boolean ok = withCreature >= 3 && shownBefore == 0
                && (revealed ? shown == withCreature && shownPublic == shown && rightCard == shown : shown == 0);
        System.out.println(ok ? "LIBRARY TOP CHECK PASSED" : "LIBRARY TOP CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
