package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.protocol.View;
import dev.mulligan.protocol.View.Choice;
import dev.mulligan.protocol.View.PromptKind;
import forge.LobbyPlayer;
import forge.deck.CardPool;
import forge.game.GameEntityView;
import forge.game.GameView;
import forge.game.card.CardView;
import forge.game.phase.PhaseType;
import forge.game.player.DelayedReveal;
import forge.game.player.IHasIcon;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbilityView;
import forge.game.spellability.StackItemView;
import forge.gamemodes.match.AbstractGuiGame;
import forge.gamemodes.match.Selection;
import forge.player.PlayerZoneUpdate;
import forge.interfaces.IGameController;
import forge.item.PaperCard;
import forge.localinstance.skin.FSkinProp;
import forge.trackable.TrackableCollection;
import forge.trackable.TrackableObject;
import forge.util.FSerializableFunction;
import forge.util.ITriggerEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One human seat. To Forge this is the player's "game GUI"; to the rest of Mulligan it is a
 * {@link SeatLink} that publishes protocol views and prompts and accepts answers.
 *
 * <p>Every question Forge asks becomes a {@link View.Prompt}: some text plus a list of
 * choices, of which the player picks between min and max. Nothing Forge-specific leaves
 * this class.
 */
final class ForgeSeat extends AbstractGuiGame implements SeatLink {
    private final ViewMapper mapper = new ViewMapper();
    private final AtomicLong promptIds = new AtomicLong();
    private final AtomicLong revisions = new AtomicLong();

    private volatile TableUpdate latest = new TableUpdate(0, null, null, List.of(), false, null, List.of());
    private volatile CompletableFuture<List<Integer>> pending;
    private volatile boolean finished;
    private volatile long lastRefresh;
    private volatile List<String> names = List.of();

    private volatile PlayerView promptOwner;
    private volatile PlayerView me;
    private volatile String message = "";
    private volatile String label1 = "OK", label2 = "Cancel";
    private static final String PROMPT_LOG = System.getenv("MULLIGAN_PROMPT_LOG");   // review aid: every question asked, appended to this file
    private volatile boolean enable1, enable2;

    // ---- SeatLink ---------------------------------------------------------------------------

    @Override public TableUpdate latest() { return latest; }

    @Override public View.CardInfo card(String cardKey) { return mapper.card(cardKey); }

    @Override public boolean respond(long promptId, List<Integer> chosen) {
        TableUpdate u = latest;
        CompletableFuture<List<Integer>> f = pending;
        View.Prompt p = u.prompt();
        if (p == null || f == null || p.promptId() != promptId || chosen == null) return false;
        if (chosen.size() < p.min() || chosen.size() > p.max()) return false;
        if (p.kind() == PromptKind.CHOOSE_NUMBER && p.choices().isEmpty()) {
            // A typed number: the answer is the number itself. Nothing below zero, ever.
            for (Integer i : chosen) if (i == null || i < 0) return false;
            return f.complete(List.copyOf(chosen));
        }
        Set<Integer> seen = new HashSet<>();
        for (Integer i : chosen) if (i == null || i < 0 || i >= p.choices().size() || !seen.add(i)) return false;
        return f.complete(List.copyOf(chosen));
    }

    // ---- passing ahead, and stops ----------------------------------------------------------------

    private volatile View.AutoPass yield = View.AutoPass.OFF;
    private volatile int yieldTurn = -1;                    // the turn in which it was asked for
    private volatile Set<String> stops;                     // "seat:STEP"; null until the player says, then defaults apply

    @Override public void setAutoPass(View.AutoPass mode) {
        GameView gv = getGameView();
        yieldTurn = gv == null ? -1 : gv.getTurn();
        yield = mode == null ? View.AutoPass.OFF : mode;
        if (yield != View.AutoPass.OFF) {
            // If the table is waiting for this player to pass right now, pass.
            View.Prompt p = latest.prompt();
            CompletableFuture<List<Integer>> f = pending;
            if (p != null && p.kind() == PromptKind.PRIORITY && f != null && !p.choices().isEmpty()) f.complete(List.of(0));
        } else {
            publishNow();
        }
    }

    @Override public void setStops(List<String> wanted) {
        stops = wanted == null ? null : new HashSet<>(wanted);
    }

    /** What the player has asked to be passed for them, right now. Runs out by itself when its turn comes. */
    private View.AutoPass yieldNow(GameView gv) {
        View.AutoPass mode = yield;
        if (mode == View.AutoPass.OFF || gv == null) return View.AutoPass.OFF;
        boolean on;
        switch (mode) {
            case UNTIL_END_OF_TURN: on = gv.getTurn() == yieldTurn; break;
            case UNTIL_MY_NEXT_TURN: {
                PlayerView turn = gv.getPlayerTurn();
                boolean mine = turn != null && me != null && turn.getId() == me.getId();
                on = !(mine && gv.getTurn() != yieldTurn);
                break;
            }
            default: on = false;
        }
        if (!on) yield = View.AutoPass.OFF;
        return on ? mode : View.AutoPass.OFF;
    }

    private boolean stopHere(GameView gv, PlayerView self) {
        if (gv == null || gv.getPhase() == null || gv.getPlayerTurn() == null) return true;
        int turnSeat = ViewMapper.seatOf(gv, gv.getPlayerTurn());
        Set<String> mine = stops;
        if (mine == null) mine = new HashSet<>(dev.mulligan.protocol.Stops.defaults(ViewMapper.seatOf(gv, self), gv.getPlayers().size()));
        if (mine.contains(dev.mulligan.protocol.Stops.key(turnSeat, gv.getPhase().name()))) return true;
        // Having blocked, a player always gets to act before damage (sacrifice the blocker, pump it,
        // and so on), whether or not they keep a stop in that step.
        return gv.getPhase() == forge.game.phase.PhaseType.COMBAT_DECLARE_BLOCKERS && blocking(gv, self);
    }

    /** True if this player has a creature blocking right now. */
    private static boolean blocking(GameView gv, PlayerView self) {
        if (gv.getCombat() == null || self == null) return false;
        for (CardView attacker : gv.getCombat().getAttackers()) {
            Iterable<CardView> blockers = gv.getCombat().getBlockers(attacker);
            if (blockers == null) continue;
            for (CardView b : blockers) if (b.getController() != null && b.getController().getId() == self.getId()) return true;
        }
        return false;
    }

    private static int attackingCount(GameView gv, PlayerView mine) {
        int n = 0;
        if (gv != null && gv.getCombat() != null && mine != null) {
            for (CardView a : gv.getCombat().getAttackers()) if (a.getController() != null && a.getController().getId() == mine.getId()) n++;
        }
        return n;
    }

    /**
     * Untaps a permanent that was tapped for mana and removes that mana from the pool, if it is
     * still there. Done on the engine's own thread, then the priority prompt is put up afresh.
     */
    private void takeBackMana(forge.player.PlayerControllerHuman human, forge.game.card.Card card) {
        final forge.game.Game game = human.getGame();
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        game.getAction().invoke(() -> {
            try {
                for (forge.game.spellability.SpellAbility sa : com.google.common.collect.Lists.newArrayList(game.getStack().filterUndoStackByHost(card))) {
                    if (sa.isManaAbility() && sa.undo()) game.getStack().clearUndoStack(sa);
                }
            } catch (RuntimeException e) {
                reportViewProblem(e);
            } finally {
                done.countDown();
            }
        });
        try { done.await(3, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (human.getInputQueue().getInput() instanceof forge.gamemodes.match.input.InputPassPriority prompt) prompt.restartPrompt();
    }

    /** The words for "you have priority", from where the game stands. */
    private TableWords.Move priorityWords(GameView gv, PlayerView self) {
        if (gv == null) return new TableWords.Move("Your move. Play a highlighted card, or pass.", "Pass");
        PlayerView turn = gv.getPlayerTurn();
        boolean myTurn = turn != null && self != null && turn.getId() == self.getId();
        forge.game.spellability.StackItemView top = gv.peekStack();
        String card = null, owner = null;
        boolean topMine = false;
        if (top != null) {
            card = top.getSourceCard() != null && top.getSourceCard().getCurrentState() != null ? top.getSourceCard().getCurrentState().getName() : "spell";
            if (card == null || card.isBlank()) card = "spell";
            PlayerView by = top.getActivatingPlayer();
            topMine = by != null && self != null && by.getId() == self.getId();
            owner = by == null ? null : by.getName();
        }
        return TableWords.priority(gv.getPhase() == null ? null : gv.getPhase().name(), myTurn, turn == null ? null : turn.getName(), card, topMine, owner);
    }

    /** Set once this player has conceded: from then on they are never asked anything. */
    private volatile boolean conceded;
    /** Set once this player has left the table for good (Quit, or the host closed it). */
    private volatile boolean gone;
    /** Run when this player leaves for good. The table uses it to end a game nobody is at. */
    volatile Runnable onGone;

    boolean gone() { return gone; }

    @Override public void leaveGame() {
        gone = true;
        concedeGame();
        Runnable r = onGone;
        if (r != null) ForgeBoot.ui().execute(r);
    }

    /** Ends a game every human has left, so its AI players do not play on unseen. Runs on the interface thread. */
    void endAbandoned() {
        try {
            if (getGameController() instanceof forge.player.PlayerControllerHuman human) {
                forge.game.Game game = human.getGame();
                if (game != null && !game.isGameOver()) game.setGameOver(forge.game.GameEndReason.Draw);
                human.getInputQueue().onGameOver(true);          // lets go of anything the engine was still waiting on
            }
        } catch (RuntimeException e) {
            reportViewProblem(e);
        }
        finished = true;
    }

    @Override public void concedeGame() {
        conceded = true;
        IGameController c = getGameController();
        if (c != null) ForgeBoot.ui().execute(c::concede);
        List<Waiting> all;
        synchronized (waiting) { all = new ArrayList<>(waiting); }
        for (Waiting w : all) w.answer.cancel(false);          // every question still waiting, not just the one on screen
    }

    /** The label of the button that settles an ordering question without the player choosing. The window looks for it. */
    static final String AUTO_ORDER = "Auto pick order";

    private volatile TokenGate gate;

    void setGate(TokenGate gate) { this.gate = gate; }

    boolean isMe(PlayerView p) { PlayerView m = me; return p != null && m != null && p.getId() == m.getId(); }

    boolean gameFinished() { return finished; }

    /** Publishes a fresh snapshot from the game thread, unless a prompt is on screen. */
    void publishNow() {
        synchronized (publishing) {
            if (pending != null && !pending.isDone()) return;
            try { publish(null); } catch (RuntimeException e) { /* next update will carry it */ }
        }
    }

    /**
     * One picture of the table is made and put out at a time. Pictures without a question are made
     * by other threads than the game's (Forge's update callbacks, the "stop passing" button), and
     * reading the table takes a moment. Without this, such a picture could be started just before
     * a question was asked and put out just after it: the question was then gone from the screen,
     * the game waited for an answer for ever, and nothing put the question back, because every
     * later picture is held back while a question is waiting. That is what a player passing ahead
     * saw as "Stop passing" and nothing else, with the button doing nothing.
     */
    private final Object publishing = new Object();
    private static final ThreadLocal<Boolean> ASKING = new ThreadLocal<>();
    /** Checks only: makes a picture without a question take this long, to widen that window. */
    static volatile int testSlowRefreshMillis = Integer.getInteger("mulligan.test.slowRefresh", 0);
    static volatile boolean testUnguardedRefresh = Boolean.getBoolean("mulligan.test.unguardedRefresh");


    // ---- publishing -------------------------------------------------------------------------

    private void publish(View.Prompt prompt) {
        if (testUnguardedRefresh) { publishUnlocked(prompt); return; }
        synchronized (publishing) { publishUnlocked(prompt); }
    }

    private void publishUnlocked(View.Prompt prompt) {
        GameView gv = getGameView();
        View.Game game = latest.game();
        List<String> log = latest.log();
        String result = null;
        if (gv != null) {
            try {
                game = mapper.map(gv, me, gate).withAutoPass(yieldNow(gv));
                log = ViewMapper.log(gv, 150);
                names = ViewMapper.names(gv);
                if (finished) {
                    result = gv.getWinningPlayerName();
                    if (result != null && result.isBlank()) result = null;       // nobody won: a draw
                }
            } catch (RuntimeException e) {
                // Between prompts, Forge's views are being changed by the game thread and a snapshot can
                // fail harmlessly: keep the last good one, the next will succeed. With a prompt the
                // game is waiting, so a failure is a real bug. It is written down, and the question is
                // still put to the player over the last good picture of the table: a table that is a
                // moment out of date can be played on, a question that never arrives cannot.
                if (prompt != null) reportViewProblem(e);
            }
        }
        if (prompt == null && testSlowRefreshMillis > 0 && !Boolean.TRUE.equals(ASKING.get())) {
            try { Thread.sleep(testSlowRefreshMillis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        latest = new TableUpdate(revisions.incrementAndGet(), game, prompt, log, finished, result, names);
        lastRefresh = System.nanoTime();
    }

    private volatile String blockRefused;                   // why the last block tried was not allowed; shown once
    private int actFailures;
    private volatile String lastViewProblem;

    private void reportViewProblem(RuntimeException e) {
        String what = String.valueOf(e) + (e.getStackTrace().length > 0 ? " at " + e.getStackTrace()[0] : "");
        if (what.equals(lastViewProblem)) return;                  // once per kind, not once per frame
        lastViewProblem = what;
        System.err.println("PROBLEM drawing the table for " + (me == null ? "a player" : me.getName()) + " (the game goes on):");
        e.printStackTrace();
        GameLogFile gameLog = GameLogFile.current();
        if (gameLog != null) gameLog.problem(e);
    }

    /** Called from Forge's update callbacks while the AI or the engine is working. */
    private void refresh() {
        if (testUnguardedRefresh) {                                  // as it was, for the check that shows the fault
            if (pending != null && !pending.isDone()) return;
            if (testSlowRefreshMillis <= 0 && System.nanoTime() - lastRefresh < 40_000_000L) return;
            publishUnlocked(null);
            return;
        }
        if (pending != null && !pending.isDone()) return;           // the prompt snapshot must stay consistent
        // (Checks answer at once, so every picture would fall inside this pause: they go without it.)
        if (testSlowRefreshMillis <= 0 && System.nanoTime() - lastRefresh < 40_000_000L) return;  // at most 25 snapshots a second
        synchronized (publishing) {
            // Looked at again now that no other picture is being made: a question may have been asked meanwhile.
            if (pending != null && !pending.isDone()) return;
            publishUnlocked(null);
        }
    }

    /** How long a list that is only shown stays up before it goes away by itself; 0 for a question that waits. Set only around such a showing. */
    private long showMillis;

    /** The range of a number the player is asked to type; set only around such a question. */
    private long numberLow, numberHigh;

    /**
     * A number to type in (the value of X, an amount of life to pay) instead of a row of buttons.
     * The table checks what is typed; this checks again, and asks again if it is not a whole
     * number in range. Returns null if the player backs out.
     */
    private Integer typedNumber(String message, int min, int max) {
        String ask = message == null || message.isBlank() ? "Choose a number." : message;
        String problem = null;
        for (int tries = 0; tries < 20; tries++) {
            numberLow = min; numberHigh = max;
            List<Integer> r;
            try {
                r = ask(PromptKind.CHOOSE_NUMBER, problem == null ? ask : TableWords.REFUSED + problem + TableWords.REFUSED_END + ask, List.of(), 0, 1);
            } finally {
                numberLow = 0; numberHigh = 0;
            }
            if (r.isEmpty()) return null;
            int value = r.get(0);
            if (value >= min && value <= max) return value;
            problem = max == Integer.MAX_VALUE ? "it has to be " + min + " or more." : "it has to be from " + min + " to " + max + ".";
        }
        return null;
    }

    @Override public Integer getInteger(String message, int min, int max, boolean sortDesc) {
        if (max <= min) return min;
        return typedNumber(message, min, max);
    }

    @Override public Integer getInteger(String message, int min, int max, int cutoff) {
        if (max <= min || cutoff < min) return min;
        return typedNumber(message, min, max);
    }

    private List<Integer> ask(PromptKind kind, String text, List<Choice> choices, int min, int max) {
        Boolean was = ASKING.get();
        ASKING.set(true);
        try { return askInner(kind, text, choices, min, max); } finally { ASKING.set(was); }
    }

    private List<Integer> askInner(PromptKind kind, String text, List<Choice> choices, int min, int max) {
        text = LogWords.prompt(text);                     // plain words, no internal card numbers
        if (PROMPT_LOG != null) {
            StringBuilder b = new StringBuilder(kind + " | " + text + " |");
            for (Choice c : choices) if (c.objectId() == null && c.seat() == null) b.append(" [").append(c.label()).append("]");
            try { java.nio.file.Files.writeString(java.nio.file.Path.of(PROMPT_LOG), b + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND); }
            catch (java.io.IOException e) { /* review aid only */ }
        }
        if (conceded) {
            // This player has conceded or left. Nobody may be there to answer, and one unanswered
            // question holds up the thread that every game's questions go through: a game left
            // during its mulligans froze the next games before a card was dealt. So a conceded
            // seat is never asked; it gets the smallest legal answer at once.
            List<Integer> least = new ArrayList<>();
            for (int i = 0; i < min; i++) least.add(i);
            return least;
        }
        // A question can arrive while another is still waiting for its answer. Paying by clicking a
        // land that makes "one mana of any colour" is the case that showed it: the click is answered,
        // the engine's own thread asks which colour, and meanwhile the payment step is put to the
        // player again. Whichever of the two finished first used to clear the screen, and the other
        // then waited for ever with nothing for the player to click ("Waiting..."). The rules now:
        //  - a step being put to the player again gives way to a question the engine is waiting on;
        //  - when a question is answered and an older one is still waiting, a step is read afresh and
        //    put again (the table has changed under it), and any other question is shown again as it was.
        if (testSlowRefreshMillis > 0) {
            // Checks only: the game thread is a moment late to its question, as it is on a full table,
            // so that a picture already being made is still being made when the question goes out.
            try { Thread.sleep(8); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        final boolean step = Boolean.TRUE.equals(IN_ACT.get());
        final Waiting mine;
        CompletableFuture<List<Integer>> f = new CompletableFuture<>();
        synchronized (waiting) {
            if (step) for (Waiting w : waiting) if (!w.step) throw new AskAgain();
            mine = new Waiting(f, step);
            waiting.add(mine);
            pending = f;
        }
        int seat = latest.game() == null ? 0 : Math.max(0, latest.game().viewerSeat());
        final GameLogFile gameLog = GameLogFile.current();
        final String who = me == null ? "seat " + (seat + 1) : me.getName();
        if (gameLog != null) {
            List<String> buttons = new ArrayList<>();
            int clickable = 0;
            for (Choice c : choices) { if (c.objectId() == null && c.seat() == null) buttons.add(String.valueOf(c.label())); else clickable++; }
            gameLog.asked(who, kind.name(), ViewMapper.clean(text), buttons, clickable);
        }
        mine.prompt = new View.Prompt(promptIds.incrementAndGet(), seat, kind, ViewMapper.clean(text),
                List.copyOf(choices), min, max, numberLow, numberHigh, showMillis);
        publish(mine.prompt);
        try {
            List<Integer> answer;
            if (showMillis > 0) {
                // Something only to be seen: it goes away by itself after a moment.
                try { answer = f.get(showMillis, java.util.concurrent.TimeUnit.MILLISECONDS); }
                catch (java.util.concurrent.TimeoutException e) { answer = List.of(); }
            } else {
                answer = f.get();
            }
            if (answer == STALE) {
                // Displaced by a newer question that has now been answered: the table has moved on.
                if (gameLog != null) gameLog.note("(the question to " + who + " is put again)");
                throw new AskAgain();                                             // the engine's step is read afresh
            }
            if (gameLog != null) {
                List<String> picked = new ArrayList<>();
                for (int i : answer) picked.add(i >= 0 && i < choices.size() ? String.valueOf(choices.get(i).label()) : choices.isEmpty() ? String.valueOf(i) : "?");
                gameLog.answered(who, picked);
            }
            return answer;
        } catch (InterruptedException | ExecutionException | java.util.concurrent.CancellationException e) {
            // Conceding or shutting down: answer with the smallest legal selection.
            List<Integer> fallback = new ArrayList<>();
            for (int i = 0; i < min; i++) fallback.add(i);
            return fallback;
        } finally {
            synchronized (waiting) {
                waiting.remove(mine);
                Waiting older = waiting.isEmpty() ? null : waiting.get(waiting.size() - 1);
                if (older == null) { pending = null; publish(null); }
                else if (older.step) { pending = null; publish(null); older.answer.complete(STALE); }
                else { pending = older.answer; publish(older.prompt); }
            }
        }
    }

    /** A question that has been put to the player and not answered yet. */
    private static final class Waiting {
        final CompletableFuture<List<Integer>> answer;
        final boolean step;                 // put while reading one of the engine's steps (it can simply be read again)
        volatile View.Prompt prompt;
        Waiting(CompletableFuture<List<Integer>> answer, boolean step) { this.answer = answer; this.step = step; }
    }
    private final List<Waiting> waiting = new ArrayList<>();

    /** The answer given to a question that a newer question displaced: "start over". Compared by identity. */
    private static final List<Integer> STALE = new ArrayList<>(0);
    /** True on the thread that is putting one of the engine's steps to the player. */
    private static final ThreadLocal<Boolean> IN_ACT = new ThreadLocal<>();
    /** Thrown inside a step whose question was displaced: the step is read and put to the player again. */
    private static final class AskAgain extends RuntimeException {
        AskAgain() { super("ask again", null, false, false); }
    }

    private Choice choice(String label, Object o) {
        if (o instanceof CardView cv) {
            String key = mapper.key(cv);
            String name = key == null ? "(hidden card)" : cv.getCurrentState().getName();
            if (key != null) mapper.learn(name);          // named to this player: they may look it up (the top cards of a library, say)
            return new Choice(label == null ? name : label, (long) cv.getId(), null, null);
        }
        if (o instanceof PlayerView pv) return new Choice(label == null ? pv.getName() : label, null, null, ViewMapper.seatOf(getGameView(), pv));
        return new Choice(label == null ? ViewMapper.clean(String.valueOf(o)) : label, null, null, null);
    }

    /** Fills in group ids once the snapshot that goes out with the prompt has been mapped. */
    private List<Choice> withGroups(List<Choice> choices) {
        mapper.map(getGameView(), me, gate);
        List<Choice> out = new ArrayList<>(choices.size());
        for (Choice c : choices) {
            out.add(c.objectId() == null ? c : new Choice(c.label(), c.objectId(), mapper.groupOf(c.objectId()), c.seat()));
        }
        return out;
    }

    // ---- prompts driven by Forge's input system -----------------------------------------------

    @Override public void showPromptMessage(PlayerView playerView, String msg, CardView card) {
        promptOwner = playerView;
        message = msg == null ? "" : msg;
    }

    @Override public void updateButtons(PlayerView owner, String l1, String l2, boolean e1, boolean e2, boolean focus1) {
        promptOwner = owner;
        label1 = l1; label2 = l2; enable1 = e1; enable2 = e2;
    }

    /** Forge's game thread parks here whenever it needs the player. We answer until it is released. */
    @Override public void awaitInput(CountDownLatch done) throws InterruptedException {
        int idle = 0;
        while (done.getCount() > 0) {
            GameView gv = getGameView();
            if (finished || (gv != null && gv.isGameOver())) { done.await(100, TimeUnit.MILLISECONDS); continue; }
            boolean acted;
            try {
                acted = ForgeBoot.ui().submit(() -> {
                    IN_ACT.set(true);
                    try { return act(); }
                    catch (AskAgain again) {                         // another question comes first, or the table changed: come round again
                        try { Thread.sleep(30); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        return true;
                    }
                    finally { IN_ACT.set(false); }
                }).get();
                actFailures = 0;
            } catch (ExecutionException e) {
                // Whatever went wrong while putting the question to the player is written down: Forge
                // runs this thread in a way that would otherwise swallow the error and leave the table
                // frozen with nothing in any log. Then it is tried again; only a failure that keeps
                // coming back ends the wait.
                Throwable cause = e.getCause() == null ? e : e.getCause();
                System.err.println("PROBLEM asking " + (me == null ? "a player" : me.getName()) + " (\"" + message + "\"), attempt " + (actFailures + 1) + ":");
                cause.printStackTrace();
                GameLogFile gameLog = GameLogFile.current();
                if (gameLog != null) gameLog.problem(cause);
                if (++actFailures >= 5) throw new RuntimeException(cause);
                acted = false;
            }
            if (conceded) { done.await(20, TimeUnit.MILLISECONDS); idle = 0; continue; }     // answered by itself: never in a tight loop
            if (acted) idle = 0; else if (++idle > 400) throw new IllegalStateException("prompt with no options: " + message);
            done.await(acted ? 5 : 25, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Declaring attackers when there is more than one player (or planeswalker) to attack: the
     * player names a pair, their creature and what it attacks, in one answer. A creature named
     * alone attacks whoever was named last, or is taken back if it is already attacking.
     */
    private boolean actAttack(IGameController ctl, PlayerView owner, List<forge.game.GameEntityView> defenders) {
        GameView gv = getGameView();
        PlayerView mine = owner != null ? owner : me;
        forge.util.Localizer words = forge.util.Localizer.getInstance();
        List<Choice> choices = new ArrayList<>();
        List<Object> what = new ArrayList<>();
        TableWords.Move say = TableWords.attackers(attackingCount(gv, mine), true);
        if (enable1) { choices.add(new Choice(say.pass(), null, null, null)); what.add((Runnable) ctl::selectButtonOk); }
        if (enable2 && label2.equals(words.getMessage("lblAlphaStrike"))) {
            // One button per player who can be attacked, so "everything at Alex" is one click.
            for (forge.game.GameEntityView d : defenders) {
                if (!(d instanceof PlayerView target)) continue;
                choices.add(new Choice(TableWords.ATTACK_ALL_AT + target.getName(), null, null, null));
                what.add((Runnable) () -> { ctl.selectPlayer(target, null); ctl.selectButtonCancel(); });
            }
        } else if (enable2) {
            choices.add(new Choice("Remove all attackers", null, null, null));
            what.add((Runnable) ctl::selectButtonCancel);
        }
        Selection s = getSelection();
        Set<CardView> cards = new LinkedHashSet<>(s.cards());
        cards.addAll(s.actionable());
        if (gv.getCombat() != null && mine != null) {
            for (CardView a : gv.getCombat().getAttackers()) if (a.getController() != null && a.getController().getId() == mine.getId()) cards.add(a);
        }
        for (CardView c : cards) {
            if (defenders.contains(c)) continue;
            choices.add(choice(null, c));
            what.add(c);
        }
        for (forge.game.GameEntityView d : defenders) {
            if (d instanceof PlayerView pv) choices.add(choice(null, pv));
            else if (d instanceof CardView cv) choices.add(choice(null, cv));
            else continue;
            what.add(d);
        }
        List<Integer> picked = ask(PromptKind.DECLARE_ATTACKERS,
                say.text(),
                withGroups(choices), 1, 2);
        if (picked.size() == 1) {
            Object one = what.get(picked.get(0));
            if (one instanceof Runnable r) r.run();
            else if (one instanceof CardView c && !defenders.contains(c)) ctl.selectCard(c, null, null);
            return true;
        }
        if (picked.size() != 2) return true;
        Object a = what.get(picked.get(0)), b = what.get(picked.get(1));
        Object target = defenders.contains(a) ? a : defenders.contains(b) ? b : null;
        Object attacker = target == a ? b : a;
        if (target == null || !(attacker instanceof CardView creature) || defenders.contains(attacker)) return true;
        if (target instanceof PlayerView pv) ctl.selectPlayer(pv, null);            // "the next attackers go at this one"
        else ctl.selectCard((CardView) target, null, null);
        forge.game.GameEntityView already = gv.getCombat() == null ? null : gv.getCombat().getDefender(creature);
        if (already == null || !already.equals(target)) ctl.selectCard(creature, null, null);
        return true;
    }

    /** How many cards the engine is asking this player to put on the bottom after a mulligan, or -1 if it is not asking that. */
    private int cardsToBottom() {
        String template = forge.util.Localizer.getInstance().getMessage("lblReturnForLondon");
        if (template == null || !template.contains("%d")) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                java.util.regex.Pattern.quote(template).replace("%d", "\\E(\\d+)\\Q")).matcher(message);
        return m.matches() ? Integer.parseInt(m.group(1)) : -1;
    }

    /**
     * After a mulligan: the player picks which cards from their hand go to the bottom of their
     * library, all in one answer. (The engine's own prompt offers no cards to click here, only
     * a button that takes the first ones.)
     */
    private boolean actBottom(IGameController ctl, PlayerView owner, int count) {
        if (count <= 0) { ctl.selectButtonOk(); return true; }
        PlayerView mine = owner != null ? owner : me;
        List<CardView> hand = new ArrayList<>();
        if (mine != null && mine.getHand() != null) for (CardView c : mine.getHand()) hand.add(c);
        if (hand.size() < count) { ctl.selectButtonCancel(); return true; }
        List<Choice> choices = new ArrayList<>();
        for (CardView c : hand) choices.add(choice(null, c));
        List<Integer> picked = ask(PromptKind.CHOOSE_CARDS, "Mulligan: choose " + count + (count == 1 ? " card" : " cards")
                + " from your hand to put on the bottom of your library.", withGroups(choices), count, count);
        Set<Integer> unique = new LinkedHashSet<>(picked);
        if (unique.size() != count) return true;                    // ask again
        for (int i : unique) ctl.selectCard(hand.get(i), null, null);
        ctl.selectButtonOk();
        return true;
    }

    /** True while the engine is asking this player to declare blockers. */
    private boolean blocking() {
        forge.util.Localizer l = forge.util.Localizer.getInstance();
        String one = l.getMessage("lblSelectBlocker"), other = l.getMessage("lblSelectBlockTarget");
        return (one != null && !one.isBlank() && message.startsWith(one)) || message.equals(other);
    }

    /**
     * Declaring blockers as one step: the player names a pair, their creature and the attacker
     * it blocks, in one answer. The engine's own way (choose an attacker, then click blockers
     * for it, attacker by attacker) is driven underneath. Naming the same pair again undoes it.
     */
    private boolean actBlock(IGameController ctl, PlayerView owner) {
        GameView gv = getGameView();
        List<Choice> choices = new ArrayList<>();
        List<CardView> cardAt = new ArrayList<>();
        Set<CardView> attackers = new LinkedHashSet<>();
        if (gv != null && gv.getCombat() != null) for (CardView a : gv.getCombat().getAttackers()) attackers.add(a);
        PlayerView blocker0 = owner != null ? owner : me;
        Set<Integer> blockingIds = new HashSet<>();
        if (gv != null && gv.getCombat() != null && blocker0 != null) {
            for (CardView a : attackers) {
                forge.util.collect.FCollection<CardView> planned = gv.getCombat().getPlannedBlockers(a);
                if (planned == null) planned = gv.getCombat().getBlockers(a);
                if (planned != null) for (CardView b : planned) if (b.getController() != null && b.getController().getId() == blocker0.getId()) blockingIds.add(b.getId());
            }
        }
        TableWords.Move sayBlock = TableWords.blockers(blockingIds.size());
        if (enable1) { choices.add(new Choice(sayBlock.pass(), null, null, null)); cardAt.add(null); }
        int buttons = choices.size();
        for (CardView a : attackers) { choices.add(choice(null, a)); cardAt.add(a); }
        PlayerView mine = owner != null ? owner : me;
        if (mine != null && mine.getBattlefield() != null) {
            for (CardView c : mine.getBattlefield()) {
                if (c.getCurrentState() != null && c.getCurrentState().isCreature() && !c.isTapped() && !attackers.contains(c)) { choices.add(choice(null, c)); cardAt.add(c); }
            }
        }
        if (choices.isEmpty()) return false;
        // If the last block tried was not allowed, the reason comes first, until the next try.
        String refused = blockRefused;
        blockRefused = null;
        List<Integer> picked = ask(PromptKind.DECLARE_BLOCKERS,
                (refused == null ? "" : TableWords.REFUSED + refused + TableWords.REFUSED_END) + sayBlock.text(), withGroups(choices), 1, 2);
        if (picked.size() == 1 && picked.get(0) < buttons) {
            // "Done": if the blocks as they stand break a rule (one blocker on a creature with menace,
            // a creature that must block left out...), say which rule and stay in the step.
            if (ctl instanceof forge.player.PlayerControllerHuman human) {
                try { blockRefused = BlockReasons.whole(human.getGame(), human.getPlayer()); }
                catch (RuntimeException e) { blockRefused = null; }
                if (blockRefused != null) {
                    GameLogFile gameLog = GameLogFile.current();
                    if (gameLog != null) gameLog.note("blocks refused: " + blockRefused);
                    return true;
                }
            }
            ctl.selectButtonOk();
            return true;
        }
        if (picked.size() != 2) return true;
        CardView first = cardAt.get(picked.get(0)), second = cardAt.get(picked.get(1));
        if (first == null || second == null) return true;
        CardView attacker = attackers.contains(first) ? first : attackers.contains(second) ? second : null;
        CardView blocker = attacker == first ? second : first;
        if (attacker == null || attackers.contains(blocker)) return true;
        if (ctl instanceof forge.player.PlayerControllerHuman human) {
            // The engine refuses a block it does not allow without a word. Find out first, and say why.
            // (Naming a block that already stands takes it back; that is always allowed.)
            try {
                forge.game.Game game = human.getGame();
                forge.game.card.Card a = game.findById(attacker.getId()), b = game.findById(blocker.getId());
                boolean takingBack = game.getCombat() != null && a != null && b != null && game.getCombat().isBlocking(b, a);
                blockRefused = takingBack ? null : BlockReasons.why(game, a, b, game.getCombat());
            } catch (RuntimeException e) {
                blockRefused = null;
            }
            if (blockRefused != null) {
                GameLogFile gameLog = GameLogFile.current();
                if (gameLog != null) gameLog.note("block refused: " + blockRefused);
                return true;                           // nothing to send to the engine; ask again, with the reason
            }
        }
        ctl.selectCard(attacker, null, null);          // "I am declaring blockers for this one"
        ctl.selectCard(blocker, null, null);           // block with it, or take the block back
        return true;
    }

    private boolean act() {
        PlayerView owner = promptOwner;
        IGameController c = owner != null ? getGameController(owner) : getGameController();
        if (c == null) c = getGameController();
        if (c == null) return false;
        final IGameController ctl = c;
        List<Choice> choices = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        boolean priority = message.startsWith("Priority");
        List<CardView> shownNow = revealedNow;
        if (!priority && enable1 && !shownNow.isEmpty() && RevealWords.general(message)) {
            // A revealed hand: list the cards (or, when the player is passing ahead, show them for a
            // moment and note them in the log), then tell the engine it has been seen.
            getChoices(message, -1, -1, new ArrayList<>(shownNow), null, null);
            ctl.selectButtonOk();
            return true;
        }
        if (blocking()) return actBlock(ctl, owner);
        int bottom = cardsToBottom();
        if (bottom >= 0) return actBottom(ctl, owner, bottom);
        if (enable1) { choices.add(new Choice(priority && "OK".equals(label1) ? "Pass" : label1, null, null, null)); actions.add(ctl::selectButtonOk); }
        forge.util.Localizer words = forge.util.Localizer.getInstance();
        boolean attackStep = label2 != null && (label2.equals(words.getMessage("lblCallBack")) || label2.equals(words.getMessage("lblAlphaStrike")));
        final GameView gvNow = getGameView();
        final PlayerView selfNow = owner != null ? owner : me;
        final View.AutoPass passing = yieldNow(gvNow);
        if (attackStep && enable1 && passing != View.AutoPass.OFF) {     // "pass turn" means no attack either
            ctl.selectButtonOk();
            return true;
        }
        final TableWords.Move words1 = priority ? priorityWords(gvNow, selfNow)
                : attackStep ? TableWords.attackers(attackingCount(gvNow, selfNow), false) : null;
        if (words1 != null && enable1 && !choices.isEmpty() && (attackStep || "OK".equals(label1))) {
            choices.set(0, new Choice(words1.pass(), null, null, null));
        }
        if (attackStep) {
            GameView now = getGameView();
            List<forge.game.GameEntityView> defenders = new ArrayList<>();
            if (now != null) {
                // Who can be attacked: every opponent still in the game, and their planeswalkers and battles.
                // (The engine's own list only fills in as attackers are declared, so it is not used.)
                PlayerView self = owner != null ? owner : me;
                for (PlayerView pv : now.getPlayers()) {
                    if (self == null || pv.getId() == self.getId() || pv.getHasLost() || !pv.isOpponentOf(self)) continue;
                    defenders.add(pv);
                    if (pv.getBattlefield() != null) for (CardView walker : pv.getBattlefield()) {
                        if (walker.getCurrentState() != null && (walker.getCurrentState().isPlaneswalker() || walker.getCurrentState().isBattle())) defenders.add(walker);
                    }
                }
            }
            if (defenders.size() > 1) return actAttack(ctl, owner, defenders);      // several possible targets: name who is attacked
        }
        if (enable2 && !(priority && label2.equals(words.getMessage("lblEndTurn")))) {      // "Pass turn" below does that job
            String shown = label2.equals(words.getMessage("lblAlphaStrike")) ? "Attack with all"
                    : label2.equals(words.getMessage("lblCallBack")) ? "Remove all attackers" : label2;
            choices.add(new Choice(shown, null, null, null));
            actions.add(ctl::selectButtonCancel);
        }
        if (enable1 && !priority && !attackStep && label1.equals(words.getMessage("lblAuto")) && !choices.isEmpty()) {
            choices.set(0, new Choice("Pay automatically", null, null, null));
        }
        int buttons = choices.size();
        Selection s = getSelection();
        Set<CardView> cards = new LinkedHashSet<>(s.cards());
        cards.addAll(s.actionable());
        if (attackStep) {
            // A creature already attacking can be clicked again to take it out of combat. The engine
            // accepts that click but does not list the card as something to click, so add it here.
            GameView gv = getGameView();
            PlayerView mine = owner != null ? owner : me;
            if (gv != null && gv.getCombat() != null && mine != null) {
                for (CardView a : gv.getCombat().getAttackers()) {
                    if (a.getController() != null && a.getController().getId() == mine.getId()) cards.add(a);
                }
            }
        }
        // Picking several things one click at a time (proliferate, say): what is already picked is
        // marked, so the table can show it, and the button that ends it says how many that is.
        Set<Integer> chosenCards = new HashSet<>(), chosenPlayers = new HashSet<>();
        for (TrackableObject t : s.chosen()) {
            if (t instanceof CardView cv) chosenCards.add(cv.getId());
            else if (t instanceof PlayerView pv) chosenPlayers.add(pv.getId());
        }
        int chosenCount = chosenCards.size() + chosenPlayers.size();
        boolean several = !priority && !attackStep && s.max() >= 1 && !(s.min() == 1 && s.max() == 1);    // not a plain "pick one"
        if (several && enable1 && !choices.isEmpty() && words.getMessage("lblOK").equals(label1)) {
            choices.set(0, new Choice(chosenCount == 0 ? "Select none" : chosenCount == 1 ? "Select this 1" : "Select these " + chosenCount, null, null, null));
        }
        for (CardView cv : cards) {
            boolean in = several && chosenCards.contains(cv.getId()) && mapper.key(cv) != null;
            choices.add(choice(in ? TableWords.SELECTED + cv.getCurrentState().getName() : null, cv));
            actions.add(() -> ctl.selectCard(cv, null, null));
        }
        for (TrackableObject t : s.targets()) {
            if (t instanceof PlayerView pv) { choices.add(choice(several && chosenPlayers.contains(pv.getId()) ? TableWords.SELECTED + pv.getName() : null, pv)); actions.add(() -> ctl.selectPlayer(pv, null)); }
            else if (t instanceof StackItemView si) { choices.add(new Choice("Stack: " + ViewMapper.clean(si.getText()), null, null, null)); actions.add(() -> ctl.selectStackItem(si)); }
            else if (t instanceof CardView cv && !cards.contains(cv)) { choices.add(choice(null, cv)); actions.add(() -> ctl.selectCard(cv, null, null)); }
        }
        if (choices.isEmpty()) return false;
        // With nothing playable and nothing to target, passing is the only real move: do it
        // without asking, so the player is not stopped in every step of every turn.
        // (Not while the last thing done can still be undone in a step where this player stops:
        // passing for them would take the Undo button away.)
        boolean canUndo = enable2 && label2.equals(words.getMessage("lblUndo")) && stopHere(gvNow, selfNow);
        if (priority && enable1 && choices.size() == buttons && !canUndo) {
            ctl.selectButtonOk();
            return true;
        }
        if (priority && enable1) {
            // The player asked to be passed ahead; or nothing is happening and they have no stop in this step.
            boolean quiet = gvNow != null && gvNow.peekStack() == null;
            // Somebody else's spell or ability is waiting. The game stops for it when this player
            // could answer with a card (from hand, graveyard, command zone...) or has a stop in this
            // step. Being able to tap something already on the battlefield is not enough: that is
            // true all the time, and stopping for it every time is what stops are for.
            boolean theirs = false, couldCast = false;
            if (gvNow != null && gvNow.peekStack() != null) {
                PlayerView by = gvNow.peekStack().getActivatingPlayer();
                theirs = by == null || selfNow == null || by.getId() != selfNow.getId();
                for (CardView cv : cards) if (cv.getZone() != forge.game.zone.ZoneType.Battlefield) couldCast = true;
            }
            boolean letGo = theirs && !couldCast && !stopHere(gvNow, selfNow);
            if (passing != View.AutoPass.OFF || letGo || (quiet && !stopHere(gvNow, selfNow))) {
                ctl.selectButtonOk();
                return true;
            }
            // Anything that can be tapped for mana right now can be clicked too, to float the mana:
            // a land that is about to go back to hand, for one. The engine allows it but does not
            // list such cards as things to do, so they are added here; quietly, so that the player's
            // lands do not all light up at every stop. (Added after the decisions above on purpose:
            // being able to tap a land is not a reason to stop the game.)
            if (ctl instanceof forge.player.PlayerControllerHuman human) {
                try {
                    for (CardView cv : human.getActionableCards(true, null)) {
                        if (cards.contains(cv) || cv.getZone() != forge.game.zone.ZoneType.Battlefield || cv.getCurrentState() == null) continue;
                        cards.add(cv);
                        choices.add(choice(TableWords.TAP_FOR_MANA + cv.getCurrentState().getName(), cv));
                        actions.add(() -> ctl.selectCard(cv, null, null));
                    }
                    // And the other way round: something tapped for mana that is still floating can be
                    // clicked again to untap it and take that mana back. The engine remembers which mana
                    // abilities can still be undone; it forgets them once the mana is spent or anything
                    // else is played, which is exactly when a take-back stops being allowed.
                    final forge.game.Game game = human.getGame();
                    final forge.game.player.Player player = human.getPlayer();
                    for (forge.game.card.Card card : player.getCardsIn(forge.game.zone.ZoneType.Battlefield).threadSafeIterable()) {
                        if (!card.isTapped() || !game.getStack().canUndo(player)) continue;
                        boolean floated = false;
                        for (forge.game.spellability.SpellAbility sa : game.getStack().filterUndoStackByHost(card)) if (sa.isManaAbility()) floated = true;
                        CardView cv = card.getView();
                        if (!floated || cards.contains(cv) || cv.getCurrentState() == null) continue;
                        cards.add(cv);
                        choices.add(choice(TableWords.TAKE_BACK_MANA + cv.getCurrentState().getName(), cv));
                        actions.add(() -> takeBackMana(human, card));
                    }
                } catch (RuntimeException e) {
                    // the table is changing under us: the next prompt will offer them
                }
            }
            // Ways to stop being asked: the rest of this turn, or everything until my next turn.
            PlayerView turn = gvNow == null ? null : gvNow.getPlayerTurn();
            boolean myTurn = turn != null && selfNow != null && turn.getId() == selfNow.getId();
            choices.add(new Choice(myTurn ? TableWords.PASS_TURN : TableWords.PASS_THIS_TURN, null, null, null));
            actions.add(() -> { yieldTurn = gvNow == null ? -1 : gvNow.getTurn(); yield = View.AutoPass.UNTIL_END_OF_TURN; ctl.selectButtonOk(); });
            choices.add(new Choice(myTurn ? TableWords.PASS_TO_MINE : TableWords.PASS_TO_MINE_SHORT, null, null, null));
            actions.add(() -> { yieldTurn = gvNow == null ? -1 : gvNow.getTurn(); yield = View.AutoPass.UNTIL_MY_NEXT_TURN; ctl.selectButtonOk(); });
        }
        String text = words1 != null ? words1.text() : message;
        if (!priority && !attackStep && enable1 && label1.equals(words.getMessage("lblAuto")) && selfNow != null) {
            // Paying for something with mana already floating: say that it will be used.
            String pool = TableWords.pool(ViewMapper.floating(selfNow));
            if (!pool.isEmpty()) text = text + " You have " + pool + " floating; it is used first.";
        }
        List<Integer> picked = ask(priority ? PromptKind.PRIORITY : PromptKind.CHOOSE_CARDS, text, withGroups(choices), 1, 1);
        if (!picked.isEmpty()) actions.get(picked.get(0)).run();
        return true;
    }

    // ---- modal questions ----------------------------------------------------------------------

    private <T> List<T> pick(String title, List<T> items, List<String> labels, int min, int max) {
        if (items.isEmpty()) return new ArrayList<>();
        int hi = max < 0 || max > items.size() ? items.size() : max;
        int lo = Math.min(Math.max(min, 0), hi);
        List<Choice> choices = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) choices.add(choice(labels == null ? null : labels.get(i), items.get(i)));
        List<T> out = new ArrayList<>();
        for (int i : ask(PromptKind.CHOOSE_OPTION, title, withGroups(choices), lo, hi)) out.add(items.get(i));
        return out;
    }

    private boolean yesNo(String question, String yes, String no) {
        List<Integer> r = ask(PromptKind.CONFIRM, question,
                List.of(new Choice(yes, null, null, null), new Choice(no, null, null, null)), 1, 1);
        return !r.isEmpty() && r.get(0) == 0;
    }

    /**
     * The cards the engine is revealing to this player right now. For most reveals it then asks
     * for them to be listed; for an opponent's hand it only puts up "Looking at cards in X's hand"
     * with OK and End Turn and expects the screen to have turned the hand face up. This table
     * does not do that, so {@link #act()} lists these cards itself when that message comes.
     */
    private volatile List<CardView> revealedNow = List.of();

    @Override public void showRevealedCards(Iterable<CardView> cards) {
        List<CardView> all = new ArrayList<>();
        if (cards != null) for (CardView cv : cards) all.add(cv);
        revealedNow = all;
    }

    @Override public void hideRevealedCards() { revealedNow = List.of(); }

    @Override public <T> List<T> getChoices(String msg, int min, int max, List<T> choices, List<T> selected, FSerializableFunction<T, String> display) {
        if (choices == null || choices.isEmpty()) return new ArrayList<>();
        List<String> labels = null;
        if (display != null) {
            labels = new ArrayList<>();
            for (T c : choices) labels.add(ViewMapper.clean(display.apply(c)));
        }
        if (min < 0 && max < 0) {
            // Forge's way of saying "show these, nothing to choose": revealed cards, the list of
            // cards the AI plays badly. Shown as a list to read, with one button to go on.
            List<Choice> lines = new ArrayList<>();
            boolean headings = 0 < choices.stream().filter(c -> String.valueOf(c).startsWith("===")).count() - 1;
            for (int i = 0; i < choices.size(); i++) {
                Choice c = choice(labels == null ? null : labels.get(i), choices.get(i));
                // A card being shown to this player is theirs to read, wherever it is: an opponent's
                // hand is hidden as a rule, but not the card they have just been made to reveal.
                if (choices.get(i) instanceof CardView shown && shown.getCurrentState() != null && labels == null) {
                    String real = shown.getCurrentState().getName();
                    if (real != null && !real.isEmpty()) c = new Choice(real, (long) shown.getId(), null, null);
                }
                String label = c.label() == null ? "" : c.label();
                if (label.startsWith("===")) {
                    if (!headings) continue;                                   // a single heading says nothing
                    c = new Choice(label.replace("=", "").trim() + ":", null, null, null);
                }
                lines.add(c);
            }
            // Cards shown to the table: say who did what with which card, not "Looking at cards in ...".
            List<String> shownCards = new ArrayList<>();
            for (T c : choices) if (c instanceof CardView cv && cv.getCurrentState() != null && cv.getCurrentState().getName() != null
                    && !cv.getCurrentState().getName().isEmpty()) shownCards.add(cv.getCurrentState().getName());
            for (String name : shownCards) mapper.learn(name);         // shown to this player: theirs to look at
            boolean cardsOnly = !shownCards.isEmpty() && shownCards.size() == choices.size();
            if (cardsOnly) {
                try {
                    if (getGameController() instanceof forge.player.PlayerControllerHuman human)
                        msg = RevealWords.say(msg, shownCards, human.getGame(), human.getPlayer());
                } catch (RuntimeException e) { /* keep the engine's words */ }
            }
            if (cardsOnly && yield != View.AutoPass.OFF) {
                // The player has asked not to be stopped: nothing to click, but nothing lost either.
                // What was shown goes into the log, where they can read it when they look.
                try {
                    if (getGameController() instanceof forge.player.PlayerControllerHuman human) {
                        String note = msg.endsWith(".") ? msg : msg + ": " + RevealWords.list(shownCards) + ".";
                        if (msg.startsWith("You ")) note = human.getPlayer().getName() + note.substring(3);
                        human.getGame().getGameLog().add(forge.game.GameLogEntryType.INFORMATION, "(while you were passing) " + note);
                    }
                } catch (RuntimeException e) { /* the log is a courtesy */ }
                // Still shown, the way a spell is: on the table for a few seconds, then the game goes on by itself.
                if (ForgeTable.targetShowMillis > 0) {
                    showMillis = ForgeTable.targetShowMillis;
                    try { ask(PromptKind.SHOW, msg, lines, 0, 0); } finally { showMillis = 0; }
                }
                return new ArrayList<>();
            }
            if (cardsOnly && !msg.startsWith("You ") && ForgeTable.targetShowMillis > 0) {
                // Somebody else's search or reveal: nothing here can be answered, so there is nothing to
                // press. The card that did it and what it showed stay up for a few seconds, the way a
                // spell does, and the game goes on. (What the player looks at themselves still waits for OK.)
                try {
                    if (getGameController() instanceof forge.player.PlayerControllerHuman human) {
                        forge.game.card.Card source = RevealWords.source(human.getGame());
                        if (source != null && source.getName() != null && !source.getName().isEmpty() && !shownCards.contains(source.getName())) {
                            mapper.learn(source.getName());
                            List<Choice> withSource = new ArrayList<>();
                            withSource.add(new Choice("Played:", null, null, null));
                            withSource.add(new Choice(source.getName(), (long) source.getId(), null, null));
                            withSource.add(new Choice("Shown:", null, null, null));
                            withSource.addAll(lines);
                            lines = withSource;
                        }
                    }
                } catch (RuntimeException e) { /* without the source card, then */ }
                showMillis = ForgeTable.targetShowMillis;
                try { ask(PromptKind.SHOW, msg, lines, 0, 0); } finally { showMillis = 0; }
                return new ArrayList<>();
            }
            ask(PromptKind.SHOW, msg, lines, 0, 0);
            return new ArrayList<>();
        }
        return pick(msg, choices, labels, min, max);
    }

    @Override public boolean confirm(CardView c, String question, boolean defaultIsYes, List<String> options) {
        boolean custom = options != null && options.size() >= 2;
        return yesNo(question, custom ? options.get(0) : "Yes", custom ? options.get(1) : "No");
    }

    @Override public boolean showConfirmDialog(String msg, String title, String yes, String no, boolean defaultYes) {
        return yesNo(msg, yes, no);
    }

    @Override public int showOptionDialog(String msg, String title, FSkinProp icon, List<String> options, int defaultOption) {
        List<Choice> choices = new ArrayList<>();
        for (String o : options) choices.add(new Choice(o, null, null, null));
        List<Integer> r = ask(PromptKind.CHOOSE_OPTION, msg, choices, 1, 1);
        return r.isEmpty() ? defaultOption : r.get(0);
    }

    @Override public String showInputDialog(String msg, String title, FSkinProp icon, String initial, List<String> inputOptions, boolean isNumeric) {
        if (inputOptions != null && !inputOptions.isEmpty()) return inputOptions.get(showOptionDialog(msg, title, icon, inputOptions, 0));
        return initial;                       // TODO(M1): free text and number entry
    }

    @Override public GameEntityView chooseSingleEntityForEffect(String title, List<? extends GameEntityView> options, DelayedReveal reveal, boolean isOptional) {
        List<GameEntityView> items = new ArrayList<>(options);
        List<GameEntityView> r = pick(title, items, null, isOptional ? 0 : 1, 1);
        return r.isEmpty() ? null : r.get(0);
    }

    @Override public List<GameEntityView> chooseEntitiesForEffect(String title, List<? extends GameEntityView> options, int min, int max, DelayedReveal reveal) {
        return pick(title, new ArrayList<GameEntityView>(options), null, min, max);
    }

    @Override public SpellAbilityView getAbilityToPlay(CardView host, List<SpellAbilityView> abilities, ITriggerEvent e) {
        if (abilities.isEmpty()) return null;
        if (abilities.size() == 1) return abilities.get(0);
        String name = host == null || host.getCurrentState() == null ? "card" : host.getCurrentState().getName();
        List<SpellAbilityView> r = pick("Choose how to use " + name, abilities, null, 1, 1);
        return r.isEmpty() ? null : r.get(0);
    }

    /**
     * Putting things in order: the player clicks them in the order wanted. Forge says how
     * many may be left out through the two "remaining" numbers.
     */
    @Override public <T> OrderResult<T> order(String title, String top, int remMin, int remMax, List<T> source, List<T> dest, CardView ref, boolean sideboarding, boolean showRemember) {
        List<T> items = new ArrayList<>(source);
        // The second time the same set of triggers comes up, Forge hands them over already placed
        // (in "dest", with nothing in "source") and asks only whether to reorder. They are all still
        // to be ordered: answering from the empty source would return no triggers at all, and none
        // of them would happen.
        if (items.isEmpty() && dest != null && !dest.isEmpty()) {
            items = new ArrayList<>(dest);
            dest = null;
        }
        if (items.size() <= 1 && remMax <= 0) return new OrderResult<>(items, false);
        int max = Math.max(0, items.size() - Math.max(0, remMin));
        int min = Math.max(0, items.size() - Math.max(remMax, 0));
        if (remMax < 0) min = 0;                                   // Forge: any number may be left behind
        List<Choice> choices = new ArrayList<>();
        for (T item : items) choices.add(choice(null, item));
        // When everything has to be ordered, the player may not care: identical things (twenty copies
        // of the same trigger) are not asked about at all, and otherwise one button takes them as they come.
        boolean all = min == max && max == items.size() && !sideboarding;
        if (all) {
            boolean same = true;
            for (Choice c : choices) same &= java.util.Objects.equals(c.label(), choices.get(0).label());
            if (same) {
                List<T> asIs = new ArrayList<>(items);
                if (dest != null) asIs.addAll(dest);
                return new OrderResult<>(asIs, false);
            }
        }
        if (all && yield != View.AutoPass.OFF) {
            // The player is passing ahead and has asked not to be stopped: their triggers go on the
            // stack as they come. (A player was left looking at this question on an opponent's turn,
            // expecting to be asked about blocks, and could find nothing to do.)
            GameLogFile gameLog = GameLogFile.current();
            if (gameLog != null) gameLog.note("(passing ahead: " + (me == null ? "the player" : me.getName()) + "'s " + items.size() + " abilities go on the stack in the order they came)");
            List<T> asIs = new ArrayList<>(items);
            if (dest != null) asIs.addAll(dest);
            return new OrderResult<>(asIs, false);
        }
        String text = title + (top == null || top.isBlank() ? "" : " (" + top + ")") + ". Click them in the order you want, first one first.";
        List<Choice> shown = new ArrayList<>(choices);
        if (all) shown.add(0, new Choice(AUTO_ORDER, null, null, null));
        int skip = all ? 1 : 0;
        List<T> ordered = new ArrayList<>();
        while (true) {
            ordered.clear();
            List<Integer> picked = ask(PromptKind.ORDER, text, withGroups(shown), all ? 1 : Math.min(min, max), max + skip);
            if (all && picked.contains(0)) { ordered.addAll(items); break; }
            for (int i : picked) if (i - skip >= 0 && i - skip < items.size() && !ordered.contains(items.get(i - skip))) ordered.add(items.get(i - skip));
            if (!all || ordered.size() == items.size()) break;       // asked for all of them: ask again until all are placed
        }
        if (dest != null) ordered.addAll(dest);
        return new OrderResult<>(ordered, false);
    }

    /**
     * Scry and its relatives: each card the player may move is sent to the top or the bottom.
     * Forge reads the answer as: movable cards at the front go on top, movable cards at the
     * end go to the bottom.
     */
    @Override public List<CardView> manipulateCardList(String title, Iterable<CardView> cards, Iterable<CardView> manipulable, boolean toTop, boolean toBottom, boolean toAnywhere) {
        List<CardView> all = new ArrayList<>();
        cards.forEach(all::add);
        List<CardView> movable = new ArrayList<>();
        manipulable.forEach(movable::add);
        if (movable.isEmpty() || !(toTop && toBottom)) return all;   // nothing to decide
        List<CardView> tops = new ArrayList<>(), bottoms = new ArrayList<>(), fixed = new ArrayList<>();
        for (CardView cv : all) if (!movable.contains(cv)) fixed.add(cv);
        for (CardView cv : movable) {
            String name = cv.getCurrentState() == null ? "this card" : cv.getCurrentState().getName();
            List<Integer> r = ask(PromptKind.CHOOSE_OPTION, title + ": where does " + name + " go?",
                    withGroups(List.of(new Choice("Top of library", null, null, null), new Choice("Bottom of library", null, null, null),
                            choice("Look at " + name, cv))), 1, 1);
            while (!r.isEmpty() && r.get(0) == 2) {                    // the third row only exists so the card can be read
                r = ask(PromptKind.CHOOSE_OPTION, title + ": where does " + name + " go?",
                        withGroups(List.of(new Choice("Top of library", null, null, null), new Choice("Bottom of library", null, null, null),
                                choice("Look at " + name, cv))), 1, 1);
            }
            if (!r.isEmpty() && r.get(0) == 1) bottoms.add(cv); else tops.add(cv);
        }
        List<CardView> out = new ArrayList<>(tops);
        out.addAll(fixed);
        out.addAll(bottoms);
        return out;
    }

    // TODO(M1): sideboarding and dividing other amounts (counters, generic damage) still answer automatically.

    @Override public List<PaperCard> sideboard(CardPool sideboard, CardPool main, String msg) { return null; }

    /**
     * Dividing an attacker's damage. One blocker and nothing to trample over to needs no
     * question. Otherwise the player gives each blocker an amount in turn; what is left
     * tramples over if every blocker has been given lethal damage, and otherwise lands on
     * the last blocker.
     */
    @Override public Map<CardView, Integer> assignCombatDamage(CardView attacker, List<CardView> blockers, int damage, GameEntityView defender, boolean overrideOrder, boolean maySkip) {
        Map<CardView, Integer> m = new LinkedHashMap<>();
        if (blockers.isEmpty()) { m.put(null, damage); return m; }
        if (blockers.size() == 1 && defender == null) { m.put(blockers.get(0), damage); return m; }
        String who = attacker.getCurrentState() == null ? "The attacker" : attacker.getCurrentState().getName();
        int left = damage;
        boolean allLethal = true;
        for (int i = 0; i < blockers.size(); i++) {
            CardView b = blockers.get(i);
            int lethal = Math.max(1, b.getCurrentState().getToughness() - b.getDamage());
            boolean last = i == blockers.size() - 1;
            int give;
            if (left <= 0) give = 0;
            else if (last && defender == null) give = left;            // nowhere else for it to go
            else {
                String name = damageName(b);
                List<Choice> options = new ArrayList<>();
                int cap = Math.min(left, 60);
                for (int v = 0; v <= cap; v++) options.add(new Choice(v + (v == lethal ? "  (lethal)" : v == left ? "  (all of it)" : ""), null, null, null));
                List<Integer> r = ask(PromptKind.CHOOSE_NUMBER, damageQuestion(who, left, damage, blockers.size(), name, lethal), options, 1, 1);
                give = r.isEmpty() ? Math.min(left, lethal) : r.get(0);
            }
            if (give < lethal) allLethal = false;
            m.put(b, give);
            left -= give;
        }
        if (left > 0) {
            if (defender != null && allLethal) m.put(null, left);
            else { CardView lastB = blockers.get(blockers.size() - 1); m.put(lastB, m.get(lastB) + left); }
        }
        return m;
    }

    /** A blocker as the damage question names it: by name and size, or by size alone when it is face down. */
    static String damageName(CardView b) {
        CardView.CardStateView st = b.getCurrentState();
        String size = st == null ? "" : st.getPower() + "/" + st.getToughness();
        String name = st == null ? null : st.getName();
        if (b.isFaceDown() || name == null || name.isBlank()) return "the face-down " + size + " creature";
        return name + " (" + size + ")";
    }

    static String damageQuestion(String who, int left, int all, int blockers, String name, int lethal) {
        String have = left == all
                ? who + " is blocked by " + blockers + " creatures and has " + all + " damage to share out between them."
                : who + " has " + left + " of its " + all + " damage still to hand out.";
        return have + " How much goes to " + name + "? " + lethal + " is enough to destroy it.";
    }

    @Override public Map<Object, Integer> assignGenericAmount(CardView source, Map<Object, Integer> target, int amount, boolean atLeastOne, String label) {
        Map<Object, Integer> m = new LinkedHashMap<>();
        boolean first = true;
        for (Object k : target.keySet()) { m.put(k, first ? amount : 0); first = false; }
        return m;
    }

    @Override public void message(String msg, String title) {
        // Being told what somebody chose (a creature type for Herald's Horn, a colour, a number) is
        // news, not a question: it goes in the log, and the card itself says it when pointed at.
        boolean news = StackWalker.getInstance().walk(frames -> frames.limit(8).anyMatch(f -> f.getMethodName().equals("notifyOfValue")));
        if (news) {
            try {
                if (getGameController() instanceof forge.player.PlayerControllerHuman human) RevealWords.news(human.getGame(), msg, title);
            } catch (RuntimeException e) { /* the log is a courtesy */ }
            return;
        }
        if (yield != View.AutoPass.OFF) {
            // Passing ahead: any other notice goes in the log too, with nothing to click.
            try {
                if (getGameController() instanceof forge.player.PlayerControllerHuman human) RevealWords.news(human.getGame(), msg, "");
            } catch (RuntimeException e) { /* the log is a courtesy */ }
            return;
        }
        ask(PromptKind.CONFIRM, msg, List.of(new Choice("OK", null, null, null)), 1, 1);
    }

    @Override public void showErrorDialog(String msg, String title) { message(msg, title); }

    // ---- state changes: republish a snapshot ---------------------------------------------------

    /** Run once when the engine has created the game but not yet dealt the decks out. */
    volatile Runnable beforeStart;

    @Override public void openView(TrackableCollection<PlayerView> myPlayers) {
        Runnable hook = beforeStart;
        if (hook != null) { beforeStart = null; hook.run(); }
        if (myPlayers != null && !myPlayers.isEmpty()) me = myPlayers.get(0);
        publish(null);
    }

    @Override public void finishGame() { finished = true; publish(null); }
    @Override public void updatePhase(boolean saveState) { refresh(); }
    @Override public void updateTurn(PlayerView player) { refresh(); }
    @Override public void updateStack() { refresh(); }
    @Override public void updateZones(Iterable<PlayerZoneUpdate> zonesToUpdate) { refresh(); }
    @Override public void updateCards(Iterable<CardView> cards) { refresh(); }
    @Override public void updateLives(Iterable<PlayerView> livesUpdate) { refresh(); }
    @Override public void updateManaPool(Iterable<PlayerView> manaPoolUpdate) { refresh(); }
    @Override public void showCombat() { refresh(); }

    // ---- not needed by a client that redraws from snapshots -----------------------------------

    @Override protected void updateCurrentPlayer(PlayerView player) {}
    @Override public void flashIncorrectAction() {}
    @Override public void alertUser() {}
    @Override public void setPanelSelection(CardView hostCard) {}
    @Override public void setCard(CardView card) {}
    @Override public void setPlayerAvatar(LobbyPlayer player, IHasIcon ihi) {}
    @Override public boolean isUiSetToSkipPhase(PlayerView playerTurn, PhaseType phase) { return false; }
}
