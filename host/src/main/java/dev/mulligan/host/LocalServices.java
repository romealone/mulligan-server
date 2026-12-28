package dev.mulligan.host;

import dev.mulligan.protocol.View;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * What the client's menus need from the machine they run on: the decks folder, the card
 * catalogue, and a way to start a local game. The client talks to this interface only, so
 * it still knows nothing about the rules engine behind it.
 */
public interface LocalServices {

    /** True once the rules engine has loaded its cards. Until then, show {@link #status()}. */
    boolean ready();

    /** One line for the player about what is loading or what went wrong. */
    String status();

    /** The folder that holds every deck, made or imported. One text file per deck. */
    Path decksDir();

    /** Folders of preconstructed decks that come with the rules engine; offered next to the player's own decks, never changed. */
    default java.util.List<Path> stockDeckDirs() { return java.util.List.of(); }

    /** A card's colour identity as letters from WUBRG (empty for colourless or unknown): what decides which decks a commander may lead. */
    default String colorIdentity(String cardName) { return ""; }

    /** Card names containing the query, best matches first. Empty until {@link #ready()}. */
    List<String> searchCards(String query, int limit);

    /** Text-rendering data for a card by exact name, or null if the engine does not know it. */
    View.CardInfo cardInfo(String name);

    /** Whether players may take back their own actions in games started from now on. */
    void setUndo(boolean allowed);

    /** How AI opponents play in games started from now on: one of the engine's profiles (Default, Hard, Hardest, Experimental, Cautious, Reckless). */
    void setAiProfile(String profile);

    /**
     * The mulligan rule for games started from now on: "standard" (the first is free in
     * Commander and in games of three or more), "none" (no free mulligan anywhere) or "all"
     * (every mulligan is a fresh full hand, without limit).
     */
    void setMulligans(String rule);

    /** Whether the engine can play this card. False also while not {@link #ready()}. */
    boolean knowsCard(String name);

    /**
     * Starts a game against AI opponents and returns the player's seat.
     *
     * @param format  {@code Constructed} or {@code Commander}
     * @param myDeck  a file in the decks folder
     * @param aiDecks one deck file per AI opponent
     */
    SeatLink startSolo(String format, Path myDeck, List<Path> aiDecks) throws IOException;

    /** The Horde decks that can be played against: for each, its name and a line about it. */
    default List<String[]> hordeDecks() { return List.of(); }

    /** Folder for settings and for the engine's own files. Created on demand. */
    Path dataDir();

    /**
     * How long the game waits after each thing an AI opponent does, so a person can follow
     * along. Zero for no waiting. Takes effect at once, including in a running game.
     */
    void setAiPause(int millis);

    /**
     * Opens a table on this computer for others to join. The game itself starts later, from
     * the returned server, once the host is happy with who is seated.
     *
     * @param seats     total seats including the host, 2 to 4
     * @param hostName  the host player's name as others will see it
     * @param myDeck    the host's deck, a file in the decks folder
     */
    dev.mulligan.host.net.TableServer hostGame(String format, int seats, String hostName, Path myDeck) throws IOException;
}
