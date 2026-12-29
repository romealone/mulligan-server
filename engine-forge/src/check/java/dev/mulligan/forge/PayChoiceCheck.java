package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks paying for a spell by clicking a land that asks which colour of mana to make.
 *
 * <pre>PayChoiceCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Exotic Orchard and Mind Stone deck&gt; &lt;deck of four basic land types&gt;</pre>
 * Exotic Orchard makes "one mana of any colour a land an opponent controls could produce". Once the
 * opponent has three kinds of basic land out, paying {2} for Mind Stone by clicking an Orchard makes
 * the engine ask which of three colours on its own thread, while the payment question is already up again.
 * A player was left at "Waiting..." there (owner report, Azorius Signet). Expected: after the colour
 * is answered the payment question comes back, the second Orchard pays the rest, and Mind Stone
 * reaches the battlefield.
 */
public final class PayChoiceCheck {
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
        Player you = game.getPlayers().get(0), alex = game.getPlayers().get(1);
        long answered = -1, lastPrompt = System.currentTimeMillis();
        int colourAsked = 0, payAsked = 0;
        boolean casting = false, cast = false, stuck = false;
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && !cast) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            cast = you.getCardsIn(ZoneType.Battlefield).stream().anyMatch(c -> c.getName().equals("Mind Stone"));
            if (cast) break;
            if (casting && System.currentTimeMillis() - lastPrompt > 12_000) { stuck = true; break; }      // nothing to click: the freeze
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            lastPrompt = System.currentTimeMillis();
            View.Game g = u.game();
            long orchards = you.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Exotic Orchard") && !c.isTapped()).count();
            // Three or more colours on the other side: with only two the engine asks with two buttons, a different and unaffected path.
            boolean both = alex.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.isBasicLand()).map(Card::getName).distinct().count() >= 3;
            if (p.kind() == View.PromptKind.PRIORITY && g.stack().isEmpty() && g.activeSeat() == 0 && g.phase().startsWith("MAIN") && !casting) {
                int land = -1, stone = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    View.Choice c = p.choices().get(i);
                    if (c.objectId() == null) continue;
                    for (View.Card h : g.players().get(0).hand()) if (h.id() == c.objectId()) { if (h.name().equals("Exotic Orchard")) land = i; else if (h.name().equals("Mind Stone")) stone = i; }
                }
                int pick = 0;
                if (land >= 0) pick = land;
                else if (orchards >= 2 && both && stone >= 0) { pick = stone; casting = true; }
                me.respond(p.promptId(), List.of(pick));
                continue;
            }
            if (casting && p.kind() == View.PromptKind.CHOOSE_OPTION) { colourAsked++; me.respond(p.promptId(), List.of(0)); continue; }
            if (casting && p.kind() == View.PromptKind.CHOOSE_CARDS) {
                payAsked++;
                int orchard = -1;
                for (int i = 0; i < p.choices().size(); i++) if (p.choices().get(i).objectId() != null && "Exotic Orchard".equals(p.choices().get(i).label())) orchard = i;
                if (orchard >= 0) { me.respond(p.promptId(), List.of(orchard)); continue; }
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(0) : List.of());
        }
        System.out.println("started casting: " + casting + "; asked which colour " + colourAsked + " time(s); payment question put " + payAsked + " time(s); left with nothing to click: " + stuck + "; Mind Stone on the battlefield: " + cast);
        boolean ok = casting && colourAsked >= 1 && cast && !stuck;
        System.out.println(ok ? "PAY CHOICE CHECK PASSED" : "PAY CHOICE CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
