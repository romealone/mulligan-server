package dev.mulligan.forge;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.player.Player;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityBlockRestrict;
import forge.game.staticability.StaticAbilityCantAttackBlock;
import forge.game.staticability.StaticAbilityMode;
import forge.game.zone.ZoneType;

/**
 * Says why a creature cannot block an attacker, naming the card that is in the way.
 *
 * <p>The engine only answers yes or no ({@code CombatUtil.canBlock}). This walks the same checks
 * in the same order and stops at the first one that fails, so the reason given is the one the
 * engine acted on. Returns null when the block is allowed.
 */
public final class BlockReasons {
    private BlockReasons() {}

    /**
     * Why the blocks as they stand cannot be confirmed, or null when they can. The engine checks
     * this itself when the player says they are done, but says only "cannot be blocked with 1
     * creatures you've assigned"; this names the rule.
     */
    public static String whole(Game game, forge.game.player.Player defender) {
        Combat combat = game.getCombat();
        if (combat == null || defender == null) return null;
        String raw = CombatUtil.validateBlocks(combat, defender);
        if (raw == null) return null;
        for (Card attacker : combat.getAttackers()) {
            int assigned = 0;
            for (Card b : combat.getBlockers(attacker)) if (b.getController() == defender) assigned++;
            if (assigned == 0) continue;
            int needs = CombatUtil.getMinNumBlockersForAttacker(attacker, defender);
            if (assigned < needs) {
                String number = needs == 2 ? "two" : needs == 3 ? "three" : String.valueOf(needs);
                String rule = attacker.hasKeyword(forge.game.keyword.Keyword.MENACE) && needs == 2 ? attacker.getName() + " has menace: it"
                        : attacker.getName();
                return rule + " must be blocked by " + number + " or more creatures, or not at all. You have " + assigned + " blocking it.";
            }
        }
        return LogWords.prompt(raw);                 // every other rule: the engine's own sentence, without its card numbers
    }

    public static String why(Game game, Card attacker, Card blocker, Combat combat) {
        if (attacker == null || blocker == null) return null;
        if (CombatUtil.canBlock(attacker, blocker, combat)) return null;
        String b = blocker.getName(), a = attacker.getName();

        // ---- can this creature block at all?
        if (!blocker.isCreature()) return b + " is not a creature, so it can't block.";
        if (blocker.isPhasedOut()) return b + " is phased out, so it can't block.";
        if (blocker.isTapped() && !StaticAbilityCantAttackBlock.canBlockTapped(blocker)) return b + " is tapped, so it can't block.";
        if (blocker.hasKeyword("CARDNAME can't block.") || blocker.hasKeyword("CARDNAME can't attack or block.")) return b + " can't block: its own text says so.";
        if (blocker.isDetained()) return b + " is detained, so it can't block.";
        StaticAbility stop = find(game, StaticAbilityMode.CantBlock, null, blocker, blocker);
        if (stop != null) return b + " can't block because of " + from(stop) + ".";
        boolean alone = blocker.hasKeyword("CARDNAME can't attack or block alone.") || blocker.hasKeyword("CARDNAME can't block alone.");
        if (alone && blocker.getController().getCreaturesInPlay().size() < 2) return b + " can't block alone.";

        if (combat != null) {
            if (combat.isBlocking(blocker, attacker)) return b + " is already blocking " + a + ".";
            if (!CombatUtil.canBlockMoreCreatures(blocker, combat.getAttackersBlockedBy(blocker)))
                return b + " is already blocking " + combat.getAttackersBlockedBy(blocker).get(0).getName() + " and can only block one attacker. Take that block back first (click the same two again).";
            CardCollection others = combat.getAllBlockers();
            others.remove(blocker);
            int mine = CardLists.count(others, CardPredicates.isController(blocker.getController()));
            if (mine >= StaticAbilityBlockRestrict.blockRestrictNum(blocker.getController()))
                return "You can't block with any more creatures this combat: an effect limits you to " + mine + ".";

            // ---- can this attacker be blocked at all?
            Player defender = blocker.getController();
            if (StaticAbilityCantAttackBlock.getMinMaxBlocker(attacker, defender).getRight() == combat.getBlockers(attacker).size())
                return a + " can't be blocked by any more creatures.";
            Player attacked = combat.getDefendingPlayerRelatedTo(attacker);
            if (attacked != null && !attacked.sharesTeamWith(defender)) return a + " is attacking " + attacked.getName() + ", not you, so you can't block it.";
        }
        stop = find(game, StaticAbilityMode.CantBlockBy, attacker, null, attacker);
        if (stop != null) return unblockable(a, stop);

        // ---- can this creature block this attacker?
        stop = find(game, StaticAbilityMode.CantBlockBy, attacker, blocker, attacker);
        if (stop != null) {
            String says = describe(stop);
            if (says.startsWith("Flying")) return a + " has flying, and " + b + " has neither flying nor reach.";
            for (String evasion : new String[]{"Fear", "Intimidate", "Shadow", "Horsemanship", "Skulk", "Landwalk", "Protection"})
                if (says.startsWith(evasion)) return b + " can't block " + a + ": " + a + " has " + says.replaceAll("\\s*\\(.*\\)$", "").toLowerCase() + ".";
            // "Can't be blocked", full stop: nothing can block it, so do not make it sound like this creature's fault.
            if (says.replaceAll("\\s*\\(.*\\)$", "").matches("(?i).*can't be blocked( this turn)?\\.?")) return unblockable(a, stop);
            return b + " can't block " + a + ": " + from(stop) + ".";
        }
        // What is left in the engine's check: this creature has to block a different attacker.
        if (combat != null) return b + " can't block " + a + " because an effect makes it block a different attacker.";
        return b + " can't block " + a + ".";
    }

    private static String unblockable(String attacker, StaticAbility stop) {
        boolean lasting = stop.getHostCard().getEffectSource() == null;        // printed on a card, not an effect that wears off
        if (source(stop.getHostCard()).equals(attacker))
            return attacker + " can't be blocked" + (lasting ? ": its own text says so." : " right now: one of its own abilities has made it unblockable.");
        return attacker + " can't be blocked because of " + from(stop) + ".";
    }

    /** The first static ability of the given kind that applies, looked for the way the engine does. */
    private static StaticAbility find(Game game, StaticAbilityMode mode, Card attacker, Card blocker, Card first) {
        CardCollection list = new CardCollection(first);
        if (attacker != null && blocker != null) list.add(blocker);
        list.addAll(game.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES));
        for (final Card ca : list) {
            for (final StaticAbility st : ca.getStaticAbilities()) {
                if (!st.checkConditions(mode)) continue;
                boolean applies = mode == StaticAbilityMode.CantBlock ? StaticAbilityCantAttackBlock.applyCantBlockAbility(st, blocker)
                        : StaticAbilityCantAttackBlock.applyCantBlockByAbility(st, attacker, blocker);
                if (applies) return st;
            }
        }
        return null;
    }

    /** The ability's own words, with the card's name filled in. */
    private static String describe(StaticAbility st) {
        Card host = st.getHostCard();
        String text = st.hasParam("Description") ? st.getParam("Description") : "";
        return text.replace("CARDNAME", source(host)).replace("NICKNAME", source(host)).trim();
    }

    /** "Kappa Cannoneer (This creature can't be blocked this turn)": the card behind the ability, and what it says. */
    private static String from(StaticAbility st) {
        String who = source(st.getHostCard()), says = describe(st).replaceAll("\\.$", "");
        if (says.isEmpty()) return "an effect from " + who;
        return who + " (\u201c" + says + "\u201d)";
    }

    /** An effect that lasts "this turn" lives on a helper card; the player knows the card that made it. */
    private static String source(Card host) {
        Card made = host.getEffectSource();
        return (made != null ? made : host).getName();
    }
}
