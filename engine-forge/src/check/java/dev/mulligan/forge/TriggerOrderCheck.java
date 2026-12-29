package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks on the real engine that triggers which happen together are never lost. The deck is
 * Hare Apparent with Soul Warden: each Hare arriving with a Warden out makes two different
 * triggers at once, so the player is asked for an order, and from the second time on the engine
 * hands the triggers over already placed. Every Hare must still make its Rabbits: with n Hares
 * out, the next one makes n.
 *
 * <pre>TriggerOrderCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;hare deck&gt; &lt;lands-only deck&gt;</pre>
 */
public final class TriggerOrderCheck {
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
        // "passing": a Hare that will set off two different abilities is cast with "pass until my
        // next turn" on. The player asked not to be stopped, so the order must not be asked.
        boolean passing = args.length > 4 && args[4].equals("passing");
        int seenHares = 0, expected = 0, together = 0, orderPrompts = 0, castPassing = 0, askedWhilePassing = 0;
        long deadline = System.currentTimeMillis() + 150_000;
        while (System.currentTimeMillis() < deadline) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(10); continue; }
            answered = p.promptId();
            View.Player mine = u.game().players().get(Math.max(0, u.game().viewerSeat()));
            int hares = 0, rabbits = 0, wardens = 0;
            for (View.PermanentGroup g : mine.battlefield()) {
                if (g.name().equals("Hare Apparent")) hares += g.count();
                if (g.name().startsWith("Rabbit")) rabbits += g.count();
                if (g.name().equals("Soul Warden")) wardens += g.count();
            }
            while (seenHares < hares) { expected += seenHares; if (wardens > 0) together++; seenHares++; }
            if (p.kind() == View.PromptKind.ORDER && u.game().autoPass() != null && u.game().autoPass() != View.AutoPass.OFF) askedWhilePassing++;
            if (p.kind() == View.PromptKind.ORDER) { orderPrompts++; me.respond(p.promptId(), List.of(0)); continue; }
            boolean quiet = p.kind() == View.PromptKind.PRIORITY && u.game().stack().isEmpty();
            if (quiet && (hares >= 6 || u.game().turn() > 16) && u.game().activeSeat() == mine.seat()) {
                boolean ok = rabbits == expected && together >= 2 && hares >= 3;
                if (passing) {
                    System.out.println("Hares cast while passing ahead: " + castPassing + "; order questions asked while passing: " + askedWhilePassing);
                    ok &= castPassing >= 2 && askedWhilePassing == 0;
                }
                System.out.println("Hares " + hares + ", Rabbits " + rabbits + " (should be " + expected + "); Hares that arrived with a Soul Warden out: "
                        + together + "; order questions asked: " + orderPrompts);
                System.out.println(ok ? "TRIGGER ORDER CHECK PASSED" : "TRIGGER ORDER CHECK FAILED");
                System.exit(ok ? 0 : 1);
            }
            int pick = 0;
            if (quiet && u.game().activeSeat() == mine.seat() && u.game().phase().startsWith("MAIN")) {
                int land = -1, warden = -1, hare = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) continue;
                    for (View.Card h : mine.hand()) if (h.id() == c.objectId()) {
                        if (h.name().equals("Plains")) land = i;
                        if (h.name().equals("Soul Warden")) warden = i;
                        if (h.name().equals("Hare Apparent")) hare = i;
                    }
                }
                pick = land >= 0 ? land : warden >= 0 && wardens == 0 ? warden : hare >= 0 ? hare : 0;
            }
            // The Hare is being paid for: from here, pass ahead. (Nothing else is asked before it resolves.)
            if (passing && p.text() != null && p.text().startsWith("Pay ") && p.text().contains("Hare Apparent") && wardens > 0 && hares >= 1
                    && (u.game().autoPass() == null || u.game().autoPass() == View.AutoPass.OFF)) {
                castPassing++;
                me.setAutoPass(View.AutoPass.UNTIL_MY_NEXT_TURN);
            }
            me.respond(p.promptId(), List.of(pick));
        }
        System.out.println("TRIGGER ORDER CHECK FAILED: the game did not get far enough");
        System.exit(1);
    }
}
