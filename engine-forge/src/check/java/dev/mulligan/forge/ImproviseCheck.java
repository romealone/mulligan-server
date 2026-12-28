package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;
import forge.game.Game;
import forge.game.zone.ZoneType;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks that improvise works at this table, on the real engine.
 *
 * <pre>ImproviseCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Reverse Engineer and Ornithopter deck&gt; &lt;lands deck&gt;</pre>
 * Reverse Engineer costs {3}{U}{U} and has improvise. With exactly two untapped Islands and
 * three untapped Ornithopters it can only be cast by tapping the three artifacts for the
 * generic part. The check casts it that way and expects it to resolve with the artifacts tapped.
 */
public final class ImproviseCheck {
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
        boolean tried = false, offered = false, resolved = false;
        long tappedArtifacts = 0, inGraveyardBefore = 0;
        List<String> asked = new ArrayList<>();
        long deadline = System.currentTimeMillis() + 220_000;
        while (System.currentTimeMillis() < deadline && !resolved) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (tried) {
                // One more in the graveyard than when it was cast: copies discarded earlier do not count.
                resolved = game.getCardsIn(ZoneType.Graveyard).stream().filter(c -> c.getName().equals("Reverse Engineer")).count() > inGraveyardBefore;
                tappedArtifacts = Math.max(tappedArtifacts, game.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Ornithopter") && c.isTapped()).count());
                if (resolved) break;
            }
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            int seat = Math.max(0, g.viewerSeat());
            long islands = game.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Island") && !c.isTapped() && c.getController().getName().equals("You")).count();
            long allIslands = game.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Island") && c.getController().getName().equals("You")).count();
            long thopters = game.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Ornithopter") && !c.isTapped()).count();
            if (p.kind() == View.PromptKind.PRIORITY && g.stack().isEmpty() && g.activeSeat() == seat && g.phase().startsWith("MAIN") && !tried) {
                int land = -1, thopter = -1, spell = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null || String.valueOf(c.label()).contains(":")) continue;
                    for (View.Card h : g.players().get(seat).hand()) if (h.id() == c.objectId()) {
                        if (h.name().equals("Island")) land = i; else if (h.name().equals("Ornithopter")) thopter = i; else if (h.name().equals("Reverse Engineer")) spell = i;
                    }
                }
                int pick;
                if (thopter >= 0) pick = thopter;                                    // free: get them all out
                else if (land >= 0 && allIslands < 2) pick = land;                   // stop at two Islands, so mana alone can never pay
                else if (islands == 2 && thopters >= 3 && spell >= 0) {
                    pick = spell; tried = true;
                    inGraveyardBefore = game.getCardsIn(ZoneType.Graveyard).stream().filter(c -> c.getName().equals("Reverse Engineer")).count();
                }
                else pick = 0;
                me.respond(p.promptId(), List.of(pick));
                continue;
            }
            if (tried && p.kind() != View.PromptKind.PRIORITY) {
                if (asked.size() < 6) { StringBuilder b = new StringBuilder(p.kind() + ": " + p.text().replace('\n', ' ')); if (b.length() > 170) b.setLength(170); b.append(" ->"); for (View.Choice c : p.choices()) b.append(" [").append(c.label()).append("]"); asked.add(b.toString()); }
                // While this is being paid for: click the Ornithopters it offers one at a time (a picked one
                // is relabelled, so it is not clicked twice), then accept.
                List<Integer> picks = new ArrayList<>();
                int accept = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    String label = String.valueOf(c.label());
                    if (c.objectId() != null && label.equals("Ornithopter")) picks.add(i);
                    if (c.objectId() == null && (label.startsWith("Select th") || label.equals("OK") || label.equals("Done"))) accept = i;
                }
                if (!picks.isEmpty()) offered = true;
                long picked = p.choices().stream().filter(c -> c.objectId() != null && String.valueOf(c.label()).endsWith("Ornithopter") && !String.valueOf(c.label()).equals("Ornithopter")).count();
                if (picked >= 3 && accept >= 0) { me.respond(p.promptId(), List.of(accept)); continue; }     // three pay for {3}; a fourth would be refused
                if (!picks.isEmpty()) { me.respond(p.promptId(), List.of(picks.get(0))); continue; }
                if (accept >= 0) { me.respond(p.promptId(), List.of(accept)); continue; }
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(0) : List.of());
        }
        for (String a : asked.subList(0, Math.min(asked.size(), 6))) System.out.println("  asked: " + a);
        System.out.println("tried to cast it: " + tried + "; artifacts were offered to tap: " + offered + "; artifacts tapped: " + tappedArtifacts + "; it resolved: " + resolved);
        boolean ok = tried && resolved && tappedArtifacts >= 3;
        System.out.println(ok ? "IMPROVISE CHECK PASSED" : "IMPROVISE CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
