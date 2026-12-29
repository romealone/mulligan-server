package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks that confirming a block the rules do not allow is explained, on the real engine.
 *
 * <pre>MenaceBlockCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;deck with Grizzly Bears&gt; &lt;Boggart Brute deck&gt;</pre>
 * The opponent attacks with Boggart Brute (menace). The player assigns one Grizzly Bears to block
 * it and says they are done. Expected: the block step stays, and now begins "Not allowed: Boggart
 * Brute has menace: it must be blocked by two or more creatures...". Taking the block back and
 * then confirming must be accepted.
 */
public final class MenaceBlockCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        int stage = 0;                       // 0 waiting for the attack, 1 one blocker assigned, 2 confirmed too early, 3 block taken back, 4 confirmed with none
        String told = null;
        boolean accepted = false;
        long deadline = System.currentTimeMillis() + 230_000;
        while (System.currentTimeMillis() < deadline && !accepted) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            if (stage == 4 && p.kind() != View.PromptKind.DECLARE_BLOCKERS) { accepted = true; break; }
            if (p.kind() == View.PromptKind.DECLARE_BLOCKERS) {
                int bears = -1, brute = -1, done = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) { if (done < 0) done = i; continue; }
                    if ("Grizzly Bears".equals(c.label()) && bears < 0) bears = i;
                    if ("Boggart Brute".equals(c.label()) && brute < 0) brute = i;
                }
                if (stage == 0 && bears >= 0 && brute >= 0) { stage = 1; me.respond(p.promptId(), List.of(bears, brute)); continue; }
                if (stage == 1) { stage = 2; me.respond(p.promptId(), List.of(done)); continue; }                      // "Block with 1 creature"
                if (stage == 2) { told = p.text(); stage = 3; me.respond(p.promptId(), List.of(bears, brute)); continue; }   // the same pair again takes it back
                if (stage == 3) { stage = 4; me.respond(p.promptId(), List.of(done)); continue; }                      // "No blocks"
                me.respond(p.promptId(), List.of(done));
                continue;
            }
            if (p.kind() != View.PromptKind.PRIORITY) { me.respond(p.promptId(), p.min() == 0 ? List.of() : List.of(0)); continue; }
            int pick = 0;
            if (g.stack().isEmpty() && g.activeSeat() == 0 && g.phase().startsWith("MAIN")) {
                int land = -1, creature = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) continue;
                    for (View.Card h : g.players().get(0).hand()) if (h.id() == c.objectId()) { if (h.name().equals("Forest")) land = i; else if (h.name().equals("Grizzly Bears")) creature = i; }
                }
                pick = land >= 0 ? land : Math.max(creature, 0);
            }
            me.respond(p.promptId(), List.of(pick));
        }
        System.out.println("after confirming one blocker on a creature with menace: " + (told == null ? "(never got that far, stage " + stage + ")" : told.substring(0, Math.min(170, told.length()))));
        System.out.println("confirming with the block taken back was accepted: " + accepted);
        boolean ok = told != null && told.startsWith("Not allowed: Boggart Brute has menace: it must be blocked by two or more creatures") && accepted;
        System.out.println(ok ? "MENACE BLOCK CHECK PASSED" : "MENACE BLOCK CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
