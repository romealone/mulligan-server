package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;
import forge.game.Game;
import forge.game.zone.ZoneType;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks that an ability given to a creature is reported, and a printed one is not, on the real engine.
 *
 * <pre>GrantedCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Grizzly Bears and Rancor deck&gt; &lt;lands deck&gt;</pre>
 * Rancor (enchanted creature gets +2/+0 and has trample) goes on Grizzly Bears: the table must
 * show those Bears as 4/2 with "granted:Trample", and before that with nothing granted.
 */
public final class GrantedCheck {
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
        boolean plainFirst = false, given = false, wrongBefore = false;
        String seen = "";
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && !given) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            View.Game g = u.game();
            if (g != null) {
                int seat = Math.max(0, g.viewerSeat());
                for (View.PermanentGroup pg : g.players().get(seat).battlefield()) {
                    if (!pg.name().equals("Grizzly Bears")) continue;
                    boolean trample = pg.counters().containsKey(View.GRANTED + "Trample");
                    if (pg.power() == 2 && pg.counters().isEmpty()) plainFirst = true;
                    if (pg.power() == 2 && !pg.counters().isEmpty()) wrongBefore = true;
                    if (pg.power() == 4 && trample) { given = true; seen = pg.power() + "/" + pg.toughness() + " " + pg.counters().keySet(); }
                }
            }
            if (p == null || p.promptId() == answered || g == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            int seat = Math.max(0, g.viewerSeat());
            int pick = 0;
            boolean bearsOut = game.getCardsIn(ZoneType.Battlefield).stream().anyMatch(c -> c.getName().equals("Grizzly Bears"));
            if (p.kind() == View.PromptKind.PRIORITY && g.stack().isEmpty() && g.activeSeat() == seat && g.phase().startsWith("MAIN")) {
                int land = -1, bears = -1, rancor = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null || String.valueOf(c.label()).contains(":")) continue;
                    for (View.Card h : g.players().get(seat).hand()) if (h.id() == c.objectId()) {
                        if (h.name().equals("Forest")) land = i; else if (h.name().equals("Grizzly Bears")) bears = i; else rancor = i;
                    }
                }
                pick = land >= 0 ? land : !bearsOut && bears >= 0 ? bears : bearsOut && rancor >= 0 ? rancor : 0;
            } else if (p.kind() != View.PromptKind.PRIORITY) {
                // Choosing what Rancor goes on: the Bears on the battlefield.
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() != null && "Grizzly Bears".equals(c.label()) && c.groupId() != null) pick = i;
                }
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(pick) : List.of());
        }
        System.out.println("plain Bears showed nothing given: " + (plainFirst && !wrongBefore) + "; with Rancor: " + seen);
        boolean ok = plainFirst && !wrongBefore && given;
        System.out.println(ok ? "GRANTED CHECK PASSED" : "GRANTED CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
