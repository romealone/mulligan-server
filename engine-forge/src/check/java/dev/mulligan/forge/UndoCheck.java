package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks on the real engine that a player can take an action back: play a card from hand,
 * then press Undo until it is no longer offered and see the hand and the table restored.
 *
 * <pre>UndoCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;my deck&gt; &lt;ai deck&gt;</pre>
 */
public final class UndoCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = true;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "AI", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        int played = 0, undone = 0, handBefore = -1;
        boolean undoing = false;
        long deadline = System.currentTimeMillis() + 90_000;
        while (System.currentTimeMillis() < deadline) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(15); continue; }
            answered = p.promptId();
            if (System.getenv("MULLIGAN_DEBUG") != null) {
                StringBuilder sb = new StringBuilder();
                for (View.Choice c : p.choices()) sb.append(c.label() == null ? "card" : c.label()).append(c.objectId() != null ? "#" : "").append(" | ");
                System.out.println("PROMPT " + p.kind() + " [" + u.game().phase() + " active " + u.game().activeSeat() + "] " + p.text() + " :: " + sb);
            }
            View.Player mine = u.game().players().get(Math.max(0, u.game().viewerSeat()));
            int undoAt = -1, cardAt = -1;
            for (int i = 0; i < p.choices().size(); i++) {
                View.Choice c = p.choices().get(i);
                if ("Undo".equals(c.label())) undoAt = i;
                if (c.objectId() != null && cardAt < 0) for (View.Card h : mine.hand()) if (h.id() == c.objectId()) cardAt = i;
            }
            boolean myMain = u.game().activeSeat() == mine.seat() && u.game().phase().startsWith("MAIN");
            if (undoing) {
                if (undoAt >= 0) { undone++; me.respond(p.promptId(), List.of(undoAt)); continue; }
                boolean restored = mine.handSize() == handBefore && mine.permanentCount() == 0;
                System.out.println("played " + played + " cards, pressed Undo " + undone + " times; hand " + mine.handSize() + " (was " + handBefore
                        + "), permanents " + mine.permanentCount());
                System.out.println(restored && undone >= played && played >= 1 ? "UNDO CHECK PASSED" : "UNDO CHECK FAILED");
                System.exit(restored && undone >= played && played >= 1 ? 0 : 1);
            }
            if (myMain && p.kind() == View.PromptKind.PRIORITY && mine.permanentCount() == played) {
                if (handBefore < 0) handBefore = mine.handSize();
                if (cardAt >= 0 && played < 1) { played++; me.respond(p.promptId(), List.of(cardAt)); continue; }
                if (played > 0) { undoing = true; answered = -1; continue; }
            }
            me.respond(p.promptId(), List.of(0));                 // keep, pass, pay automatically
        }
        System.out.println("UNDO CHECK FAILED: never got to play a card (played " + played + ")");
        System.exit(1);
    }
}
