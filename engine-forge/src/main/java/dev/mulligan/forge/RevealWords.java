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
    /** The card whose spell or ability is doing the revealing right now, or null when nothing is on the stack. */
    static forge.game.card.Card source(Game game) {
        try {
            if (game == null || game.getStack().isEmpty()) return null;
            forge.game.spellability.SpellAbility sa = game.getStack().peekAbility();
            return sa == null ? null : sa.getHostCard();
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static String say(String title, List<String> names, Game game, Player viewer) {
        String named = fromWhom(title, names);          // "Card: Revealing cards from Alex's library": whose cards, and which card asked
        if (named != null) return named;
        if (game == null || !general(title)) return title;
        SpellAbility sa = game.getStack().isEmpty() ? null : game.getStack().peekAbility();      // nothing resolving: a land being played, say
        if (sa == null || sa.getHostCard() == null || sa.getActivatingPlayer() == null) return plain(title, names);
        Player by = sa.getActivatingPlayer();
        boolean me = viewer != null && by == viewer;
        String who = me ? "You" : by.getName();
        String card = sa.getHostCard().getName();
        String text = searches(sa)
                ? who + " used " + card + " and searched " + (me ? "your" : "their") + " library for " + list(names) + "."
                : who + " used " + card + " and revealed " + list(names) + ".";
        return text;
    }

    /** The last piece of news put in each game's log, so that two people at one table do not each add it. */
    private static final Map<Game, String> lastNews = Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Puts what a player chose into the log, once: "Alex picked Dog (Herald's Horn)".
     *
     * @param card the engine's name for the card it is about, possibly with its number in brackets, or empty
     */
    public static void news(Game game, String message, String card) {
        if (game == null || message == null || message.isBlank()) return;
        String about = card == null ? "" : card.replaceAll("\\s*\\(\\d+\\)\\s*$", "").trim();
        String line = ViewMapper.clean(message) + (about.isEmpty() || message.contains(about) ? "" : " (" + about + ")");
        String key = game.getPhaseHandler().getTurn() + "|" + line;
        if (key.equals(lastNews.put(game, key))) return;
        game.getGameLog().add(GameLogEntryType.INFORMATION, line);
    }

    private static final java.util.regex.Pattern REVEALING =
            java.util.regex.Pattern.compile("(?i)^(?:(.+?)\\s*(?: - |: )\\s*)?revealing cards from (your|.+?(?:'s|')) (\\w+)\\s*$");

    /**
     * "Alex revealed Sol Ring from their library (Ambassador K'Ehleyr)." for the engine's
     * "Ambassador K'Ehleyr: Revealing cards from Alex's library"; null if the title is not of that kind.
     */
    static String fromWhom(String title, List<String> names) {
        if (title == null) return null;
        java.util.regex.Matcher m = REVEALING.matcher(title.trim());
        if (!m.matches()) return null;
        String card = m.group(1) == null ? "" : m.group(1).replaceAll("\\s*\\(\\d+\\)\\s*$", "").trim();
        String who = m.group(2).replaceAll("(?:'s|')$", ""), zone = m.group(3).toLowerCase(java.util.Locale.ROOT);
        boolean me = who.equalsIgnoreCase("your") || who.equalsIgnoreCase("you");
        return (me ? "You" : who) + " revealed " + list(names) + " from " + (me ? "your " : "their ") + zone + (card.isEmpty() ? "." : " (" + card + ").");
    }

    private static final java.util.regex.Pattern WHOSE = java.util.regex.Pattern.compile("(?i)^.*?looking at cards (?:in|from) (.+?)(?:'s|') (\\w+)\\s*$");

    /**
     * With nothing resolving to name as the cause: "Alex revealed Shock and Mountain from their hand."
     * in place of "Looking at cards in Alex's hand". A title that does not fit is left as it is.
     */
    static String plain(String title, List<String> names) {
        if (title == null) return null;
        java.util.regex.Matcher mine = java.util.regex.Pattern.compile("(?i)^.*?looking at cards (?:in|from) your (\\w+)\\s*$").matcher(title.trim());
        if (mine.matches()) return "You revealed " + list(names) + " from your " + mine.group(1).toLowerCase(java.util.Locale.ROOT) + ".";
        java.util.regex.Matcher m = WHOSE.matcher(title.trim());
        if (!m.matches()) return title;
        String who = m.group(1), zone = m.group(2).toLowerCase(java.util.Locale.ROOT);
        if (who.equalsIgnoreCase("your")) return "You revealed " + list(names) + " from your " + zone + ".";
        return who + " revealed " + list(names) + " from their " + zone + ".";
    }

    /** True if what such a search finds is shown to the table: it goes onto the battlefield, or the card says to reveal it. */
    static boolean shows(SpellAbility sa) {
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.getApi() != ApiType.ChangeZone && part.getApi() != ApiType.ChangeZoneAll) continue;
            if (!part.getParamOrDefault("Origin", "").contains("Library") || part.hasParam("NoReveal")) continue;
            String to = part.getParamOrDefault("Destination", "");
            String what = part.getParamOrDefault("ChangeType", "");
            if (to.equals("Battlefield") || part.hasParam("Reveal")) return true;
            if (!to.equals("Library") && !what.isEmpty() && !what.equals("Card") && !part.hasParam("Defined")) return true;   // the engine reveals these itself
        }
        return false;
    }

    /**
     * Listens to the game and writes one line in the log for every library search, whoever
     * makes it: with the cards found when the table gets to see them, without when it does not.
     */
    public static final class Watcher {
        private final Game game;
        private final List<String> found = Collections.synchronizedList(new ArrayList<>());
        public Watcher(Game game) { this.game = game; }

        /** Cards leaving a library while a search is resolving are what it found. */
        @com.google.common.eventbus.Subscribe
        public void on(forge.game.event.GameEventCardChangeZone event) {
            try {
                if (event.from() == null || event.to() == null || event.card() == null) return;
                if (event.from().zoneType() != forge.game.zone.ZoneType.Library || event.to().zoneType() == forge.game.zone.ZoneType.Library) return;
                SpellAbility sa = game.getStack().isEmpty() ? null : game.getStack().peekAbility();
                if (sa == null || !game.getStack().isResolving() || !searches(sa)) return;
                String name = event.card().getCurrentState() == null ? null : event.card().getCurrentState().getName();
                if (name != null && !name.isEmpty()) found.add(name);
            } catch (RuntimeException e) {
                // words for the log must never get in the way of the game
            }
        }

        @com.google.common.eventbus.Subscribe
        public void on(forge.game.event.GameEventSpellResolved event) {
            try {
                List<String> names = new ArrayList<>(found);
                found.clear();
                if (event.hasFizzled()) return;
                SpellAbility sa = game.getStack().isEmpty() ? null : game.getStack().peekAbility();
                if (sa == null || event.spell() == null || sa.getId() != event.spell().getId()) return;
                if (!searches(sa) || sa.getHostCard() == null || sa.getActivatingPlayer() == null) return;
                String start = sa.getActivatingPlayer().getName() + " used " + sa.getHostCard().getName() + " and searched their library";
                game.getGameLog().add(GameLogEntryType.INFORMATION, shows(sa) && !names.isEmpty() ? start + " for " + list(names) + "." : start + ".");
            } catch (RuntimeException e) {
                // as above
            }
        }
    }
}
