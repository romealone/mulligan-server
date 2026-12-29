package dev.mulligan.forge;

import dev.mulligan.engineapi.PermanentGrouper;
import dev.mulligan.engineapi.PermanentGrouper.PermanentState;
import dev.mulligan.protocol.View;
import forge.card.ColorSet;
import forge.game.GameLogEntry;
import forge.game.GameView;
import forge.game.card.CardView;
import forge.game.card.CardView.CardStateView;
import forge.game.player.PlayerView;
import forge.game.spellability.StackItemView;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Turns Forge's view objects into protocol views for one viewer: hidden cards are left out,
 * permanents are grouped, and text-rendering data is collected per card key.
 */
final class ViewMapper {
    /** True while the running game is a shared-deck (Dandan) game. One game runs per process at a time. */
    static volatile boolean sharedDeck;

    private final Map<String, View.CardInfo> cards = new ConcurrentHashMap<>();
    /** Permanent id to group id for the most recent mapping. Replaced wholesale each time. */
    private volatile Map<Long, Long> idToGroup = Map.of();

    View.CardInfo card(String key) { return key == null ? null : cards.get(key); }

    /**
     * Lets this player look a card up by name from now on: for a card that has just been shown
     * to them, such as one an opponent revealed from their hand, which the table would
     * otherwise know nothing about.
     */
    void learn(String name) {
        if (name == null || name.isEmpty() || cards.containsKey(name)) return;
        try {
            View.CardInfo info = ForgeCatalog.info(name);
            if (info != null) cards.putIfAbsent(name, info);
        } catch (RuntimeException e) {
            // not a card the catalogue knows (a token, say): it stays a plain name
        }
    }

    Long groupOf(long permanentId) { return idToGroup.get(permanentId); }

    /** The counters on a permanent by name ("Loyalty", "P1P1"...), so the table can show a planeswalker's loyalty. */
    private static Map<String, Integer> counters(CardView cv) {
        com.google.common.collect.Multiset<forge.game.card.CounterType> all = cv.getCounters();
        Map<String, Integer> out = new java.util.TreeMap<>();
        if (all != null) for (com.google.common.collect.Multiset.Entry<forge.game.card.CounterType> e : all.entrySet()) {
            if (e.getElement() != null && e.getCount() > 0) out.put(String.valueOf(e.getElement().getName()), e.getCount());
        }
        for (String ability : granted(cv)) out.put(View.GRANTED + ability, 1);
        for (String note : chosen(cv)) out.put(View.INFO + note, 1);
        return out.isEmpty() ? Map.of() : out;
    }

    /**
     * What was chosen for a permanent as it entered or since: the creature type for Herald's Horn,
     * the colour for a Painter's Servant, a named card, a player, a number, a mode. One short line each.
     */
    private static List<String> chosen(CardView cv) {
        List<String> out = new ArrayList<>();
        try {
            if (cv.isFaceDown()) return out;
            String type = cv.getChosenType(), type2 = cv.getChosenType2();
            if (type != null && !type.isBlank()) out.add("Chosen type: " + type + (type2 != null && !type2.isBlank() ? " and " + type2 : ""));
            List<String> colors = cv.getChosenColors();
            if (colors != null && !colors.isEmpty()) out.add("Chosen colour: " + String.join(", ", colors));
            List<String> named = cv.getNamedCard();
            if (named != null && !named.isEmpty()) out.add("Named card: " + String.join(", ", named));
            PlayerView who = cv.getChosenPlayer();
            if (who != null) out.add("Chosen player: " + who.getName());
            String number = cv.getChosenNumber();
            if (number != null && !number.isBlank()) out.add("Chosen number: " + number);
            String mode = cv.getChosenMode();
            if (mode != null && !mode.isBlank()) out.add("Chosen mode: " + clean(mode));
            if (cv.getChosenDirection() != null) out.add("Chosen direction: " + String.valueOf(cv.getChosenDirection()).toLowerCase(java.util.Locale.ROOT));
            if (cv.getChosenEvenOdd() != null) out.add("Chosen: " + String.valueOf(cv.getChosenEvenOdd()).toLowerCase(java.util.Locale.ROOT));
            if (cv.getChosenCards() != null && !cv.getChosenCards().isEmpty()) {
                List<String> names = new ArrayList<>();
                for (CardView c : cv.getChosenCards()) if (c.getCurrentState() != null && c.getCurrentState().getName() != null && !c.getCurrentState().getName().isEmpty()) names.add(c.getCurrentState().getName());
                if (!names.isEmpty()) out.add("Chosen card: " + String.join(", ", names));
            }
        } catch (RuntimeException e) {
            // a note is a courtesy: never worth failing a whole snapshot for
        }
        for (int i = 0; i < out.size(); i++) if (out.get(i).length() > 90) out.set(i, out.get(i).substring(0, 88) + "\u2026");
        return out;
    }

    /** The abilities the table marks on a card when something else has given them to it. */
    private static final forge.game.keyword.Keyword[] MARKED = {
            forge.game.keyword.Keyword.FLYING, forge.game.keyword.Keyword.FIRST_STRIKE, forge.game.keyword.Keyword.DOUBLE_STRIKE,
            forge.game.keyword.Keyword.DEATHTOUCH, forge.game.keyword.Keyword.LIFELINK, forge.game.keyword.Keyword.TRAMPLE,
            forge.game.keyword.Keyword.VIGILANCE, forge.game.keyword.Keyword.REACH, forge.game.keyword.Keyword.MENACE,
            forge.game.keyword.Keyword.HASTE, forge.game.keyword.Keyword.HEXPROOF, forge.game.keyword.Keyword.INDESTRUCTIBLE,
            forge.game.keyword.Keyword.DEFENDER, forge.game.keyword.Keyword.SHROUD, forge.game.keyword.Keyword.INFECT};
    private static final Map<String, java.util.Set<String>> PRINTED_ABILITIES = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Abilities a permanent has now that are not printed on it: flying from an Aura, trample from
     * an anthem, haste until end of turn. Tokens and face-down cards are left out, since there is
     * no printed card to compare them with.
     */
    private static List<String> granted(CardView cv) {
        try {
            if (cv.isToken() || cv.isFaceDown() || cv.getCurrentState() == null) return List.of();
            String name = cv.getCurrentState().getName();
            if (name == null || name.isEmpty()) return List.of();
            java.util.Set<String> printed = PRINTED_ABILITIES.computeIfAbsent(name, n -> {
                java.util.Set<String> words = new java.util.HashSet<>();
                forge.item.PaperCard pc = forge.model.FModel.getMagicDb().getCommonCards().getCard(n);
                if (pc == null) return java.util.Set.of("?");                 // not a card we can look up: mark nothing
                if (pc.getRules().getMainPart().getKeywords() != null)
                    for (String k : pc.getRules().getMainPart().getKeywords()) words.add(k.toLowerCase(java.util.Locale.ROOT).replaceAll("[:\\s].*$", ""));
                return words;
            });
            if (printed.contains("?")) return List.of();
            List<String> out = new ArrayList<>();
            for (forge.game.keyword.Keyword k : MARKED) {
                if (!cv.getCurrentState().hasKeyword(k)) continue;
                String word = k.toString();
                if (!printed.contains(word.toLowerCase(java.util.Locale.ROOT).replaceAll("\\s.*$", ""))) out.add(word);
            }
            return out;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    static String clean(String s) { return s == null ? "" : s.replaceAll("\\s+", " ").trim(); }

    /**
     * Power and toughness as printed on the card (star over star for Lord of Extinction), not as they stand now.
     * The table compares the live numbers with this to decide whether the card needs a number written on it,
     * so a card whose printed value is a star always gets one.
     */
    static String printedStats(String name, String fallback) {
        try {
            forge.card.ICardFace face = forge.StaticData.instance().getCommonCards().getFaceByName(name);
            if (face != null && face.getPower() != null && face.getToughness() != null)
                return face.getPower() + "/" + face.getToughness();
        } catch (RuntimeException e) {
            // an unknown name: fall through to what the game shows now
        }
        return fallback;
    }

    /** Registers text data for a card and returns its key, or null for a hidden card. */
    String key(CardView cv) {
        if (cv == null) return null;
        CardStateView st = cv.getCurrentState();
        if (st == null || st.getName() == null || st.getName().isEmpty() || cv.isFaceDown()) return null;
        return key(cv, st);
    }

    /**
     * What a face-down permanent really is, for a player the rules let look at it (its controller,
     * as a rule), or null. Everyone else is told nothing.
     */
    String peekKey(CardView cv, PlayerView viewer) {
        try {
            if (cv == null || viewer == null || !cv.isFaceDown() || cv.isToken() || !cv.canFaceDownBeShownTo(viewer)) return null;
            CardStateView st = cv.getAlternateState();
            if (st == null || st.getName() == null || st.getName().isEmpty()) return null;
            return key(cv, st);
        } catch (RuntimeException e) {
            return null;        // a courtesy: never worth failing a whole snapshot for
        }
    }

    private String key(CardView cv, CardStateView st) {
        String stats = st.isCreature() ? st.getPower() + "/" + st.getToughness()
                : st.isPlaneswalker() && st.getLoyalty() != null ? st.getLoyalty() : "";
        String key = cv.isToken() ? "token:" + st.getName() + ":" + stats : st.getName();
        if (!cv.isToken() && st.isCreature() && !cards.containsKey(key)) stats = printedStats(st.getName(), stats);
        if (!cards.containsKey(key)) {
            StringBuilder colors = new StringBuilder();
            ColorSet cs = st.getColors();
            if (cs != null) {
                if (cs.hasWhite()) colors.append('W');
                if (cs.hasBlue()) colors.append('U');
                if (cs.hasBlack()) colors.append('B');
                if (cs.hasRed()) colors.append('R');
                if (cs.hasGreen()) colors.append('G');
            }
            String text = st.getOracleText();
            if (text == null || text.isBlank()) text = st.getAbilityText();
            String cost = st.getManaCost() == null || st.isLand() ? "" : st.getManaCost().getSimpleString();
            if (cost != null) cost = cost.replace("{", "").replace("}", "");
            // Printed stats for the info card; the live values travel with each group.
            cards.put(key, new View.CardInfo(key, st.getName(), cost == null ? "" : cost,
                    String.valueOf(st.getType()), text == null ? "" : text.replace("\\n", "\n"), stats,
                    colors.toString(), st.isLand()));
        }
        return key;
    }

    private View.Card card(CardView cv) {
        String key = key(cv);
        return new View.Card(cv.getId(), key, key == null ? "" : cv.getCurrentState().getName(), key == null);
    }

    /** The counters a player has: poison, experience, energy and whatever else, by name. */
    private static Map<String, Long> playerCounters(PlayerView p) {
        com.google.common.collect.Multiset<forge.game.card.CounterType> all = p.getCounters();
        if (all == null || all.isEmpty()) return Map.of();
        Map<String, Long> out = new java.util.TreeMap<>();
        for (com.google.common.collect.Multiset.Entry<forge.game.card.CounterType> e : all.entrySet()) {
            if (e.getElement() != null && e.getCount() > 0) out.put(String.valueOf(e.getElement().getName()), (long) e.getCount());
        }
        return out;
    }

    /** Combat damage this player has taken from each commander at the table, by that commander's name; 21 from one loses the game. */
    private static Map<String, Integer> commanderDamage(PlayerView p, GameView gv) {
        Map<String, Integer> out = new java.util.LinkedHashMap<>();
        for (PlayerView each : gv.getPlayers()) {
            if (each.getCommanders() == null) continue;
            for (CardView c : each.getCommanders()) {
                int damage = p.getCommanderDamage(c);
                if (damage <= 0 || c.getCurrentState() == null) continue;
                out.merge(String.valueOf(c.getCurrentState().getName()), damage, Integer::sum);
            }
        }
        return out;
    }

    /** A player's commanders with how often each was cast and where it is now. Everyone may know all of this. */
    private List<View.Commander> commanders(PlayerView p, GameView gv) {
        List<View.Commander> out = new ArrayList<>();
        if (p.getCommanders() == null) return out;
        for (CardView c : p.getCommanders()) {
            String key = key(c);
            String name = c.getCurrentState() == null || c.getCurrentState().getName() == null || c.getCurrentState().getName().isEmpty()
                    ? "Commander" : c.getCurrentState().getName();
            String zone = whereIs(c.getId(), gv);
            out.add(new View.Commander(c.getId(), key, name, p.getCommanderCast(c), zone));
        }
        return out;
    }

    /**
     * Which zone a card is in, found by looking through the zones themselves: the engine's own
     * note on a commander's card is not kept up to date as it moves.
     */
    private static String whereIs(int id, GameView gv) {
        for (PlayerView each : gv.getPlayers()) {
            if (holds(each.getCommand(), id)) return "Command";
            if (holds(each.getBattlefield(), id)) return "Battlefield";
            if (holds(each.getGraveyard(), id)) return "Graveyard";
            if (holds(each.getCards(ZoneType.Exile), id)) return "Exile";
            if (holds(each.getHand(), id)) return "Hand";
            if (holds(each.getLibrary(), id)) return "Library";
        }
        if (gv.getStack() != null) for (StackItemView si : gv.getStack())
            if (si.getSourceCard() != null && si.getSourceCard().getId() == id) return "Stack";
        return "";
    }

    private static boolean holds(Iterable<CardView> cards, int id) {
        if (cards != null) for (CardView c : cards) if (c.getId() == id) return true;
        return false;
    }

    private static CardView topOfLibrary(PlayerView p) {
        forge.util.collect.FCollectionView<CardView> library = p.getLibrary();
        return library == null || library.isEmpty() ? null : library.getFirst();
    }

    /** The top card of a library, when the rules let this viewer see it (revealed to all, or theirs to look at). */
    private List<View.Card> libraryTop(PlayerView p, PlayerView viewer) {
        CardView top = topOfLibrary(p);
        if (top == null || viewer == null || !top.mayPlayerLook(viewer) || key(top) == null) return List.of();
        return List.of(card(top));
    }

    /** True when every player may see that top card: it is played revealed. */
    private static boolean libraryTopPublic(PlayerView p, GameView gv) {
        CardView top = topOfLibrary(p);
        if (top == null) return false;
        for (PlayerView each : gv.getPlayers()) if (!each.getHasLost() && !top.mayPlayerLook(each)) return false;
        return true;
    }

    private List<View.Card> cards(Iterable<CardView> views) {
        List<View.Card> out = new ArrayList<>();
        if (views != null) for (CardView cv : views) out.add(card(cv));
        return out;
    }

    static int seatOf(GameView gv, PlayerView p) {
        if (p == null) return -1;
        int i = 0;
        for (PlayerView q : gv.getPlayers()) { if (q == p || q.getId() == p.getId()) return i; i++; }
        return -1;
    }

    View.Game map(GameView gv, PlayerView viewer, TokenGate gate) {
        List<dev.mulligan.engineapi.TokenReserve.Entry> reserved = gate == null ? List.of() : gate.reserved();
        Map<Long, Long> membership = new HashMap<>();
        Map<Long, Long> attachedTo = new HashMap<>();       // an Aura or Equipment -> the permanent it sits on
        List<View.Player> players = new ArrayList<>();
        forge.game.combat.CombatView combat = gv.getCombat();
        int seat = 0;
        for (PlayerView p : gv.getPlayers()) {
            List<CardView> field = new ArrayList<>();
            if (p.getBattlefield() != null) for (CardView cv : p.getBattlefield()) field.add(cv);
            Set<Integer> linked = new HashSet<>();           // either end of an attachment
            for (CardView cv : field) {
                if (cv.getAttachedTo() != null) {
                    linked.add(cv.getId()); linked.add(cv.getAttachedTo().getId());
                    attachedTo.put((long) cv.getId(), (long) cv.getAttachedTo().getId());
                }
            }
            List<PermanentState> states = new ArrayList<>();
            for (CardView cv : field) {
                String key = key(cv);
                CardStateView st = cv.getCurrentState();
                boolean creature = st != null && st.isCreature();
                int attackSeat = -1;
                long attackTarget = 0, blocking = 0;
                if (combat != null) {
                    if (cv.isAttacking()) {
                        forge.game.GameEntityView def = combat.getDefender(cv);
                        if (def instanceof PlayerView dp) attackSeat = seatOf(gv, dp);
                        else if (def instanceof CardView dc) attackTarget = dc.getId();
                    }
                    if (cv.isBlocking()) {
                        for (CardView attacker : combat.getAttackers()) {
                            forge.util.collect.FCollection<CardView> bl = combat.getBlockers(attacker);
                            if (bl == null || bl.isEmpty()) bl = combat.getPlannedBlockers(attacker);
                            if (bl != null && bl.contains(cv)) { blocking = attacker.getId(); break; }
                        }
                    }
                }
                Map<String, Integer> marks = counters(cv);
                String peek = key == null ? peekKey(cv, viewer) : null;
                if (peek != null) { marks = new java.util.LinkedHashMap<>(marks); marks.put(View.PEEK + peek, 1); }
                states.add(new PermanentState(cv.getId(), seat, key, key == null ? "(face down)" : st.getName(),
                        cv.isToken(), cv.isTapped(), cv.isSick() && creature, cv.isAttacking(), cv.isBlocking(),
                        creature ? st.getPower() : 0, creature ? st.getToughness() : 0, cv.getDamage(),
                        marks, linked.contains(cv.getId()), attackSeat, attackTarget, blocking));
            }
            boolean me = viewer != null && p.getId() == viewer.getId();
            // With a shared deck the one library and graveyard are kept by the last player; everyone shows those.
            PlayerView piles = sharedDeck ? gv.getPlayers().get(gv.getPlayers().size() - 1) : p;
            if (p.getHasLost() && !gv.isGameOver()) {
                // Out of a game that goes on (conceded or lost): nothing of theirs is shown any more.
                players.add(new View.Player(seat, p.getLife(), 0, 0, Map.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), 0, List.of()));
                seat++;
                continue;
            }
            players.add(new View.Player(seat, p.getLife(), p.getZoneSize(ZoneType.Hand), piles.getZoneSize(ZoneType.Library),
                    floating(p), playerCounters(p),
                    me ? cards(p.getHand()) : List.of(),
                    cards(piles.getGraveyard()), cards(p.getCards(ZoneType.Exile)), cards(p.getCommand()),
                    PermanentGrouper.group(states, membership), field.size(), reserves(p, reserved, states),
                    commanders(p, gv), libraryTop(piles, viewer), libraryTopPublic(piles, gv), commanderDamage(p, gv)));
            seat++;
        }
        List<View.StackItem> stack = new ArrayList<>();
        if (gv.getStack() != null) {
            for (StackItemView si : gv.getStack()) {
                // What it targets: a permanent as the id of the group it is drawn in, a player as minus (seat + 1).
                List<Long> targets = new ArrayList<>();
                for (StackItemView part = si; part != null; part = part.getSubInstance()) {
                    if (part.getTargetCards() != null) for (CardView t : part.getTargetCards()) {
                        long id = membership.getOrDefault((long) t.getId(), (long) t.getId());
                        if (!targets.contains(id)) targets.add(id);
                    }
                    if (part.getTargetPlayers() != null) for (PlayerView t : part.getTargetPlayers()) {
                        long id = -(seatOf(gv, t) + 1L);
                        if (id < 0 && !targets.contains(id)) targets.add(id);
                    }
                }
                stack.add(new View.StackItem(si.getId(), seatOf(gv, si.getActivatingPlayer()),
                        key(si.getSourceCard()), LogWords.prompt(clean(si.getText())), targets));
            }
        }
        // Combat links were recorded as permanent ids; now that everyone is grouped, point them at groups.
        for (int i = 0; i < players.size(); i++) {
            View.Player pl = players.get(i);
            List<View.PermanentGroup> fixed = new ArrayList<>(pl.battlefield().size());
            for (View.PermanentGroup g : pl.battlefield()) {
                Long host = attachedTo.get(g.groupId());        // attached permanents are never stacked, so group id = card id
                if (g.attackTargetGroup() == 0 && g.blockedGroup() == 0 && host == null) { fixed.add(g); continue; }
                fixed.add(new View.PermanentGroup(g.groupId(), g.controllerSeat(), g.cardKey(), g.name(), g.token(), g.tapped(),
                        g.summoningSick(), g.attacking(), g.blocking(), g.power(), g.toughness(), g.damage(), g.counters(),
                        g.count(), g.sampleIds(), g.attackSeat(),
                        membership.getOrDefault(g.attackTargetGroup(), 0L), membership.getOrDefault(g.blockedGroup(), 0L),
                        host == null ? 0L : membership.getOrDefault(host, host)));
            }
            players.set(i, pl.withBattlefield(fixed));
        }
        idToGroup = membership;
        return new View.Game(seatOf(gv, viewer), GameLogFile.round(gv.getTurn()), seatOf(gv, gv.getPlayerTurn()), -1,
                gv.getPhase() == null ? "" : gv.getPhase().name(), players, stack);
    }

    /** This player's reserve stacks; each borrows the card key of a real token of the same name if one is out. */
    private static List<View.Reserve> reserves(PlayerView p, List<dev.mulligan.engineapi.TokenReserve.Entry> reserved, List<PermanentState> states) {
        List<View.Reserve> out = new ArrayList<>();
        for (dev.mulligan.engineapi.TokenReserve.Entry e : reserved) {
            if (e.seat() != p.getId()) continue;
            String key = null;
            for (PermanentState st : states) if (st.token() && e.tokenKey().equals(st.name())) { key = st.cardKey(); break; }
            out.add(new View.Reserve(key, e.tokenKey(), e.count()));
        }
        return out;
    }

    static List<String> names(GameView gv) {
        List<String> out = new ArrayList<>();
        for (PlayerView p : gv.getPlayers()) out.add(p.getName());
        return out;
    }

    /** Mana a player has made and not spent yet, by colour letter (W U B R G, C for colourless). Empty most of the time. */
    static Map<String, Integer> floating(PlayerView p) {
        Map<String, Integer> out = new java.util.LinkedHashMap<>();
        byte[] colours = {forge.card.MagicColor.WHITE, forge.card.MagicColor.BLUE, forge.card.MagicColor.BLACK,
                forge.card.MagicColor.RED, forge.card.MagicColor.GREEN, forge.card.MagicColor.COLORLESS};
        String[] letters = {"W", "U", "B", "R", "G", "C"};
        for (int i = 0; i < colours.length; i++) {
            int n = p.getMana(colours[i]);
            if (n > 0) out.put(letters[i], n);
        }
        return out;
    }

    private static final java.util.regex.Pattern TURN_LINE = java.util.regex.Pattern.compile("^Turn (\\d+) \\((.*)\\)$");

    /** "Turn 29 (Alex)", the 29th turn anyone has taken, becomes "Turn 8 (Alex)": Alex's eighth turn. */
    static String ownTurnNumber(String line) {
        java.util.regex.Matcher m = TURN_LINE.matcher(line);
        return m.matches() ? "Turn " + GameLogFile.round(Integer.parseInt(m.group(1))) + " (" + m.group(2) + ")" : line;
    }

    static List<String> log(GameView gv, int max) {
        List<String> out = new ArrayList<>();
        try {
            // Oldest first. Phase changes and mana taps are left out: too noisy for the side panel.
            for (GameLogEntry e : gv.getGameLog().getAllEntries()) {
                if (e.type() == forge.game.GameLogEntryType.PHASE || e.type() == forge.game.GameLogEntryType.MANA) continue;
                String line = LogWords.log(e.message());
                if (line != null && e.type() == forge.game.GameLogEntryType.TURN) line = ownTurnNumber(line);
                if (line != null) out.add(line);
            }
            if (out.size() > max) out = new ArrayList<>(out.subList(out.size() - max, out.size()));
        } catch (RuntimeException e) {
            // the log is being written by the game thread; the next refresh will get it
        }
        return out;
    }
}
