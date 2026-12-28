package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Plays Hare Apparent with Moonlit Meditation on it, so the next Hare's Rabbits come in as
 * token copies of the enchanted Hare, and checks the table can still be shown and played:
 * the copies are on the battlefield in the player's view and the game keeps asking questions.
 *
 * <pre>CopyTokenCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;hare and meditation deck&gt; &lt;lands-only deck&gt;</pre>
 */
public final class CopyTokenCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "AI", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1, lastPrompt = System.currentTimeMillis();
        int afterCopies = 0;
        boolean usedMeditation = false;
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (p == null || p.promptId() == answered || u.game() == null) {
                if (System.currentTimeMillis() - lastPrompt > 30_000) {
                    System.out.println("No question for 30 seconds: the table is stuck" + (usedMeditation ? " after Moonlit Meditation was used" : ""));
                    System.out.println("COPY TOKEN CHECK FAILED");
                    System.exit(1);
                }
                Thread.sleep(10);
                continue;
            }
            answered = p.promptId();
            lastPrompt = System.currentTimeMillis();
            View.Player mine = u.game().players().get(Math.max(0, u.game().viewerSeat()));
            int hares = 0, copies = 0;
            boolean enchanted = false;
            for (View.PermanentGroup g : mine.battlefield()) {
                if (g.name().equals("Moonlit Meditation")) enchanted = true;
                if (!g.name().equals("Hare Apparent")) continue;
                if (g.cardKey().startsWith("token:")) copies += g.count(); else hares += g.count();
            }
            if (usedMeditation && copies > 0 && ++afterCopies >= 6) {
                System.out.println("Token copies of Hare Apparent on the table: " + copies + "; the game kept asking (" + afterCopies + " more questions)");
                System.out.println("COPY TOKEN CHECK PASSED");
                System.exit(0);
            }
            if (p.text().startsWith("Use Moonlit Meditation?")) { usedMeditation = true; me.respond(p.promptId(), List.of(0)); continue; }
            if (p.kind() != View.PromptKind.PRIORITY) {
                // targets: the first card offered; anything else: the first button, or nothing when nothing is needed
                int card = -1;
                if (p.text().contains("choose target")) for (int i = 0; i < p.choices().size(); i++) if (p.choices().get(i).groupId() != null) { card = i; break; }
                me.respond(p.promptId(), card >= 0 ? List.of(card) : p.min() == 0 ? List.of() : List.of(0));
                continue;
            }
            int pick = 0;
            if (u.game().stack().isEmpty() && u.game().activeSeat() == mine.seat() && u.game().phase().startsWith("MAIN")) {
                int land = -1, aura = -1, hare = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) continue;
                    for (View.Card h : mine.hand()) if (h.id() == c.objectId()) {
                        if (h.name().equals("Plains") || h.name().equals("Island")) land = i;
                        if (h.name().equals("Moonlit Meditation")) aura = i;
                        if (h.name().equals("Hare Apparent")) hare = i;
                    }
                }
                pick = land >= 0 ? land : aura >= 0 && hares > 0 && !enchanted ? aura : hare >= 0 && (enchanted || hares == 0 || aura < 0) ? hare : 0;
            }
            me.respond(p.promptId(), List.of(pick));
        }
        System.out.println("COPY TOKEN CHECK FAILED: the game did not get far enough (Moonlit Meditation used: " + usedMeditation + ")");
        System.exit(1);
    }
}
