package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.zone.ZoneType;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Two things about combat, on the real engine.
 *
 * <pre>CombatCheck elder &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Sakura-Tribe Elder deck&gt; &lt;a deck that attacks&gt;</pre>
 * After blocking with Sakura-Tribe Elder the player is asked what to do before damage, and can
 * sacrifice the Elder there.
 *
 * <pre>CombatCheck all &lt;forgeDir&gt; &lt;dataDir&gt; &lt;creature deck&gt; &lt;lands deck&gt;</pre>
 * With two opponents, "Attack with all" is offered once per opponent, and choosing the second
 * opponent sends every attacker at that one.
 */
public final class CombatCheck {
    public static void main(String[] args) throws Exception {
        boolean elder = args[0].equals("elder");
        ForgeBoot.boot(Path.of(args[1]), Path.of(args[2]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        List<SeatSpec> seats = new ArrayList<>();
        seats.add(new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[3]))));
        seats.add(new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[4]))));
        if (!elder) seats.add(new SeatSpec(2, true, "Blake", "theirs", ForgeTable.readDeck(Path.of(args[4]))));
        ForgeTable.Table table = ForgeTable.start("Constructed", seats);
        SeatLink me = table.humanSeats().get(0);
        Game game = GameLogFile.current().game();
        long answered = -1;
        boolean blocked = false, askedAfterBlock = false, sacrificed = false;
        boolean offeredBoth = false, sent = false, allAtBlake = false;
        int attackers = 0;
        long deadline = System.currentTimeMillis() + 230_000;
        while (System.currentTimeMillis() < deadline && !(elder ? sacrificed : allAtBlake)) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Game g = u.game();
            int seat = Math.max(0, g.viewerSeat());
            View.Player mine = g.players().get(seat);

            if (sent && !allAtBlake) {                         // the answer to "attack with all: Blake" has been carried out
                forge.game.combat.Combat combat = game.getCombat();
                if (combat != null && !combat.getAttackers().isEmpty()) {
                    attackers = combat.getAttackers().size();
                    allAtBlake = true;
                    for (Card a : combat.getAttackers()) {
                        forge.game.GameEntity at = combat.getDefenderByAttacker(a);
                        if (!(at instanceof forge.game.player.Player pl) || !pl.getName().startsWith("Blake")) allAtBlake = false;
                    }
                    break;
                }
            }
            if (elder && askedAfterBlock) {
                for (Card c : game.getCardsIn(ZoneType.Graveyard)) if (c.getName().equals("Sakura-Tribe Elder") && c.getOwner().getName().equals("You")) sacrificed = true;
                if (sacrificed) break;
            }

            if (p.kind() == View.PromptKind.DECLARE_BLOCKERS) {
                int mineIdx = -1, theirs = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null && c.groupId() == null) continue;
                    if ("Sakura-Tribe Elder".equals(c.label())) mineIdx = i; else if (c.seat() == null) theirs = i;
                }
                if (elder && !blocked && mineIdx >= 0 && theirs >= 0) { blocked = true; me.respond(p.promptId(), List.of(mineIdx, theirs)); continue; }
                me.respond(p.promptId(), List.of(0));
                continue;
            }
            if (p.kind() == View.PromptKind.DECLARE_ATTACKERS) {
                int alex = -1, blake = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    String label = p.choices().get(i).label();
                    if (label.startsWith(TableWords.ATTACK_ALL_AT + "Alex")) alex = i;
                    if (label.startsWith(TableWords.ATTACK_ALL_AT + "Blake")) blake = i;
                }
                long ready = game.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Grizzly Bears") && !c.isSick() && !c.isTapped()).count();
                if (!elder && alex >= 0 && blake >= 0 && ready >= 2 && !sent) { offeredBoth = true; sent = true; me.respond(p.promptId(), List.of(blake)); continue; }
                me.respond(p.promptId(), List.of(0));
                continue;
            }
            if (p.kind() != View.PromptKind.PRIORITY) { me.respond(p.promptId(), p.min() == 0 ? List.of() : List.of(0)); continue; }
            int pick = 0;
            if (elder && blocked && g.activeSeat() != seat && g.phase().equals("COMBAT_DECLARE_BLOCKERS")) {
                askedAfterBlock = true;
                for (int i = 0; i < p.choices().size(); i++) if ("Sakura-Tribe Elder".equals(p.choices().get(i).label())) pick = i;   // its ability
            } else if (g.stack().isEmpty() && g.activeSeat() == seat && g.phase().startsWith("MAIN")) {
                int land = -1, creature = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) continue;
                    for (View.Card h : mine.hand()) if (h.id() == c.objectId()) { if (h.name().equals("Forest")) land = i; else creature = i; }
                }
                pick = land >= 0 ? land : Math.max(creature, 0);
            }
            me.respond(p.promptId(), List.of(pick));
        }
        boolean ok;
        if (elder) {
            System.out.println("blocked with the Elder: " + blocked + "; asked before damage: " + askedAfterBlock + "; Elder sacrificed: " + sacrificed);
            ok = sacrificed;
        } else {
            System.out.println("a button for each opponent: " + offeredBoth + "; attackers: " + attackers + "; all at Blake: " + allAtBlake);
            ok = allAtBlake && attackers >= 2;
        }
        System.out.println(ok ? "COMBAT CHECK PASSED" : "COMBAT CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
