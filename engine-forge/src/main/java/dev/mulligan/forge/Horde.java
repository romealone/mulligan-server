package dev.mulligan.forge;

import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.replacement.ReplacementHandler;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerHandler;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Horde Magic: the players at the table are on one side, against a deck that plays itself.
 *
 * <p>The format is Peter Knudson's. The rules as this table plays them:
 * <ul>
 *   <li>The Horde has no hand, no mana and no life total. It never draws.</li>
 *   <li>From its fourth turn on, at the start of its main phase, it turns cards over from the top
 *       of its library until it turns over a card that is not one of its rank-and-file creatures
 *       ("tokens" in the paper game). The rank and file go straight onto the battlefield; the other
 *       card is cast for nothing.</li>
 *   <li>Its creatures have haste and attack every combat if they can.</li>
 *   <li>Damage dealt to the Horde puts that many cards from the top of its library into its
 *       graveyard.</li>
 *   <li>The Horde loses when its library is empty and it controls no creatures.</li>
 *   <li>The survivors are one team. They take their turns one after another, each with their own
 *       life total, and the Horde takes one turn after them. (The paper game gives the survivors a
 *       shared turn and a shared life total; this rules engine has neither.)</li>
 * </ul>
 * The engine has no Horde of its own. It is built here out of an ordinary computer player and one
 * rules card in that player's command zone, written in the engine's own card language, the way the
 * engine itself makes "the monarch".
 */
public final class Horde {
    private Horde() { }

    /** How the Horde is shown at the table. */
    public static final String NAME = "The Horde";

    /** True for the format names this class plays: "Horde" or "Horde: Zombies". */
    public static boolean is(String format) {
        return format != null && format.regionMatches(true, 0, "Horde", 0, 5);
    }

    /** The Horde deck named in the format ("Horde: Zombies"), or the first one. */
    public static HordeDecks.List deckFor(String format) {
        int colon = format.indexOf(':');
        String want = colon < 0 ? "" : format.substring(colon + 1).strip();
        for (HordeDecks.List d : HordeDecks.ALL) if (d.name().equalsIgnoreCase(want)) return d;
        return HordeDecks.ALL.get(0);
    }

    /** How many cards the Horde starts with: more survivors, a bigger Horde. */
    public static int size(int survivors) {
        return survivors <= 1 ? 45 : survivors == 2 ? 60 : 75;        // the paper game: 45, 60, 75, and 100 for four
    }

    /** The Horde's library for this many survivors: the list cut down at random, keeping its proportions. */
    static String library(HordeDecks.List list, int survivors, Random random) {
        List<String> rank = new ArrayList<>(), other = new ArrayList<>();
        for (String line : list.cards().split("\n")) {
            line = line.strip();
            if (line.isEmpty()) continue;
            int space = line.indexOf(' ');
            int n = Integer.parseInt(line.substring(0, space));
            String name = line.substring(space + 1).strip();
            for (int i = 0; i < n; i++) (list.rankAndFile().contains(name) ? rank : other).add(name);
        }
        int all = rank.size() + other.size(), want = Math.min(all, size(survivors));
        Collections.shuffle(rank, random);
        Collections.shuffle(other, random);
        int keepOther = Math.min(other.size(), Math.round(other.size() * (float) want / all));
        int keepRank = Math.min(rank.size(), want - keepOther);
        java.util.Map<String, Integer> count = new java.util.TreeMap<>();
        for (String s : rank.subList(0, keepRank)) count.merge(s, 1, Integer::sum);
        for (String s : other.subList(0, keepOther)) count.merge(s, 1, Integer::sum);
        StringBuilder text = new StringBuilder();
        count.forEach((name, n) -> text.append(n).append(' ').append(name).append('\n'));
        return text.toString();
    }

    /** Gives the last player at the table (the Horde) its rules. Call once the game object exists. */
    static void install(Game game, HordeDecks.List list) {
        Player horde = game.getPlayers().get(game.getPlayers().size() - 1);
        Card rules = new Card(game.nextCardId(), null, game);
        rules.setOwner(horde);
        rules.setGamePieceType(forge.card.GamePieceType.EFFECT);
        rules.setName(NAME);

        // What counts as "another card": anything that is not one of the rank and file.
        StringBuilder other = new StringBuilder("Card");
        String join = ".";
        for (String name : list.rankAndFile()) { other.append(join).append("!named").append(name.replace(",", ";")); join = "+"; }

        // The Horde's turn: turn cards over until one is not rank and file; those enter, that one is cast.
        Trigger wave = TriggerHandler.parseTrigger("Mode$ Phase | Phase$ Main1 | ValidPlayer$ You | TriggerZones$ Command"
                + " | CheckSVar$ HordeTurns | SVarCompare$ GE4"
                + " | TriggerDescription$ At the beginning of the Horde's main phase, from its fourth turn on, it reveals cards from the top of its library"
                + " until it reveals one that is not rank and file. The rank and file enter the battlefield. The Horde casts the other card without paying for it.", rules, true);
        SpellAbility dig = AbilityFactory.getAbility("DB$ DigUntil | Defined$ You | Amount$ 1 | Valid$ " + other
                + " | FoundDestination$ Exile | RevealedDestination$ Battlefield | ImprintFound$ True", rules);
        AbilitySub cast = (AbilitySub) AbilityFactory.getAbility("DB$ Play | Defined$ Imprinted | WithoutManaCost$ True", rules);
        AbilitySub tidy = (AbilitySub) AbilityFactory.getAbility("DB$ Cleanup | ClearImprinted$ True", rules);
        cast.setSubAbility(tidy);
        dig.setSubAbility(cast);
        wave.setOverridingAbility(dig);
        rules.addTrigger(wave);
        rules.setSVar("HordeTurns", "Count$YourTurns");

        // Damage to the Horde comes off the top of its library.
        Trigger hurt = TriggerHandler.parseTrigger("Mode$ DamageDone | ValidTarget$ You | TriggerZones$ Command | Static$ True"
                + " | TriggerDescription$ Whenever damage is dealt to the Horde, it mills that many cards.", rules, true);
        SpellAbility mill = AbilityFactory.getAbility("DB$ Mill | Defined$ You | NumCards$ HordeHurt", rules);
        mill.setSVar("HordeHurt", "TriggerCount$DamageAmount");
        hurt.setOverridingAbility(mill);
        rules.addTrigger(hurt);

        // Nothing left to turn over and nothing left standing: the survivors have won.
        Trigger beaten = TriggerHandler.parseTrigger("Mode$ Always | TriggerZones$ Command | IsPresent$ Card.YouOwn | PresentZone$ Library | PresentCompare$ EQ0"
                + " | CheckSVar$ HordeStanding | SVarCompare$ EQ0"
                + " | TriggerDescription$ When the Horde has no cards in its library and controls no creatures, it loses the game.", rules, true);
        beaten.setOverridingAbility(AbilityFactory.getAbility("DB$ LosesGame | Defined$ You", rules));
        rules.addTrigger(beaten);
        rules.setSVar("HordeStanding", "Count$Valid Creature.YouCtrl");

        rules.addStaticAbility("Mode$ Continuous | EffectZone$ Command | Affected$ Creature.YouCtrl | AddKeyword$ Haste | Description$ The Horde's creatures have haste.");
        rules.addStaticAbility("Mode$ MustAttack | EffectZone$ Command | ValidCreature$ Creature.YouCtrl | Description$ The Horde's creatures attack each combat if able.");
        rules.addStaticAbility("Mode$ CantDraw | EffectZone$ Command | ValidPlayer$ You | Description$ The Horde doesn't draw cards.");
        rules.addStaticAbility("Mode$ CantChangeLife | EffectZone$ Command | ValidPlayer$ You | Description$ The Horde has no life total.");
        rules.updateStateForView();

        horde.getZone(ZoneType.Command).add(rules);
        horde.updateZoneForView(horde.getZone(ZoneType.Command));
    }
}
