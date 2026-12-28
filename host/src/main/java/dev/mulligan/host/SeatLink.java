package dev.mulligan.host;

import dev.mulligan.protocol.View;

import java.util.List;

/**
 * What one seat's client needs from a game host, in process. It carries exactly what the
 * wire protocol carries (snapshots, prompts, answers), so putting a network transport
 * behind this interface later does not change the client.
 */
public interface SeatLink {

    /**
     * @param revision increases on every change; clients redraw when it moves
     * @param prompt   the decision this seat owes, or null when it is not this seat's move
     * @param log      most recent game log lines, oldest first
     * @param result    who won, once {@code finished}
     * @param seatNames player names by seat
     */
    record TableUpdate(long revision, View.Game game, View.Prompt prompt, List<String> log,
                       boolean finished, String result, List<String> seatNames) {}

    /** Latest state. Never null once the game has started; immutable. */
    TableUpdate latest();

    /**
     * Answers the current prompt. Answers that do not fit the prompt (wrong id, wrong count,
     * bad index) are ignored: the client is never trusted.
     *
     * @return true if the answer was accepted
     */
    boolean respond(long promptId, List<Integer> chosen);

    /** Text-rendering data for a card key seen in a view, or null if unknown. */
    View.CardInfo card(String cardKey);

    void concedeGame();

    /**
     * Leaves the table for good: concedes, and tells the table this player is no longer there.
     * A game that every human has left is ended.
     */
    default void leaveGame() { concedeGame(); }

    /** Pass for me, without asking, until the end of this turn or until my next turn; OFF takes it back. */
    default void setAutoPass(View.AutoPass mode) {}

    /** The steps I want to be stopped in ("seat:STEP", see {@link dev.mulligan.protocol.Stops}). Replaces the earlier set. */
    default void setStops(List<String> stops) {}
}
