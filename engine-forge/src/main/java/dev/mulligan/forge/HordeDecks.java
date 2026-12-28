package dev.mulligan.forge;

import java.util.Set;

/**
 * The Horde decks that come with Mulligan. They are kept in the program itself, not in files, so
 * that the app and the server always have the same ones.
 *
 * <p>A paper Horde deck is mostly creature tokens. A library here can only hold real cards, so each
 * deck names plain creature cards to stand in for its tokens: its "rank and file".
 */
public final class HordeDecks {
    private HordeDecks() { }

    /** One Horde deck: its name, a line about it, its 100 cards ("count name" per line), and which of them are rank and file. */
    public record List(String name, String about, Set<String> rankAndFile, String cards) { }

    public static final java.util.List<List> ALL = java.util.List.of(
            new List("Zombies", "The original Horde, after Peter Knudson's list: a tide of 2/2s with a few giants.",
                    Set.of("Walking Corpse", "Zombie Goliath"), """
                    55 Walking Corpse
                    5 Zombie Goliath
                    1 Call to the Grave
                    2 Bad Moon
                    1 Plague Wind
                    1 Damnation
                    1 Yixlid Jailer
                    2 Nested Ghoul
                    2 Infectious Horror
                    2 Delirium Skeins
                    1 Blind Creeper
                    2 Soulless One
                    2 Vengeful Dead
                    1 Fleshbag Marauder
                    1 Carrion Wurm
                    3 Maggot Carrier
                    4 Cackling Fiend
                    1 Death Baron
                    1 Grave Titan
                    2 Severed Legion
                    1 Skulking Knight
                    1 Undead Warchief
                    1 Twilight's Call
                    1 Army of the Damned
                    1 Endless Ranks of the Dead
                    2 Rotting Fensnake
                    1 Unbreathing Horde
                    1 Noxious Ghoul
                    1 Gravecrawler
                    """),
            new List("Slivers", "The Hive: plain 1/1 slivers that every other sliver makes worse to face.",
                    Set.of("Metallic Sliver"), """
                    60 Metallic Sliver
                    2 Muscle Sliver
                    2 Sinew Sliver
                    2 Predatory Sliver
                    2 Bonescythe Sliver
                    2 Blade Sliver
                    2 Battle Sliver
                    2 Winged Sliver
                    2 Galerider Sliver
                    2 Two-Headed Sliver
                    2 Fury Sliver
                    2 Essence Sliver
                    2 Thorncaster Sliver
                    2 Might Sliver
                    1 Megantic Sliver
                    2 Venom Sliver
                    2 Striking Sliver
                    2 Talon Sliver
                    1 Plated Sliver
                    1 Bladeback Sliver
                    1 Cleaving Sliver
                    1 Steelform Sliver
                    1 Brood Sliver
                    1 Sliver Legion
                    1 Coat of Arms
                    """),
            new List("Dinosaurs", "The Stampede: fewer bodies than the Zombies, but each one hits harder.",
                    Set.of("Nest Robber", "Frenzied Raptor", "Colossal Dreadmaw"), """
                    35 Nest Robber
                    20 Frenzied Raptor
                    5 Colossal Dreadmaw
                    3 Ripjaw Raptor
                    2 Raging Swordtooth
                    2 Charging Monstrosaur
                    2 Regisaur Alpha
                    2 Thundering Spineback
                    2 Rampaging Ferocidon
                    2 Ravenous Daggertooth
                    2 Territorial Hammerskull
                    2 Bellowing Aegisaur
                    2 Snapping Sailback
                    2 Raptor Hatchling
                    2 Siegehorn Ceratops
                    2 Needletooth Raptor
                    2 Savage Stomp
                    2 Rile
                    1 Burning Sun's Avatar
                    1 Ghalta, Primal Hunger
                    1 Carnage Tyrant
                    1 Polyraptor
                    1 Zetalpa, Primal Dawn
                    1 Etali, Primal Storm
                    1 Trapjaw Tyrant
                    1 Silverclad Ferocidons
                    1 Gishath, Sun's Avatar
                    """),
            new List("Eldrazi", "The Swarm: small drones in front, and now and then something enormous.",
                    Set.of("Salvage Drone", "Culling Drone", "Blisterpod"), """
                    30 Salvage Drone
                    20 Culling Drone
                    10 Blisterpod
                    2 Ulamog's Crusher
                    2 Bane of Bala Ged
                    1 Breaker of Armies
                    2 Hand of Emrakul
                    1 Pathrazer of Ulamog
                    1 Artisan of Kozilek
                    1 It That Betrays
                    1 Desolation Twin
                    2 Eldrazi Devastator
                    2 Ruin Processor
                    2 Oblivion Sower
                    2 Kozilek's Channeler
                    2 Deathless Behemoth
                    2 Benthic Infiltrator
                    2 Vile Aggregate
                    2 Tide Drifter
                    2 Dominator Drone
                    2 Forerunner of Slaughter
                    2 Nettle Drone
                    2 Vestige of Emrakul
                    1 Ruination Guide
                    1 Touch of the Void
                    1 All Is Dust
                    1 Ulamog, the Ceaseless Hunger
                    1 Void Winnower
                    """),
            new List("Goblins", "The Warren: the weakest rank and file, and the most of them at once.",
                    Set.of("Mons's Goblin Raiders", "Goblin Piker"), """
                    45 Mons's Goblin Raiders
                    15 Goblin Piker
                    2 Goblin King
                    2 Goblin Chieftain
                    2 Goblin Trashmaster
                    2 Goblin Wardriver
                    2 Battle Squadron
                    2 Reckless One
                    2 Krenko's Enforcer
                    2 Goblin Bushwhacker
                    2 Mogg War Marshal
                    2 Siege-Gang Commander
                    2 Beetleback Chief
                    2 Goblin Instigator
                    2 Goblin Rabblemaster
                    2 Dragon Fodder
                    2 Krenko's Command
                    2 Hordeling Outburst
                    2 Goblin Grenade
                    2 Mogg Fanatic
                    1 Krenko, Mob Boss
                    1 Goblin War Strike
                    1 Shared Animosity
                    1 Coat of Arms
                    """));
}
