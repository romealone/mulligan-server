package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks that a big burst of the same trigger does not end the game. Forge calls a draw when one
 * mandatory trigger goes on the stack more than a set number of times without a player doing
 * anything, to stop endless loops; its own number is 50, which a token deck passes honestly
 * (one Hare Apparent making ten Rabbits with six Soul Wardens out is sixty triggers).
 *
 * <pre>ManyTriggersCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;hare and warden deck&gt; &lt;lands-only deck&gt;</pre>
 */
public final class ManyTriggersCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "AI", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        me.setStops(List.of("0:MAIN1", "1:MAIN1"));
        long answered = -1;
        int biggest = 0, seenHares = 0, wardens = 0;
        long deadline = System.currentTimeMillis() + 240_000;
        while (System.currentTimeMillis() < deadline) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) {
                System.out.println("The game ended: result \"" + u.result() + "\" after a burst of " + biggest + " triggers");
                System.out.println("MANY TRIGGERS CHECK FAILED");
                System.exit(1);
            }
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(10); continue; }
            answered = p.promptId();
            View.Player mine = u.game().players().get(Math.max(0, u.game().viewerSeat()));
            int hares = 0;
            wardens = 0;
            for (View.PermanentGroup g : mine.battlefield()) {
                if (g.name().equals("Hare Apparent")) hares += g.count();
                if (g.name().equals("Soul Warden")) wardens += g.count();
            }
            while (seenHares < hares) { biggest = Math.max(biggest, seenHares * wardens); seenHares++; }
            if (p.kind() == View.PromptKind.ORDER) { me.respond(p.promptId(), List.of(0)); continue; }
            boolean quiet = p.kind() == View.PromptKind.PRIORITY && u.game().stack().isEmpty();
            if (quiet && biggest > 60) {
                System.out.println("A burst of " + biggest + " identical triggers resolved and the game goes on (life " + mine.life() + ")");
                System.out.println("MANY TRIGGERS CHECK PASSED");
                System.exit(0);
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
                pick = land >= 0 ? land : warden >= 0 && wardens < 7 ? warden : hare >= 0 ? hare : Math.max(warden, 0);
            }
            me.respond(p.promptId(), List.of(pick));
        }
        System.out.println("MANY TRIGGERS CHECK FAILED: the game did not get far enough (biggest burst " + biggest + ")");
        System.exit(1);
    }
}
