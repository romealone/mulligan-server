package dev.mulligan.forge;

import dev.mulligan.deckio.Deck.Entry;
import dev.mulligan.deckio.Deck.Section;
import dev.mulligan.deckio.DecklistParser;
import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer.SeatSpec;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.deck.io.DeckSerializer;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.HostedMatch;
import forge.model.FModel;
import forge.player.GamePlayerUtil;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/** Starts a table on the Forge engine: any mix of human and AI seats. */
public final class ForgeTable {
    private ForgeTable() {}

    /** Milliseconds to wait after each AI action. Read live, so it can change mid-game. */
    public static volatile int aiPauseMillis = 0;

    /** How long an instant or sorcery stays on show before anyone can respond or it resolves. */
    public static final int SPELL_SHOW_MILLIS = 1000;
    /** How long a spell or ability that targets something is held on the stack before the game goes on. */
    public static volatile int targetShowMillis = 3000;

    /**
     * Slows the game down to a pace a person can follow. After an AI opponent plays a land,
     * casts something or declares attackers or blockers, the game thread publishes the new
     * state and waits a moment before going on. An instant or sorcery cast by anyone is
     * always held on the stack for a second, so it is seen before it takes effect.
     */
    /** Whether each game writes its own log file under the data folder (off for lab games, which play thousands). */
    public static volatile boolean gameLogs = true;

    public static final class Pacer {
        private final List<ForgeSeat> seats;
        Pacer(List<ForgeSeat> seats) { this.seats = seats; }

        private boolean human(forge.game.player.PlayerView p) {
            for (ForgeSeat s : seats) if (s.isMe(p)) return true;
            return false;
        }

        private static boolean targets(forge.game.spellability.StackItemView si) {
            for (forge.game.spellability.StackItemView part = si; part != null; part = part.getSubInstance()) {
                if (part.getTargetCards() != null && !part.getTargetCards().isEmpty()) return true;
                if (part.getTargetPlayers() != null && !part.getTargetPlayers().isEmpty()) return true;
            }
            return false;
        }

        @com.google.common.eventbus.Subscribe
        public void on(forge.game.event.GameEvent event) {
            if (seats.get(0).gameFinished()) return;
            int pause = 0;
            if (event instanceof forge.game.event.GameEventSpellAbilityCast e) {
                forge.game.card.CardView host = e.sa() == null ? null : e.sa().getHostCard();
                forge.game.card.CardView.CardStateView st = host == null ? null : host.getCurrentState();
                boolean shown = e.sa() != null && e.sa().isSpell() && st != null && st.getType() != null
                        && (st.getType().isInstant() || st.getType().isSorcery());
                if (shown) pause = SPELL_SHOW_MILLIS;
                if (host != null && !human(host.getController())) pause = Math.max(pause, aiPauseMillis);
                // Anything that targets a card or a player, cast by anyone, is held for everyone to
                // see what it is pointed at, whether or not anybody can answer it.
                if (targets(e.si())) pause = Math.max(pause, targetShowMillis);
            } else if (event instanceof forge.game.event.GameEventLandPlayed e) {
                if (!human(e.player())) pause = aiPauseMillis;
            } else if (event instanceof forge.game.event.GameEventAttackersDeclared e) {
                if (!human(e.player())) pause = aiPauseMillis;
            } else if (event instanceof forge.game.event.GameEventBlockersDeclared) {
                pause = aiPauseMillis;
            } else {
                return;
            }
            if (pause <= 0) return;
            for (ForgeSeat s : seats) s.publishNow();
            try { Thread.sleep(pause); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        }
    }

    /** A running table: one link per human seat, in seat order. */
    public record Table(List<SeatLink> humanSeats, List<String> warnings) {}

    /**
     * Starts a game. The engine must have been booted with {@link ForgeBoot#boot}.
     *
     * @param format {@code Constructed} or {@code Commander}
     * @param specs  every seat in order; decks are decklist text (plain lists or Forge's own format)
     */
    /** The engine AI profile for AI seats in the next game started: Default, Hard, Hardest, Experimental, Cautious or Reckless. A table setting. */
    public static volatile String aiProfile = "Default";

    /** Whether every mulligan is free and unlimited in the next game started. A table setting; read by the patched MulliganService. */
    public static volatile boolean freeMulligans = false;

    /** Whether even the first mulligan costs a card in the next game started, whatever the format. A table setting. */
    public static volatile boolean noFreeMulligan = false;

    /** Whether players may take back their own actions in the next game started. A table setting. */
    public static volatile boolean allowUndo = true;

    public static Table start(String format, List<SeatSpec> specs) throws IOException {
        // Dandan is ordinary two-player Magic on one shared deck: seat 0's list, held by the last seat.
        final boolean dandan = "Dandan".equalsIgnoreCase(format);
        if (dandan && specs.size() != 2) throw new IOException("Dandan is for exactly two players.");
        // Horde: everyone at the table is on one side, against a deck that plays itself (see Horde).
        final boolean horde = Horde.is(format);
        if (horde && specs.size() > 3) throw new IOException("Horde is for one to three players; the Horde takes the fourth place.");
        // Survivors may bring Commander decks: if every one of them has a commander, the game is played
        // by Commander rules (40 life, command zone); otherwise as an ordinary game (20 life).
        boolean hordeCommanders = horde;
        if (horde) for (SeatSpec spec : specs) {
            boolean has = false;
            for (Entry e : DecklistParser.parse("deck", spec.deckText() == null ? "" : spec.deckText()).entries()) if (e.section() == Section.COMMANDER) has = true;
            hordeCommanders &= has;
        }
        GameType type = dandan ? GameType.Constructed : horde ? (hordeCommanders ? GameType.Commander : GameType.Constructed) : GameType.valueOf(format);
        List<String> warnings = new ArrayList<>();
        List<RegisteredPlayer> players = new ArrayList<>();
        java.util.Map<RegisteredPlayer, forge.gui.interfaces.IGuiGame> guis = new java.util.LinkedHashMap<>();
        List<ForgeSeat> seats = new ArrayList<>();
        boolean firstHuman = true;
        for (SeatSpec spec : specs) {
            Deck d = !dandan ? toForgeDeck(spec.deckName() == null ? "Deck" : spec.deckName(), spec.deckText(), warnings)
                    : spec == specs.get(specs.size() - 1) ? toForgeDeck("Shared deck", specs.get(0).deckText(), warnings)
                    : new Deck("Shared deck");
            if (dandan && spec == specs.get(specs.size() - 1) && d.getMain().countAll() != 80) warnings.add("A Dandan deck is normally 80 cards; this one has " + d.getMain().countAll() + ".");
            RegisteredPlayer rp = type == GameType.Commander ? RegisteredPlayer.forCommander(d) : new RegisteredPlayer(d);
            if (spec.ai()) {
                // The stock AI sits back for ever in this format; the reckless profile at least attacks.
                rp.setPlayer(dandan ? GamePlayerUtil.createAiPlayer(spec.name(), spec.seat(), "Reckless")
                        : GamePlayerUtil.createAiPlayer(spec.name() + " (" + d.getName() + ")", spec.seat(), aiProfile == null ? "" : aiProfile));
            } else {
                // Forge keeps one "local" human; further humans are ordinary human lobby players.
                forge.LobbyPlayer lp = firstHuman ? GamePlayerUtil.getGuiPlayer() : new forge.player.LobbyPlayerHuman(spec.name());
                lp.setName(spec.name());
                firstHuman = false;
                rp.setPlayer(lp);
                ForgeSeat seat = new ForgeSeat();
                seats.add(seat);
                guis.put(rp, seat);
            }
            if (horde) rp.setTeamNumber(0);
            players.add(rp);
        }
        if (seats.isEmpty()) throw new IOException("A table needs at least one human player.");
        final HordeDecks.List hordeList = horde ? Horde.deckFor(format) : null;
        if (horde) {
            Deck d = toForgeDeck(Horde.NAME, Horde.library(hordeList, specs.size(), new java.util.Random()), warnings);
            RegisteredPlayer rp = new RegisteredPlayer(d);
            rp.setPlayer(GamePlayerUtil.createAiPlayer(Horde.NAME + " (" + hordeList.name() + ")", specs.size(), "Reckless"));
            rp.setStartingHand(0);                 // the Horde has no hand
            rp.setTeamNumber(1);
            players.add(rp);
        }
        // The engine's undo records the whole game every time a human may act, and starts over whenever a
        // different human acts. With several humans that costs seconds per step, and undo across players
        // makes no sense anyway, so it is kept for solo play only.
        FModel.getPreferences().setPref(forge.localinstance.properties.ForgePreferences.FPref.UI_UNDO_MODE,
                allowUndo ? forge.localinstance.properties.ForgeConstants.UNDO_MODE_FREE : forge.localinstance.properties.ForgeConstants.UNDO_MODE_OFF);
        forge.StaticData.instance().setMulliganRule(forge.MulliganDefs.MulliganRule.London);
        HostedMatch match = new HostedMatch();
        ViewMapper.sharedDeck = dandan;
        if (dandan) seats.get(0).beforeStart = () -> SharedDeck.install(match.getGame());
        if (horde) seats.get(0).beforeStart = () -> Horde.install(match.getGame(), hordeList);
        match.startMatch(type, EnumSet.of(type), players, guis);
        if (match.getGame() != null) {
            List<String> header = new ArrayList<>();
            header.add("Format: " + format + "; undo " + (allowUndo ? "allowed" : "off") + "; mulligans "
                    + (freeMulligans ? "all free" : noFreeMulligan ? "none free" : "standard") + "; AI style " + aiProfile);
            for (SeatSpec sp : specs) header.add("Seat " + (sp.seat() + 1) + ": " + sp.name() + (sp.ai() ? " (AI)" : " (human)") + ", deck \"" + sp.deckName() + "\"");
            GameLogFile.open(ForgeBoot.dataDir, gameLogs, match.getGame(), header);
            match.getGame().subscribeToEvents(new Pacer(seats));
            match.getGame().subscribeToEvents(new RevealWords.Watcher(match.getGame()));
            // Tables with AI seats get the tighter limit: Forge's AI slows down sharply on wide
            // boards (docs/M0-FINDINGS.md).
            boolean anyAi = seats.size() < specs.size();
            TokenGate gate = TokenGate.install(match.getGame(), anyAi ? dev.mulligan.engineapi.ObjectBudget.HANDHELD : dev.mulligan.engineapi.ObjectBudget.DESKTOP);
            for (ForgeSeat seat : seats) seat.setGate(gate);
            // When the last human has left, the game is ended: otherwise the AI players would play it
            // out unseen, using the processor and the game log, behind whatever is started next.
            final GameLogFile log = GameLogFile.current();
            for (ForgeSeat seat : seats) seat.onGone = () -> {
                for (ForgeSeat s : seats) if (!s.gone()) return;
                if (log != null) log.note("Every player has left. The game is ended.");
                for (ForgeSeat s : seats) s.endAbandoned();
            };
            if (System.getenv("MULLIGAN_TEST_TOKENS") != null) TokenLimitCheck.injectOnTurnTwo(match.getGame());   // screenshots only
        }
        return new Table(new ArrayList<SeatLink>(seats), warnings);
    }

    /** Reads a deck file into the text the engine is given. */
    public static String readDeck(Path file) throws IOException {
        return Files.readString(file);
    }

    static Deck toForgeDeck(String name, String text, List<String> warnings) throws IOException {
        if (text == null || text.isBlank()) throw new IOException("The deck \"" + name + "\" is empty.");
        dev.mulligan.deckio.Deck parsed = DecklistParser.parse(name, text);
        warnings.addAll(parsed.warnings());
        Deck d = new Deck(parsed.name());
        for (Entry e : parsed.entries()) {
            if (e.section() == Section.MAYBEBOARD) continue;
            if (FModel.getMagicDb().getCommonCards().getCard(e.cardName()) == null) {
                warnings.add(parsed.name() + ": the engine does not know \"" + e.cardName() + "\"; left out");
                continue;
            }
            switch (e.section()) {
                case COMMANDER -> d.getOrCreate(DeckSection.Commander).add(e.cardName(), e.quantity());
                case SIDEBOARD, COMPANION -> d.getOrCreate(DeckSection.Sideboard).add(e.cardName(), e.quantity());
                default -> d.getMain().add(e.cardName(), e.quantity());
            }
        }
        if (d.getMain().isEmpty()) throw new IOException("None of the cards in \"" + parsed.name() + "\" are known to the engine.");
        return d;
    }
}
