package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * A player may look at their own face-down permanents; nobody else may.
 *
 * <pre>FaceDownCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;Soul Summons deck&gt; &lt;lands deck&gt;</pre>
 * Two players. The first casts Soul Summons (manifest the top card of your library). The picture
 * of the table that player is given must say what the face-down card really is, with that card's
 * details to show; the picture the other player is given must say nothing about it.
 * Also checks the words of the question asked when an attacker's damage is shared out.
 */
public final class FaceDownCheck {
    public static void main(String[] args) throws Exception {
        String q = ForgeSeat.damageQuestion("Ixidron", 6, 6, 2, "the face-down 2/2 creature", 2);
        String q2 = ForgeSeat.damageQuestion("Ixidron", 4, 6, 2, "Grizzly Bears (2/2)", 2);
        boolean words = q.equals("Ixidron is blocked by 2 creatures and has 6 damage to share out between them. How much goes to the face-down 2/2 creature? 2 is enough to destroy it.")
                && q2.equals("Ixidron has 4 of its 6 damage still to hand out. How much goes to Grizzly Bears (2/2)? 2 is enough to destroy it.");
        System.out.println(q);
        System.out.println(q2);

        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, false, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0), other = table.humanSeats().get(1);
        long answered = -1, otherAnswered = -1;
        String mineSays = null, detailsName = null;
        boolean otherSawIt = false, otherTold = false;
        long deadline = System.currentTimeMillis() + 150_000;
        while (System.currentTimeMillis() < deadline && !(mineSays != null && otherSawIt)) {
            SeatLink.TableUpdate o = other.latest();
            if (o.game() != null) {
                for (View.PermanentGroup g : o.game().players().get(0).battlefield()) {
                    if (g.cardKey() != null) continue;
                    otherSawIt = true;
                    for (String key : g.counters().keySet()) if (key.startsWith(View.INFO)) otherTold = true;
                }
                View.Prompt op = o.prompt();
                if (op != null && op.promptId() != otherAnswered) { otherAnswered = op.promptId(); other.respond(op.promptId(), List.of(0)); }
            }
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (u.game() != null) {
                for (View.PermanentGroup g : u.game().players().get(0).battlefield()) {
                    if (g.cardKey() != null) continue;
                    for (String key : g.counters().keySet()) if (key.startsWith(View.PEEK)) {
                        mineSays = key.substring(View.PEEK.length());
                        View.CardInfo ci = me.card(mineSays);
                        detailsName = ci == null ? null : ci.name();
                    }
                }
            }
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            View.Player mine = u.game().players().get(0);
            int pick = 0;
            if (p.kind() == View.PromptKind.PRIORITY && u.game().stack().isEmpty() && u.game().activeSeat() == 0) {
                int land = -1, spell = -1;
                for (int i = 0; i < p.choices().size(); i++) {
                    Long id = p.choices().get(i).objectId();
                    if (id == null) continue;
                    for (View.Card h : mine.hand()) if (h.id() == id) {
                        if (h.name().equals("Plains")) land = i;
                        if (h.name().equals("Soul Summons")) spell = i;
                    }
                }
                pick = land >= 0 ? land : spell >= 0 ? spell : 0;
            }
            me.respond(p.promptId(), List.of(pick));
        }
        System.out.println("The player's own picture says the face-down card is: " + mineSays + " (details found for: " + detailsName + ")");
        System.out.println("The other player saw a face-down card: " + otherSawIt + "; was told anything about it: " + otherTold);
        boolean ok = words && mineSays != null && (mineSays.equals("Plains") || mineSays.equals("Soul Summons")) && mineSays.equals(detailsName) && otherSawIt && !otherTold;
        System.out.println(ok ? "FACE DOWN CHECK PASSED" : "FACE DOWN CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
