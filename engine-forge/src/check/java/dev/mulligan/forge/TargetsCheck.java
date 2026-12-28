package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks that a spell aimed at a creature tells the table what it is aimed at, and is held
 * long enough to be seen, on the real engine.
 *
 * <pre>TargetsCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;creature deck&gt; &lt;Lightning Bolt deck&gt;</pre>
 * The opponent bolts one of this player's creatures: the thing on the stack must name that
 * creature's group as its target, and must stay on the stack for close to three seconds even
 * though this player has no answer.
 */
public final class TargetsCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 3000;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1, seenId = -1, firstSeen = 0, lastSeen = 0;
        boolean aimedAtMine = false;
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline) {
            SeatLink.TableUpdate u = me.latest();
            if (u.finished()) break;
            View.Game g = u.game();
            long now = System.currentTimeMillis();
            if (g != null) {
                int seat = Math.max(0, g.viewerSeat());
                boolean still = false;
                for (View.StackItem si : g.stack()) {
                    if (seenId == -1 && si.controllerSeat() != seat && !si.targets().isEmpty()) {
                        for (long t : si.targets()) for (View.PermanentGroup pg : g.players().get(seat).battlefield()) if (pg.groupId() == t) aimedAtMine = true;
                        if (aimedAtMine) { seenId = si.id(); firstSeen = now; }
                    }
                    if (si.id() == seenId) { still = true; lastSeen = now; }
                }
                if (seenId != -1 && !still) break;                 // it has resolved: we have our timing
            }
            View.Prompt p = u.prompt();
            if (p == null || p.promptId() == answered || g == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            int seat = Math.max(0, g.viewerSeat());
            int pick = 0;
            if (p.kind() == View.PromptKind.PRIORITY && g.stack().isEmpty() && g.activeSeat() == seat && g.phase().startsWith("MAIN")) {
                int land = -1, creature = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) continue;
                    for (View.Card h : g.players().get(seat).hand()) if (h.id() == c.objectId()) { if (h.name().equals("Forest")) land = i; else if (h.name().equals("Grizzly Bears")) creature = i; }
                }
                pick = land >= 0 ? land : Math.max(creature, 0);
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(pick) : List.of());
        }
        long shownFor = lastSeen - firstSeen;
        System.out.println("a spell aimed at my creature was seen: " + aimedAtMine + "; it stayed on the stack for " + shownFor + " ms");
        boolean ok = aimedAtMine && shownFor >= 2500;
        System.out.println(ok ? "TARGETS CHECK PASSED" : "TARGETS CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
