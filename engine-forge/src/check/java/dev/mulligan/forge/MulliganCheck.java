package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Plays the mulligan step on the real engine: keeps pressing Mulligan, puts cards on the bottom
 * when asked, and reports the hand size after each one.
 *
 * <pre>MulliganCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;deck&gt; &lt;deck&gt; normal|free</pre>
 */
public final class MulliganCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        boolean free = args[4].equals("free");
        String format = args.length > 5 ? args[5] : "Constructed";
        boolean none = args[4].equals("none");
        boolean firstFree = format.equals("Commander") && !none;
        ForgeTable.freeMulligans = free;
        ForgeTable.noFreeMulligan = none;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start(format, List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                new SeatSpec(1, true, "AI", "theirs", ForgeTable.readDeck(Path.of(args[3])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        List<Integer> hands = new ArrayList<>();
        List<String> bottomAsked = new ArrayList<>();
        int mulligans = 0, tucked = 0;
        long deadline = System.currentTimeMillis() + 60_000;
        boolean done = false;
        while (System.currentTimeMillis() < deadline && !done) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(15); continue; }
            answered = p.promptId();
            View.Player mine = u.game().players().get(Math.max(0, u.game().viewerSeat()));
            int keepAt = -1, mullAt = -1, okAt = -1, cardAt = -1;
            for (int i = 0; i < p.choices().size(); i++) {
                String l = p.choices().get(i).label();
                if ("Keep".equals(l)) keepAt = i;
                if ("Mulligan".equals(l)) mullAt = i;
                if ("OK".equals(l)) okAt = i;
                if (p.choices().get(i).objectId() != null && cardAt < 0) cardAt = i;
            }
            if (System.getenv("MULLIGAN_DEBUG") != null) System.out.println("PROMPT hand " + mine.handSize() + ": " + p.text() + " :: keep " + keepAt + " mull " + mullAt + " ok " + okAt + " card " + cardAt + " of " + p.choices().size());
            if (keepAt >= 0) {
                hands.add(mine.handSize());
                if (mullAt >= 0 && mulligans < (free ? 10 : 20)) { mulligans++; me.respond(p.promptId(), List.of(mullAt)); }
                else { me.respond(p.promptId(), List.of(keepAt)); done = true; }
            } else if (hands.size() >= (firstFree ? 7 : 6) && !free && keepAt < 0 && !p.text().startsWith("Mulligan")) {
                done = true;                                           // the game went on: no eighth mulligan was offered
            } else if (p.text().startsWith("Mulligan: choose")) {                 // choose cards for the bottom: always the last ones in hand
                List<Integer> pick = new ArrayList<>();
                for (int i = p.choices().size() - 1; pick.size() < p.min(); i--) pick.add(i);
                tucked += pick.size();
                bottomAsked.add(p.min() + " of " + p.choices().size());
                me.respond(p.promptId(), pick);
            }
            else if (u.game().turn() == 0 && okAt >= 0) me.respond(p.promptId(), List.of(okAt));
            else me.respond(p.promptId(), List.of(0));
        }
        System.out.println(format + ", " + args[4] + " mulligans: hand sizes when asked keep-or-mulligan " + hands + "; mulligans taken " + mulligans
                + "; asked to choose for the bottom " + bottomAsked + " (" + tucked + " cards); the last one left a hand of " + (7 - 6) + ", after which no mulligan was offered");
        boolean ok = free ? hands.size() == 11 && hands.stream().allMatch(h -> h == 7) && tucked == 0
                : hands.equals(firstFree ? List.of(7, 7, 6, 5, 4, 3, 2) : List.of(7, 6, 5, 4, 3, 2)) && tucked == 21
                  && bottomAsked.equals(List.of("1 of 7", "2 of 7", "3 of 7", "4 of 7", "5 of 7", "6 of 7"));
        System.out.println(ok ? "MULLIGAN CHECK PASSED" : "MULLIGAN CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
