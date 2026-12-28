package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.List;

/**
 * Checks the words used when an opponent searches their library, on the real engine.
 *
 * <pre>RevealCheck shown &lt;forgeDir&gt; &lt;dataDir&gt; &lt;lands deck&gt; &lt;Cultivate deck&gt;</pre>
 * The opponent casts Cultivate and shows what they found: the list this player is given must be
 * headed "... used Cultivate and searched their library for ...", and the log must say the same.
 *
 * <pre>RevealCheck hidden &lt;forgeDir&gt; &lt;dataDir&gt; &lt;lands deck&gt; &lt;Demonic Tutor deck&gt;</pre>
 * The opponent casts Demonic Tutor and shows nothing: the log must still say
 * "... used Demonic Tutor and searched their library."
 */
public final class RevealCheck {
    public static void main(String[] args) throws Exception {
        boolean shown = args[0].equals("shown");
        String card = shown ? "Cultivate" : "Demonic Tutor";
        ForgeBoot.boot(Path.of(args[1]), Path.of(args[2]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        ForgeTable.Table table = ForgeTable.start("Constructed", List.of(
                new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[3]))),
                new SeatSpec(1, true, "Alex", "theirs", ForgeTable.readDeck(Path.of(args[4])))));
        SeatLink me = table.humanSeats().get(0);
        long answered = -1;
        String heading = null, logLine = null, oldWords = null;
        long deadline = System.currentTimeMillis() + 200_000;
        while (System.currentTimeMillis() < deadline && (logLine == null || (shown && heading == null))) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) break;
            if (u.log() != null) for (Object l : u.log()) {
                String text = String.valueOf(l);
                if (text.contains("used " + card + " and searched their library")) logLine = text;
            }
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            if (p.kind() == View.PromptKind.SHOW) {
                if (p.text().contains("used " + card)) heading = p.text();
                if (p.text().toLowerCase().contains("looking at cards")) oldWords = p.text();
            }
            me.respond(p.promptId(), p.min() == 0 ? List.of() : List.of(0));
        }
        System.out.println("list headed: " + heading);
        System.out.println("log says:    " + logLine);
        if (oldWords != null) System.out.println("old wording still seen: " + oldWords);
        boolean ok = logLine != null && oldWords == null
                && (shown ? heading != null && heading.contains("Alex") && heading.contains("searched their library for") && !logLine.endsWith("library.")
                          : logLine.contains("searched their library."));
        System.out.println(ok ? "REVEAL CHECK PASSED" : "REVEAL CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
