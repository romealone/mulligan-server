package dev.mulligan.forge;

/**
 * A question must not be wiped off the screen by a picture of the table that another thread
 * started making just before the question was asked. Pictures are made slow here (and the game
 * thread a moment late to its questions) so that the two overlap all the time; then an ordinary
 * game is played. With the fault, the game stops at the first question that is lost: the engine
 * waits for an answer and the player has nothing to click. Run with
 * -Dmulligan.test.unguardedRefresh=true to see the fault as it was.
 */
public final class LostQuestionCheck {
    public static void main(String[] args) throws Exception {
        ForgeSeat.testSlowRefreshMillis = 30;
        TriggerOrderCheck.main(args);
    }
}
