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
 * Checks the Horde format on the real engine.
 *
 * <pre>HordeCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;survivor deck&gt; [format, default "Horde"] [ally deck]</pre>
 * One survivor who only passes, against the Horde. Expected: the Horde starts with the right number
 * of cards and no hand; it does nothing for three turns; from its fourth turn it turns cards over
 * and puts them into play without paying; its creatures have haste and attack; it never draws; its life total
 * never moves. Then the check deals 7 damage to the Horde itself and expects 7 cards to leave the
 * top of its library; then empties the Horde and expects the survivor to win.
 */
public final class HordeCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = false;
        ForgeTable.aiPauseMillis = 0;
        ForgeTable.targetShowMillis = 0;
        String format = args.length > 3 ? args[3] : "Horde";
        // A fifth argument seats a computer ally beside the survivor, with that deck.
        final int survivors = args.length > 4 ? 2 : 1;
        List<SeatSpec> specs = new java.util.ArrayList<>();
        specs.add(new SeatSpec(0, false, "You", "mine", ForgeTable.readDeck(Path.of(args[2]))));
        if (survivors == 2) specs.add(new SeatSpec(1, true, "Ally", "ally", ForgeTable.readDeck(Path.of(args[4]))));
        ForgeTable.Table table = ForgeTable.start(format, specs);
        SeatLink me = table.humanSeats().get(0);
        Game game = GameLogFile.current().game();
        Player horde = game.getPlayers().get(game.getPlayers().size() - 1);
        int startLibrary = -1, startLife = -1, maxHand = 0, firstWaveTurn = -1, hordeTurns = 0, lastTurnSeen = -1, biggestBoard = 0;
        boolean attacked = false, hasty = false, lifeMoved = false, hurtOk = false, hurtTried = false, won = false, emptied = false;
        long answered = -1;
        long deadline = System.currentTimeMillis() + 240_000;
        while (System.currentTimeMillis() < deadline) {
            SeatLink.TableUpdate u = me.latest();
            View.Prompt p = u.prompt();
            if (u.finished()) { won = !horde.getOutcome().hasWon() && horde.hasLost(); break; }
            if (hordeTurns == 0) { startLibrary = Math.max(startLibrary, horde.getCardsIn(ZoneType.Library).size()); if (startLibrary > 0) startLife = horde.getLife(); }
            maxHand = Math.max(maxHand, horde.getCardsIn(ZoneType.Hand).size());
            if (startLife >= 0 && horde.getLife() != startLife) lifeMoved = true;
            int turn = game.getPhaseHandler().getTurn();
            if (game.getPhaseHandler().getPlayerTurn() == horde && turn != lastTurnSeen) { lastTurnSeen = turn; hordeTurns++; }
            int board = horde.getCreaturesInPlay().size();
            biggestBoard = Math.max(biggestBoard, board);
            if (firstWaveTurn < 0 && startLibrary > 0 && hordeTurns > 0 && horde.getCardsIn(ZoneType.Library).size() < startLibrary) firstWaveTurn = hordeTurns;   // the first cards to leave its library
            for (Card c : horde.getCreaturesInPlay()) { if (c.hasKeyword(forge.game.keyword.Keyword.HASTE)) hasty = true; if (game.getCombat() != null && game.getCombat().isAttacking(c)) attacked = true; }
            if (p == null || p.promptId() == answered || u.game() == null) { Thread.sleep(5); continue; }
            answered = p.promptId();
            // Once the Horde has shown its turn works, hurt it, then empty it: both from the game's own thread.
            if (attacked && !hurtTried && p.kind() == View.PromptKind.PRIORITY && u.game().stack().isEmpty()) {
                hurtTried = true;
                final int before = horde.getCardsIn(ZoneType.Library).size();
                final Card source = game.getPlayers().get(0).getCardsIn(ZoneType.Library).isEmpty() ? null : game.getPlayers().get(0).getCardsIn(ZoneType.Library).get(0);
                game.getAction().invoke(() -> {
                    horde.addDamageAfterPrevention(7, source, null, false, new forge.game.GameEntityCounterTable());
                });
                Thread.sleep(600);
                int after = horde.getCardsIn(ZoneType.Library).size();
                hurtOk = before - after == Math.min(7, before);
                System.out.println("7 damage to the Horde: library " + before + " -> " + after);
            } else if (hurtTried && !emptied && p.kind() == View.PromptKind.PRIORITY && u.game().stack().isEmpty()) {
                emptied = true;
                game.getAction().invoke(() -> {
                    for (Card c : new java.util.ArrayList<>(horde.getCardsIn(ZoneType.Library))) game.getAction().exile(c, null, null);
                    for (Card c : new java.util.ArrayList<>(horde.getCreaturesInPlay())) game.getAction().exile(c, null, null);
                });
                Thread.sleep(300);
            }
            me.respond(p.promptId(), p.kind() == View.PromptKind.PRIORITY || p.min() > 0 ? List.of(0) : List.of());
        }
        System.out.println("Horde library at the start: " + startLibrary + " (expected " + Horde.size(survivors) + "); largest hand: " + maxHand
                + "; first cards turned over on its turn number " + firstWaveTurn + " (expected 4); most creatures at once: " + biggestBoard);
        System.out.println("haste: " + hasty + "; attacked: " + attacked + "; life total moved: " + lifeMoved + "; 7 damage milled 7: " + hurtOk + "; survivor won when it was emptied: " + won);
        // Allies are one team: nobody on the survivors' side may ever be attacked by the other.
        // Which of its own turns the Horde first acted on, read from the game's log (an ally may have
        // milled it before that by attacking, so its library size does not say).
        firstWaveTurn = -1;
        int headed = 0;
        for (String line : java.nio.file.Files.readAllLines(GameLogFile.current().file())) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("=== Turn (\\d+) for The Horde").matcher(line);
            if (m.find()) headed = Integer.parseInt(m.group(1));
            if (firstWaveTurn < 0 && line.contains("triggered The Horde")) firstWaveTurn = headed;
        }
        boolean friendlyFire = false;
        for (String line : java.nio.file.Files.readAllLines(GameLogFile.current().file())) if (line.contains("combat") && line.contains("Ally") && line.contains("to attack You")) friendlyFire = true;
        if (survivors == 2) System.out.println("the ally attacked its own side: " + friendlyFire);
        boolean ok = !friendlyFire && startLibrary == Horde.size(survivors) && maxHand == 0 && firstWaveTurn == 4 && hasty && attacked && !lifeMoved && hurtOk && won;
        System.out.println(ok ? "HORDE CHECK PASSED" : "HORDE CHECK FAILED");
        System.exit(ok ? 0 : 1);
    }
}
