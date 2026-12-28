package dev.mulligan.forge;

import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.game.ability.ApiType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Says what happened when cards are shown to the table, the way a player would:
 * "Alex used Cultivate and searched their library for Swamp and Forest."
 *
 * <p>The engine's own title for such a list is "Looking at cards in Alex's library", which says
 * neither which card caused it nor what was done. And when a library is searched without showing
 * what was found, the engine says nothing at all; then the log gets
 * "Alex used Demonic Tutor and searched their library."
 */
public final class RevealWords {
    private RevealWords() { }

    /** Spells and abilities whose result has already been put in the log, per game. */
    private static final Map<Game, Set<Integer>> said = Collections.synchronizedMap(new WeakHashMap<>());

    /** True if the engine's title is one of its general ones, which we replace; a card's own wording is kept. */
    static boolean general(String title) {
        if (title == null || title.isBlank()) return true;
        String t = title.toLowerCase(java.util.Locale.ROOT);
        return t.startsWith("looking at cards in") || t.contains(" - looking at cards") || t.startsWith("revealed cards in")
                || t.startsWith("looking at cards from");
    }

    /** True if this spell or ability, or a part of it, looks through a library for cards. */
    static boolean searches(SpellAbility sa) {
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.getApi() != ApiType.ChangeZone && part.getApi() != ApiType.ChangeZoneAll) continue;
            String from = part.getParamOrDefault("Origin", "");
            if (from.contains("Library") && part.hasParam("ChangeType")) return true;
        }
        return false;
    }

    /** "Swamp and Forest", "2× Swamp, Forest and Island"; for a long list, how many. */
    static String list(List<String> names) {
        Map<String, Integer> counted = new LinkedHashMap<>();
        for (String n : names) counted.merge(n, 1, Integer::sum);
        if (names.size() > 8) return names.size() + " cards";
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counted.entrySet()) parts.add(e.getValue() > 1 ? e.getValue() + "\u00d7 " + e.getKey() : e.getKey());
        if (parts.isEmpty()) return "nothing";
        if (parts.size() == 1) return parts.get(0);
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
    }

    /**
     * The sentence for a list of cards shown to a player, or the engine's title unchanged when
     * it is a card's own wording or nothing is resolving.
     *
     * @param viewer the player reading it, so that their own actions read "You used ..."
     */
    public static String say(String title, List<String> names, Game game, Player viewer) {
        if (game == null || !general(title)) return title;
        SpellAbility sa = game.getStack().peekAbility();
        if (sa == null || sa.getHostCard() == null || sa.getActivatingPlayer() == null) return title;
        Player by = sa.getActivatingPlayer();
        boolean me = viewer != null && by == viewer;
        String who = me ? "You" : by.getName();
        String card = sa.getHostCard().getName();
        String text = searches(sa)
                ? who + " used " + card + " and searched " + (me ? "your" : "their") + " library for " + list(names) + "."
                : who + " used " + card + " and revealed " + list(names) + ".";
        // Into the log once, in the words everyone reads (with the name, not "You").
        Set<Integer> done = said.computeIfAbsent(game, g -> Collections.synchronizedSet(new java.util.HashSet<>()));
        if (done.add(sa.getId())) {
            String forAll = searches(sa)
                    ? by.getName() + " used " + card + " and searched their library for " + list(names) + "."
                    : by.getName() + " used " + card + " and revealed " + list(names) + ".";
            game.getGameLog().add(GameLogEntryType.INFORMATION, forAll);
        }
        return text;
    }

    /** Listens for spells finishing: a library search that showed nothing to the table still gets a line in the log. */
    public static final class Watcher {
        private final Game game;
        public Watcher(Game game) { this.game = game; }

        @com.google.common.eventbus.Subscribe
        public void on(forge.game.event.GameEventSpellResolved event) {
            try {
                if (event.hasFizzled()) return;
                SpellAbility sa = game.getStack().peekAbility();
                if (sa == null || event.spell() == null || sa.getId() != event.spell().getId()) return;
                if (!searches(sa) || sa.getHostCard() == null || sa.getActivatingPlayer() == null) return;
                Set<Integer> done = said.computeIfAbsent(game, g -> Collections.synchronizedSet(new java.util.HashSet<>()));
                if (!done.add(sa.getId())) return;               // what was found has been said already
                game.getGameLog().add(GameLogEntryType.INFORMATION,
                        sa.getActivatingPlayer().getName() + " used " + sa.getHostCard().getName() + " and searched their library.");
            } catch (RuntimeException e) {
                // words for the log must never get in the way of the game
            }
        }
    }
}
