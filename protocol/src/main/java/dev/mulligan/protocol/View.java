package dev.mulligan.protocol;

import java.util.List;
import java.util.Map;

/**
 * View model sent to clients. It is a projection of engine state for one viewer:
 * hidden information is removed on the host before anything is sent.
 *
 * <p>The battlefield is sent as {@link PermanentGroup}s, never as one entry per permanent.
 * Identical permanents collapse into one group with a count, so the size of a view is
 * bounded by the number of distinct things on the table, not by how many tokens exist.
 */
public final class View {
    private View() {}

    public enum Zone { LIBRARY, HAND, BATTLEFIELD, GRAVEYARD, EXILE, STACK, COMMAND }

    public enum AutoPass { OFF, UNTIL_END_OF_TURN, UNTIL_MY_NEXT_TURN, UNTIL_STACK_EMPTY }

    public record Seat(int seat, String displayName, boolean ai, String aiProfile,
                       boolean ready, boolean connected) {}

    /**
     * Everything needed to draw a card as text, keyed by {@code cardKey}. Sent once per key;
     * views and prompts then refer to cards by key only.
     *
     * @param colors letters from WUBRG, empty for colourless
     * @param stats  power/toughness or loyalty as printed, empty when the card has neither
     */
    public record CardInfo(String cardKey, String name, String manaCost, String typeLine,
                           String text, String stats, String colors, boolean land) {}

    /** A card as the viewer may see it. {@code cardKey} is null for a hidden card. */
    public record Card(long id, String cardKey, String name, boolean faceDown) {}

    /**
     * A set of permanents that are indistinguishable for display purposes.
     *
     * @param groupId   stable id for this group across deltas while its key is unchanged
     * @param count     number of permanents in the group; may be very large
     * @param sampleIds a few member ids so the client can target or inspect individuals
     * @param attackSeat        seat of the player being attacked, or -1
     * @param attackTargetGroup group id of the permanent being attacked (a planeswalker or
     *                          battle), or 0
     * @param blockedGroup      group id of the attacker this group is blocking, or 0
     */
    /**
     * In a permanent's {@code counters}, a name that starts with this is not a counter but an
     * ability something else has given it ("granted:Flying"), with the value 1. Kept with the
     * counters so that permanents that differ in what they have been given are never stacked.
     */
    public static final String GRANTED = "granted:";

    /**
     * In a permanent's {@code counters}, a name that starts with this is a note about a choice
     * made for it ("info:Chosen type: Dog"), with the value 1: shown with the large card when it
     * is pointed at, never on the card itself.
     */
    public static final String INFO = "info:";

    /**
     * A note only the player who may look at a face-down permanent is given: the card it really
     * is ("info:Face-down card: Ainok Tracker"). The words after it are that card's key, so the
     * large card can be shown when it is pointed at. An older window shows it as a plain note.
     */
    public static final String PEEK = INFO + "Face-down card: ";

    public record PermanentGroup(long groupId, int controllerSeat, String cardKey, String name,
                                 boolean token, boolean tapped, boolean summoningSick,
                                 boolean attacking, boolean blocking,
                                 int power, int toughness, int damage,
                                 Map<String, Integer> counters, long count, List<Long> sampleIds,
                                 int attackSeat, long attackTargetGroup, long blockedGroup, long attachedToGroup) {

        /** A permanent that is not attached to anything. {@code attachedToGroup} is the group id of the permanent an Aura or Equipment sits on, or 0. */
        public PermanentGroup(long groupId, int controllerSeat, String cardKey, String name,
                              boolean token, boolean tapped, boolean summoningSick,
                              boolean attacking, boolean blocking,
                              int power, int toughness, int damage,
                              Map<String, Integer> counters, long count, List<Long> sampleIds,
                              int attackSeat, long attackTargetGroup, long blockedGroup) {
            this(groupId, controllerSeat, cardKey, name, token, tapped, summoningSick, attacking, blocking, power, toughness, damage,
                    counters, count, sampleIds, attackSeat, attackTargetGroup, blockedGroup, 0);
        }
    }

    public record StackItem(long id, int controllerSeat, String cardKey, String text, List<Long> targets) {}

    public record Player(int seat, long life, int handSize, int librarySize,
                         Map<String, Integer> manaPool, Map<String, Long> counters,
                         List<Card> hand, List<Card> graveyard, List<Card> exile, List<Card> command,
                         List<PermanentGroup> battlefield, long permanentCount,
                         List<Reserve> reserves,
                         List<Commander> commanders, List<Card> libraryTop, boolean libraryTopPublic,
                         Map<String, Integer> commanderDamage) {
        /** Without commanders and with nothing known about the library's top card. */
        public Player(int seat, long life, int handSize, int librarySize,
                      Map<String, Integer> manaPool, Map<String, Long> counters,
                      List<Card> hand, List<Card> graveyard, List<Card> exile, List<Card> command,
                      List<PermanentGroup> battlefield, long permanentCount, List<Reserve> reserves) {
            this(seat, life, handSize, librarySize, manaPool, counters, hand, graveyard, exile, command,
                    battlefield, permanentCount, reserves, List.of(), List.of(), false, Map.of());
        }
        public Player withManaPool(Map<String, Integer> pool) {
            return new Player(seat, life, handSize, librarySize, pool, counters, hand, graveyard, exile, command,
                    battlefield, permanentCount, reserves, commanders, libraryTop, libraryTopPublic, commanderDamage);
        }
        public Player withBattlefield(List<PermanentGroup> groups) {
            return new Player(seat, life, handSize, librarySize, manaPool, counters, hand, graveyard, exile, command,
                    groups, permanentCount, reserves, commanders, libraryTop, libraryTopPublic, commanderDamage);
        }
    }

    /**
     * A player's commander, wherever it is now.
     *
     * @param casts how often it has been cast from the command zone (each adds two to its cost)
     * @param zone  where it is: Command, Battlefield, Graveyard, Exile, Hand, Library or Stack
     */
    public record Commander(long id, String cardKey, String name, int casts, String zone) {}

    /**
     * Tokens that exceeded the table's object limit and wait off the battlefield. Drawn as
     * one extra stack next to the real tokens of the same kind.
     */
    public record Reserve(String cardKey, String name, long count) {}

    /** {@code autoPass}: what the viewer has asked the table to pass for them; OFF when nothing. */
    public record Game(int viewerSeat, int turn, int activeSeat, int prioritySeat,
                       String phase, List<Player> players, List<StackItem> stack, AutoPass autoPass) {
        public Game(int viewerSeat, int turn, int activeSeat, int prioritySeat,
                    String phase, List<Player> players, List<StackItem> stack) {
            this(viewerSeat, turn, activeSeat, prioritySeat, phase, players, stack, AutoPass.OFF);
        }
        public Game withAutoPass(AutoPass mode) {
            return new Game(viewerSeat, turn, activeSeat, prioritySeat, phase, players, stack, mode == null ? AutoPass.OFF : mode);
        }
    }

    /** One change inside a delta. Kept coarse on purpose: replace a small piece wholesale. */
    public sealed interface Change {
        record TurnState(int turn, int activeSeat, int prioritySeat, String phase) implements Change {}
        record PlayerStats(int seat, long life, int handSize, int librarySize,
                           Map<String, Integer> manaPool, Map<String, Long> counters) implements Change {}
        record ZoneCards(int seat, Zone zone, List<Card> cards) implements Change {}
        record GroupUpsert(PermanentGroup group) implements Change {}
        record GroupRemoved(long groupId) implements Change {}
        record StackReplaced(List<StackItem> stack) implements Change {}
    }

    public enum PromptKind {
        MULLIGAN, PRIORITY, CHOOSE_CARDS, CHOOSE_TARGETS, CHOOSE_OPTION, CHOOSE_NUMBER,
        ORDER, DECLARE_ATTACKERS, DECLARE_BLOCKERS, PAY_COST, CONFIRM,
        /** Something to read, not to answer: revealed cards, a list of names. The choices are the lines; the answer is empty. */
        SHOW
    }

    /** One selectable thing in a prompt: an action, a card, a group, a player or a label. */
    public record Choice(String label, Long objectId, Long groupId, Integer seat) {}

    /**
     * A decision the engine is waiting on. Every engine decision is mapped onto one of a
     * small number of prompt kinds so the client needs only a handful of input widgets.
     */
    public record Prompt(long promptId, int seat, PromptKind kind, String text,
                         List<Choice> choices, int min, int max,
                         long numberMin, long numberMax, long timeoutMillis) {}

    /** Cosmetic events for the log and for the (budgeted) animations. */
    public record GameEvent(Kind kind, int seat, String cardKey, String text, long count,
                            List<Long> sourceIds, List<Long> targetIds) {
        public enum Kind {
            CARD_PLAYED, TOKENS_CREATED, ATTACK_DECLARED, BLOCK_DECLARED, DAMAGE_DEALT,
            PERMANENTS_DESTROYED, LIFE_CHANGED, CARD_DRAWN, LIMIT_REACHED, LOG
        }
    }
}
