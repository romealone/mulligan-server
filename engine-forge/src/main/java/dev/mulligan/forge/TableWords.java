package dev.mulligan.forge;

/**
 * What the table says to a player who has to do something, in the words players use across a
 * real table: "go to combat", "no response", "pass turn". No engine types here, so every line
 * can be checked without starting a game.
 */
public final class TableWords {
    private TableWords() {}

    /** What is said, and what the button that moves the game on is called. */
    public record Move(String text, String pass) {}

    public static final String PASS_TURN = "Pass turn";                       // my turn: skip the rest of it
    public static final String PASS_THIS_TURN = "Pass for this turn";         // someone else's turn: skip the rest of it
    public static final String PASS_TO_MINE = "Pass until my next turn";
    public static final String PASS_TO_MINE_SHORT = "Pass until my turn";
    /** Starts the label of a card that can only be tapped for mana just now; the table does not light these up. */
    /** In front of the name of something already chosen in a pick-several question; clicking it again takes it back out. */
    static final String SELECTED = "Selected: ";
    /** Followed by a player's name. */
    static final String ATTACK_ALL_AT = "Attack with all: ";
    public static final String TAP_FOR_MANA = "Tap for mana: ";
    /** A prompt that starts with this first says why the last thing tried was not allowed; that part ends at {@link #REFUSED_END} and the table shows it in red. */
    public static final String REFUSED = "Not allowed: ";
    public static final String REFUSED_END = " || ";
    /** Starts the label of a card tapped for mana that is still floating: clicking it untaps it and takes the mana back. */
    public static final String TAKE_BACK_MANA = "Take back mana: ";

    /**
     * A player has priority: they may act, or pass.
     *
     * @param phase       the engine's name for the step (MAIN1, COMBAT_BEGIN, END_OF_TURN ...)
     * @param myTurn      whether it is this player's turn
     * @param turnPlayer  whose turn it is, for "Alex's end step"
     * @param stackCard   the name of the top thing on the stack, or null when the stack is empty
     * @param stackMine   whether this player put it there
     * @param stackOwner  who did, when not
     */
    public static Move priority(String phase, boolean myTurn, String turnPlayer, String stackCard, boolean stackMine, String stackOwner) {
        if (stackCard != null) {
            if (stackMine) return new Move("Your " + stackCard + " is waiting to resolve. Add something on top of it, or let it resolve.", "Let it resolve");
            String whose = stackOwner == null || stackOwner.isBlank() ? "An opponent's " : possessive(stackOwner) + " ";
            return new Move(whose + stackCard + " is about to resolve. Respond to it, or let it happen.", "No response");
        }
        String p = phase == null ? "" : phase;
        if (myTurn) {
            switch (p) {
                case "UPKEEP": return new Move("Your upkeep. Do something now, or move on to your draw.", "Go to draw");
                case "DRAW": return new Move("You have drawn for the turn. Do something now, or move on to your main phase.", "Go to main phase");
                case "MAIN1": return new Move("Your main phase. Play a land, cast spells, or go to combat.", "Go to combat");
                case "COMBAT_BEGIN": return new Move("Beginning of combat. Last chance to do something before you choose attackers.", "Choose attackers");
                case "COMBAT_DECLARE_ATTACKERS": return new Move("Your attackers are declared. Do something now, or let blockers be chosen.", "Go to blocks");
                case "COMBAT_DECLARE_BLOCKERS": return new Move("Blockers are declared. Do something now, or go to damage.", "Go to damage");
                case "COMBAT_FIRST_STRIKE_DAMAGE": return new Move("First-strike damage has been dealt. Do something now, or go to regular damage.", "Go to damage");
                case "COMBAT_DAMAGE": return new Move("Combat damage has been dealt. Do something now, or finish combat.", "Finish combat");
                case "COMBAT_END": return new Move("End of combat. Do something now, or go to your second main phase.", "Go to second main");
                case "MAIN2": return new Move("Your second main phase. Play a land or cast spells, or go to your end step.", "Go to end step");
                case "END_OF_TURN": return new Move("Your end step. Last chance to do something before your turn ends.", "End turn");
                default: return new Move("Your turn. Do something now, or move on.", "Continue");
            }
        }
        String who = turnPlayer == null || turnPlayer.isBlank() ? "Opponent's" : possessive(turnPlayer);
        String name = turnPlayer == null || turnPlayer.isBlank() ? "Your opponent" : turnPlayer;
        switch (p) {
            case "UPKEEP": return new Move(who + " upkeep. Do something now, or pass.", "Pass");
            case "DRAW": return new Move(who + " draw step. Do something now, or pass.", "Pass");
            case "MAIN1": return new Move(who + " main phase. Do something now, or pass.", "Pass");
            case "COMBAT_BEGIN": return new Move(name + " is going to combat. Last chance to do something before attackers are chosen.", "Pass");
            case "COMBAT_DECLARE_ATTACKERS": return new Move(name + " has attacked. Do something before blocks, or pass.", "Pass");
            case "COMBAT_DECLARE_BLOCKERS": return new Move("Blockers are declared. Do something before damage, or pass.", "Pass");
            case "COMBAT_FIRST_STRIKE_DAMAGE":
            case "COMBAT_DAMAGE": return new Move("Combat damage has been dealt. Do something now, or pass.", "Pass");
            case "COMBAT_END": return new Move("End of " + who + " combat. Do something now, or pass.", "Pass");
            case "MAIN2": return new Move(who + " second main phase. Do something now, or pass.", "Pass");
            case "END_OF_TURN": return new Move(who + " end step. Last chance to do something before the next turn.", "Pass");
            default: return new Move(who + " turn. Do something now, or pass.", "Pass");
        }
    }

    /** Choosing attackers. {@code chooseWho}: there is more than one player or planeswalker that could be attacked. */
    public static Move attackers(int attacking, boolean chooseWho) {
        String how = chooseWho
                ? "Click a creature, then the name of the player (or the planeswalker) it attacks. Click an attacker again to take it back."
                : "Click each creature you want to attack with. Click one again to take it back.";
        return new Move("Choose your attackers. " + how, attacking == 0 ? "No attacks" : attacking == 1 ? "Attack with 1 creature" : "Attack with " + attacking + " creatures");
    }

    /** Choosing blockers. */
    public static Move blockers(int blocking) {
        return new Move("You are being attacked. To block, click one of your creatures, then the attacker it blocks. The same two again undoes it.",
                blocking == 0 ? "No blocks" : blocking == 1 ? "Block with 1 creature" : "Block with " + blocking + " creatures");
    }

    /** Floating mana in words: "2 green and 1 colourless". Empty when there is none. */
    public static String pool(java.util.Map<String, Integer> pool) {
        String[][] names = {{"W", "white"}, {"U", "blue"}, {"B", "black"}, {"R", "red"}, {"G", "green"}, {"C", "colourless"}};
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (String[] n : names) { Integer k = pool.get(n[0]); if (k != null && k > 0) parts.add(k + " " + n[1]); }
        if (parts.isEmpty()) return "";
        if (parts.size() == 1) return parts.get(0);
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
    }

    static String possessive(String name) {
        return name.equalsIgnoreCase("you") ? "Your" : name.endsWith("s") ? name + "'" : name + "'s";
    }
}
