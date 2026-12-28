package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks that a game left during the mulligan question does not stop the next game from starting.
 *
 * <pre>QuitRestartCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;my deck&gt; &lt;AI deck&gt; [AI deck] [AI deck]</pre>
 * Game one (standard mulligans): take two mulligans, then leave while "choose a card for the
 * bottom" is open, the way the Quit button does. Games two and three (every mulligan free, as
 * the owner then switched on): the keep-or-mulligan question must arrive with a hand in view.
 */
public final class QuitRestartCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        // The AI's pace is left as the app has it: a left game that keeps running at that pace is part of what is checked.
        int before = 2;
        String[] ai = { args[3], args.length > 4 ? args[4] : args[3], args.length > 5 ? args[5] : args[3] };
        List<String> notes = new ArrayList<>();
        boolean ok = true;
        GameLogFile first = null;
        for (int game = 1; game <= 3; game++) {
            ForgeTable.freeMulligans = game > 1;
            ForgeTable.Table table = ForgeTable.start("Commander", List.of(
                    new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))),
                    new SeatSpec(1, true, "AI 1", "a", ForgeTable.readDeck(Path.of(ai[0]))),
                    new SeatSpec(2, true, "AI 2", "b", ForgeTable.readDeck(Path.of(ai[1]))),
                    new SeatSpec(3, true, "AI 3", "c", ForgeTable.readDeck(Path.of(ai[2])))));
            SeatLink me = table.humanSeats().get(0);
            long answered = -1;
            int mulligans = 0, hand = -1;
            boolean asked = false;
            long deadline = System.currentTimeMillis() + 40_000;
            while (System.currentTimeMillis() < deadline && !asked) {
                SeatLink.TableUpdate u = me.latest();
                View.Prompt p = u.prompt();
                if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(10); continue; }
                answered = p.promptId();
                int keepAt = -1, mullAt = -1;
                List<Integer> cards = new ArrayList<>();
                for (int i = 0; i < p.choices().size(); i++) {
                    String l = p.choices().get(i).label();
                    if ("Keep".equals(l)) keepAt = i;
                    if ("Mulligan".equals(l)) mullAt = i;
                    if (p.choices().get(i).objectId() != null) cards.add(i);
                }
                if (keepAt >= 0 && mullAt >= 0 && game == 1 && mulligans < before) { mulligans++; me.respond(p.promptId(), List.of(mullAt)); }
                else if (keepAt >= 0 && game > 1) { asked = true; hand = u.game().players().get(Math.max(0, u.game().viewerSeat())).handSize(); }
                else if (p.text().startsWith("Mulligan: choose") && game == 1) { asked = true; hand = u.game().players().get(Math.max(0, u.game().viewerSeat())).handSize(); }   // leave here, as the owner did
                else if (p.text().startsWith("Mulligan: choose")) me.respond(p.promptId(), cards.subList(0, Math.max(1, Math.min(cards.size(), p.min()))));
                else me.respond(p.promptId(), p.min() > 0 ? List.of(0) : List.of());
            }
            notes.add("game " + game + ": keep question " + (asked ? "arrived" : "NEVER ARRIVED") + ", hand " + hand);
            if (!asked || hand <= 0) ok = false;
            me.leaveGame();                      // what the Quit button does, with the question still open
            Thread.sleep(1500);
            if (game == 1) first = GameLogFile.current();
        }
        // The game that was left must have stopped: nothing may be added to its log afterwards.
        long sizeThen = first == null ? -1 : java.nio.file.Files.size(first.file());
        Thread.sleep(4000);
        long sizeNow = first == null ? -1 : java.nio.file.Files.size(first.file());
        boolean stopped = first != null && sizeThen == sizeNow;
        notes.add("the game that was left " + (stopped ? "has stopped" : "IS STILL RUNNING (its log grew from " + sizeThen + " to " + sizeNow + " bytes)"));
        if (!stopped) ok = false;
        for (String n : notes) System.out.println("  " + n);
        System.out.println(ok ? "QUIT RESTART CHECK PASSED" : "QUIT RESTART CHECK FAILED");
        if (!ok) for (var e : Thread.getAllStackTraces().entrySet()) {
            String name = e.getKey().getName();
            if (name.contains("Reference") || name.contains("Signal") || name.contains("Finalizer") || name.contains("Common-Cleaner") || name.equals("main")) continue;
            System.out.println("-- " + name + " " + e.getKey().getState());
            int n = 0; for (StackTraceElement s : e.getValue()) { if (n++ < 14) System.out.println("     " + s); }
        }
        System.exit(ok ? 0 : 1);
    }
}
