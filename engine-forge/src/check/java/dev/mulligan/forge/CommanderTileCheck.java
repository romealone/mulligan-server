package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks what the commander's tile in the window relies on to be clickable.
 *
 * <pre>CommanderTileCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Commander deck&gt; &lt;Commander deck&gt;</pre>
 * The window casts a commander from its tile by answering with the choice that carries the
 * commander's own number. Expected: once it can be paid for, the question to the player has such a
 * choice; answering with it (and paying) puts the commander onto the battlefield, and the table
 * then says so.
 */
public final class CommanderTileCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Commander", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        boolean offered = false, clicked = false, inPlay = false;
        String name = null;
        long deadline = System.currentTimeMillis() + 230_000;
        while (System.currentTimeMillis() < deadline && !inPlay) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (u.game() != null && !u.game().players().get(0).commanders().isEmpty()) {
                View.Commander c = u.game().players().get(0).commanders().get(0);
                name = c.name();
                if (clicked && c.zone().equals("Battlefield")) { inPlay = true; break; }
            }
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            View.Player mine = g.players().get(0);
            if (p.kind() == View.PromptKind.PRIORITY && g.stack().isEmpty() && g.activeSeat() == 0 && g.phase().startsWith("MAIN") && !clicked) {
                long commander = mine.commanders().isEmpty() || !mine.commanders().get(0).zone().equals("Command") ? -1 : mine.commanders().get(0).id();
                int land = -1, tile = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) continue;
                    if (c.objectId() == commander) tile = i;
                    for (View.Card h : mine.hand()) if (h.id() == c.objectId() && (h.name().equals("Forest") || h.name().equals("Mountain") || h.name().equals("Island") || h.name().equals("Plains") || h.name().equals("Swamp"))) land = i;
                }
                if (land >= 0) { me.respond(p.promptId(), List.of(land)); continue; }
                if (tile >= 0) { offered = true; clicked = true; me.respond(p.promptId(), List.of(tile)); continue; }
                me.respond(p.promptId(), List.of(0));
                continue;
            }
            // Paying and anything else: the first button ("Pay automatically"), or nothing.
            int button = -1;
            for (int i = 0; i < p.choices().size(); i++) if (p.choices().get(i).objectId() == null && p.choices().get(i).seat() == null) { button = i; break; }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY ? List.of(0) : button >= 0 ? List.of(button) : p.min() > 0 ? List.of(0) : List.of());
        }
        System.out.println("commander: " + name + "; offered as a choice with its own number: " + offered + "; on the battlefield after choosing it: " + inPlay);
        boolean ok = offered && inPlay;
        System.out.println(ok ? "COMMANDER TILE CHECK PASSED" : "COMMANDER TILE CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
