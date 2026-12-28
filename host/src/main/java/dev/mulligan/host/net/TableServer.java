package dev.mulligan.host.net;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.SeatLink.TableUpdate;
import dev.mulligan.protocol.ClientMessage;
import dev.mulligan.protocol.HostMessage;
import dev.mulligan.protocol.HostMessage.LobbySeat;
import dev.mulligan.protocol.HostMessage.SeatKind;
import dev.mulligan.protocol.Protocol;
import dev.mulligan.protocol.View;
import dev.mulligan.protocol.Wire;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A table hosted on this computer that other players join over the network.
 *
 * <p>Before the game it is a small lobby: the host sits in seat 0, every other seat is open
 * for a remote player, filled by an AI, or closed. Once started, each remote player's
 * connection is fed that player's own view and prompts and nothing else, and their answers
 * go to their own seat. The rules engine is reached only through the {@link Starter}, so
 * this class knows nothing about it.
 */
public final class TableServer implements AutoCloseable {

    /** One seat as handed to the engine. */
    public record SeatSpec(int seat, boolean ai, String name, String deckName, String deckText) {}

    /** What starting a game gives back: one link per human seat, in seat order. */
    public record Started(List<SeatLink> humanSeats, List<String> warnings) {}

    public interface Starter {
        Started start(String format, List<SeatSpec> seats) throws IOException;
    }

    private static final class Seat {
        SeatKind kind;
        String name = "";
        String deckName;
        String deckText;
        Connection connection;
        SeatLink link;
        String ticket;              // lets this player take the seat back after a dropped connection
        long drops;                 // counts connection changes, so an old timer cannot concede a returned player
        long waitingSince;          // when the connection dropped mid-game; 0 while connected
        boolean left;               // conceded or left on purpose: nothing to hold
    }

    /** How long a seat is held for a player whose connection dropped mid-game before they concede. */
    public volatile int reconnectMillis = 120_000;
    private volatile long waitingVersion;

    private final ServerSocket server;
    private final Starter starter;
    private volatile String format;
    private final boolean dedicated;         // nobody hosts: the first player to join sets the table up
    private int owner = -1;                  // that player's seat, on a dedicated table
    private final List<Seat> seats = new ArrayList<>();
    private volatile boolean started;
    private volatile boolean closed;
    private volatile String notice = "";

    /** @param port 0 picks any free port */
    public TableServer(int port, String format, int seatCount, String hostName, String hostDeckName, String hostDeckText, Starter starter) throws IOException {
        this.server = new ServerSocket(port);
        this.starter = starter;
        this.format = format;
        this.dedicated = hostName == null;
        for (int i = 0; i < Math.max(minSeats(format), Math.min(maxSeats(format), seatCount)); i++) {
            Seat s = new Seat();
            s.kind = i == 0 && !dedicated ? SeatKind.HOST : SeatKind.OPEN;
            seats.add(s);
        }
        if (!dedicated) {
            Seat host = seats.get(0);
            host.name = hostName;
            host.deckName = hostDeckName;
            host.deckText = hostDeckText;
        }
        Thread t = new Thread(this::accept, "mulligan-table-accept");
        t.setDaemon(true);
        t.start();
    }

    /** A table with no host player, for a server. The first player to join chooses format and seats and starts the game. */
    public static TableServer dedicated(int port, Starter starter) throws IOException {
        return new TableServer(port, "Constructed", 2, null, null, null, starter);
    }

    public boolean started() { return started; }

    /** Players connected right now. */
    public synchronized int connected() {
        int n = 0;
        for (Seat s : seats) if (s.connection != null) n++;
        return n;
    }

    /** True once the game has started and is finished for every human player (won, lost, conceded or gone). */
    public synchronized boolean over() {
        if (!started) return false;
        for (Seat s : seats) {
            if (s.kind == SeatKind.AI) continue;
            if (s.link == null) { if (s.connection != null) return false; continue; }   // still being dealt in
            if (!s.left && !s.link.latest().finished()) return false;
        }
        return true;
    }

    public int port() { return server.getLocalPort(); }

    private volatile RelayClient.Hosting relay;

    /** Registers this table with a relay server so players can join by code. Replaces an earlier registration. */
    public void useRelay(String relayAddress) throws IOException {
        RelayClient.Hosting old = relay;
        if (old != null) old.close();
        relay = RelayClient.host(relayAddress, c -> { if (closed) c.close(); else serve(c); }, dedicated);
        if (closed) relay.close();
    }

    /** The code players type to join, or null if the table is not registered with a relay (any more). */
    public String joinCode() {
        RelayClient.Hosting r = relay;
        return r != null && r.alive() ? r.code() : null;
    }

    /** Addresses on this computer that friends on the same network can type in. */
    public static List<String> localAddresses() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address && a.isSiteLocalAddress()) out.add(a.getHostAddress());
                }
            }
        } catch (IOException e) {
            // no list to offer; the host can still look the address up themselves
        }
        return out;
    }

    // ---- lobby ----------------------------------------------------------------------------------

    public synchronized HostMessage.Lobby lobby(int forSeat) {
        List<LobbySeat> out = new ArrayList<>();
        for (int i = 0; i < seats.size(); i++) {
            Seat s = seats.get(i);
            boolean taken = s.kind == SeatKind.HOST || s.kind == SeatKind.AI || s.connection != null;
            SeatKind shown = s.kind == SeatKind.OPEN && s.connection != null ? SeatKind.REMOTE : s.kind;
            out.add(new LobbySeat(i, s.name, shown, s.deckName, taken && s.deckText != null));
        }
        return new HostMessage.Lobby(format, out, forSeat, notice);
    }

    /** Host control: make a seat open, AI or closed. A remote player sitting there is sent away. */
    public synchronized void setSeat(int seat, SeatKind kind, String aiDeckName, String aiDeckText) {
        if (started || seat < 0 || seat >= seats.size() || seat == (dedicated ? owner : 0)) return;
        if (kind != SeatKind.OPEN && kind != SeatKind.AI && kind != SeatKind.CLOSED) return;
        if (kind == SeatKind.AI && (aiDeckText == null || aiDeckText.isBlank())) return;
        Seat s = seats.get(seat);
        if (s.connection != null) {
            s.connection.send(Wire.encode(new HostMessage.Goodbye("The host changed this seat.")));
            s.connection.close();
            s.connection = null;
        }
        s.kind = kind;
        s.name = kind == SeatKind.AI ? "AI " + (seat + 1) : "";
        s.deckName = kind == SeatKind.AI ? clean(aiDeckName, "Deck") : null;
        s.deckText = kind == SeatKind.AI ? aiDeckText : null;
        broadcastLobby();
    }

    /** True when there are enough players (two; one for Horde) and every seated player has a deck. */
    public synchronized boolean canStart() {
        if (started) return false;
        int players = 0;
        for (Seat s : seats) {
            boolean seated = s.kind == SeatKind.HOST || s.kind == SeatKind.AI || s.connection != null;
            if (!seated) continue;
            if (s.deckText == null) return false;
            players++;
        }
        return players >= minSeats(format);
    }

    /** Horde is played together against a deck that runs itself: one to three players. Everything else: two to four. */
    private static boolean horde(String format) { return format != null && format.regionMatches(true, 0, "Horde", 0, 5); }
    private static int minSeats(String format) { return horde(format) ? 1 : 2; }
    private static int maxSeats(String format) { return horde(format) ? 3 : 4; }

    /** Starts the game and returns the host player's own seat. Empty open seats are dropped. */
    public SeatLink start() throws IOException {
        List<Seat> playing = new ArrayList<>();
        List<SeatSpec> specs = new ArrayList<>();
        synchronized (this) {
            if (!canStart()) throw new IOException("Not everyone is ready.");
            started = true;
            for (Seat s : seats) {
                boolean seated = s.kind == SeatKind.HOST || s.kind == SeatKind.AI || s.connection != null;
                if (!seated) continue;
                specs.add(new SeatSpec(playing.size(), s.kind == SeatKind.AI, s.name, s.deckName, s.deckText));
                playing.add(s);
            }
        }
        Started game;
        try {
            game = starter.start(format, specs);
        } catch (IOException | RuntimeException e) {
            synchronized (this) { started = false; notice = "Could not start: " + e.getMessage(); broadcastLobby(); }
            throw e instanceof IOException io ? io : new IOException(e);
        }
        int human = 0;
        for (Seat s : playing) {
            if (s.kind == SeatKind.AI) continue;
            s.link = game.humanSeats().get(human++);
            if (s.connection != null) {
                final Seat seat = s;
                Thread t = new Thread(() -> pump(seat), "mulligan-table-pump");
                t.setDaemon(true);
                t.start();
            }
        }
        final SeatLink own = seats.get(0).link;
        return new SeatLink() {          // the host's own seat, plus word of who the table is waiting for
            @Override public TableUpdate latest() { return decorate(own.latest()); }
            @Override public boolean respond(long promptId, List<Integer> chosen) { return own.respond(promptId, chosen); }
            @Override public View.CardInfo card(String cardKey) { return own.card(cardKey); }
            @Override public void concedeGame() { own.concedeGame(); }
            @Override public void leaveGame() { own.leaveGame(); }
            @Override public void setAutoPass(dev.mulligan.protocol.View.AutoPass mode) { own.setAutoPass(mode); }
            @Override public void setStops(List<String> stops) { own.setStops(stops); }
        };
    }

    /** Adds a line to the log for every player the table is waiting on. */
    private TableUpdate decorate(TableUpdate u) {
        long version = waitingVersion;
        if (version == 0 || u.game() == null) return u;
        List<String> log = u.log();
        synchronized (this) {
            for (Seat s : seats) {
                if (s.waitingSince == 0) continue;
                if (log == u.log()) log = new ArrayList<>(u.log());
                log.add(s.name + " lost connection. Waiting up to " + Math.max(1, reconnectMillis / 1000) + " seconds for them to come back.");
            }
        }
        return new TableUpdate(u.revision() + version * 1_000_000_000L, u.game(), u.prompt(), log, u.finished(), u.result(), u.seatNames());
    }

    /** The six-digit check number of a remote seat's connection, or null. Matches the number that player sees. */
    public synchronized String seatCheck(int seat) {
        if (seat < 0 || seat >= seats.size()) return null;
        Connection c = seats.get(seat).connection;
        return c == null ? null : c.check();
    }

    private void hold(Seat seat, long drops) {
        Thread t = new Thread(() -> {
            long until = System.currentTimeMillis() + reconnectMillis;
            while (!closed && System.currentTimeMillis() < until) {
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
                synchronized (this) { if (seat.drops != drops) return; }          // they are back
            }
            synchronized (this) {
                if (seat.drops != drops) return;
                seat.waitingSince = 0;
                seat.left = true;
                waitingVersion++;
            }
            seat.link.concedeGame();
        }, "mulligan-table-hold");
        t.setDaemon(true);
        t.start();
    }

    // ---- connections ----------------------------------------------------------------------------

    private void accept() {
        while (!closed) {
            try {
                Socket socket = server.accept();
                Connection c = new Connection(socket);
                Thread t = new Thread(() -> serve(c), "mulligan-table-client");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (closed) return;
            }
        }
    }

    private void serve(Connection c) {
        Seat mine = null;
        try {
            if (!c.secure(true)) return;
            String first = c.receive(15_000);
            if (first == null) return;
            ClientMessage hello = Wire.decode(first, ClientMessage.class);
            if (hello instanceof ClientMessage.Rejoin back && back.protocolVersion() == Protocol.VERSION) {
                synchronized (this) {
                    for (Seat s : seats) {
                        if (started && !s.left && s.ticket != null && s.link != null && !s.link.latest().finished()
                                && java.security.MessageDigest.isEqual(s.ticket.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                                        String.valueOf(back.ticket()).getBytes(java.nio.charset.StandardCharsets.UTF_8))) { mine = s; break; }
                    }
                    if (mine == null) {
                        c.send(Wire.encode(new HostMessage.Goodbye("Your seat is no longer being held.")));
                        return;
                    }
                    if (mine.connection != null) mine.connection.close();       // the old line may not have noticed it is dead
                    mine.connection = c;
                    mine.drops++;
                    if (mine.waitingSince != 0) { mine.waitingSince = 0; waitingVersion++; }
                }
                final Seat seat = mine;
                Thread t = new Thread(() -> pump(seat), "mulligan-table-pump");
                t.setDaemon(true);
                t.start();
            } else if (!(hello instanceof ClientMessage.Join) || ((ClientMessage.Join) hello).protocolVersion() != Protocol.VERSION) {
                c.send(Wire.encode(new HostMessage.Goodbye("This table needs a different version of the app.")));
                return;
            } else {
              ClientMessage.Join join = (ClientMessage.Join) hello;
              synchronized (this) {
                if (!started) for (Seat s : seats) if (s.kind == SeatKind.OPEN && s.connection == null) { mine = s; break; }
                if (mine == null) {
                    c.send(Wire.encode(new HostMessage.Goodbye(started ? "That game has already started." : "That table is full.")));
                    return;
                }
                mine.connection = c;
                mine.name = clean(join.displayName(), "Player " + (seats.indexOf(mine) + 1));
                mine.deckName = null;
                mine.deckText = null;
                mine.left = false;
                mine.ticket = newTicket();
                c.send(Wire.encode(new HostMessage.Ticket(mine.ticket)));
                if (dedicated && owner < 0) owner = seats.indexOf(mine);
                broadcastLobby();
              }
            }
            String frame;
            while ((frame = c.receive()) != null) {
                ClientMessage m = Wire.decode(frame, ClientMessage.class);
                if (m instanceof ClientMessage.Deck d && !started) {
                    synchronized (this) {
                        mine.deckName = clean(d.deckName(), "Deck");
                        mine.deckText = d.decklistText() == null || d.decklistText().isBlank() ? null : d.decklistText();
                        broadcastLobby();
                    }
                } else if (dedicated && !started && isOwner(mine) && m instanceof ClientMessage.Configure cf) {
                    configure(cf.format(), cf.seats());
                } else if (dedicated && !started && isOwner(mine) && m instanceof ClientMessage.SeatChange sc) {
                    setSeat(sc.seat(), sc.kind(), sc.deckName(), sc.decklistText());
                } else if (dedicated && !started && isOwner(mine) && m instanceof ClientMessage.Start) {
                    Thread t = new Thread(() -> { try { start(); } catch (IOException e) { /* the lobby notice says why */ } }, "mulligan-table-start");
                    t.setDaemon(true);
                    t.start();
                } else if (m instanceof ClientMessage.Respond r && mine.link != null) {
                    mine.link.respond(r.promptId(), r.chosen());       // the seat itself rejects answers that do not fit
                } else if (m instanceof ClientMessage.SetAutoPass a && mine.link != null) {
                    if (a.mode() != null) mine.link.setAutoPass(a.mode());
                } else if (m instanceof ClientMessage.SetStops st && mine.link != null) {
                    if (st.stops() != null && st.stops().size() <= 200) mine.link.setStops(st.stops());
                } else if (m instanceof ClientMessage.Concede && mine.link != null) {
                    synchronized (this) { mine.left = true; }
                    mine.link.concedeGame();
                }
            }
        } catch (RuntimeException e) {
            // A malformed message: drop this client, leave the table running.
        } finally {
            c.close();
            if (mine != null) {
                long drops = -1;
                synchronized (this) {
                    if (mine.connection == c) {
                        mine.connection = null;
                        if (!started) {
                            mine.name = ""; mine.deckName = null; mine.deckText = null; mine.ticket = null;
                            if (dedicated && seats.indexOf(mine) == owner) {          // pass the table on, or reset it for the next visitor
                                owner = -1;
                                for (int i = 0; i < seats.size(); i++) if (seats.get(i).connection != null) { owner = i; break; }
                                if (owner < 0) for (Seat s : seats) { s.kind = SeatKind.OPEN; s.name = ""; s.deckName = null; s.deckText = null; }
                            }
                            broadcastLobby();
                        }
                        else if (!closed && !mine.left && mine.link != null && !mine.link.latest().finished()) {
                            drops = ++mine.drops;                  // dropped mid-game: hold the seat for a while
                            mine.waitingSince = System.currentTimeMillis();
                            waitingVersion++;
                        }
                    }
                }
                if (drops >= 0) hold(mine, drops);
            }
        }
    }

    private synchronized boolean isOwner(Seat s) { return owner >= 0 && seats.indexOf(s) == owner; }

    /** Owner control on a dedicated table: format and seat count. Players in seats that disappear are sent away. */
    private synchronized void configure(String newFormat, int count) {
        if (started) return;
        format = clean(newFormat, format);
        int n = Math.max(minSeats(format), Math.min(maxSeats(format), count));
        if (owner >= n) return;
        while (seats.size() > n) {
            Seat gone = seats.remove(seats.size() - 1);
            if (gone.connection != null) {
                gone.connection.send(Wire.encode(new HostMessage.Goodbye("The table was made smaller.")));
                gone.connection.close();
            }
        }
        while (seats.size() < n) { Seat s = new Seat(); s.kind = SeatKind.OPEN; seats.add(s); }
        broadcastLobby();
    }

    private static String newTicket() {
        byte[] b = new byte[24];
        new java.security.SecureRandom().nextBytes(b);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String clean(String s, String fallback) {
        if (s == null) return fallback;
        String t = s.replaceAll("[\\p{Cntrl}]", " ").strip();
        if (t.length() > 24) t = t.substring(0, 24);
        return t.isEmpty() ? fallback : t;
    }

    private void broadcastLobby() {
        for (int i = 0; i < seats.size(); i++) {
            Connection c = seats.get(i).connection;
            if (c == null) continue;
            if (dedicated) c.send(Wire.encode(new HostMessage.Role(i == owner)));
            c.send(Wire.encode(lobby(i)));
        }
    }

    /** Feeds one remote player their own view of the game until they leave or it ends. */
    private void pump(Seat seat) {
        Set<String> sent = new HashSet<>();
        long seen = -1;
        Connection c = seat.connection;
        while (!closed && c.open()) {
            TableUpdate u = decorate(seat.link.latest());
            if (u.revision() != seen && u.game() != null) {
                seen = u.revision();
                List<View.CardInfo> fresh = new ArrayList<>();
                for (String key : keys(u)) {
                    if (key == null || !sent.add(key)) continue;
                    View.CardInfo ci = seat.link.card(key);
                    if (ci != null) fresh.add(ci);
                }
                if (!fresh.isEmpty() && !c.send(Wire.encode(new HostMessage.Cards(fresh)))) return;
                if (!c.send(Wire.encode(new HostMessage.Table(u.revision(), u.game(), u.prompt(), u.log(), u.finished(), u.result(), u.seatNames())))) return;
            }
            try { Thread.sleep(25); } catch (InterruptedException e) { return; }
        }
    }

    private static List<String> keys(TableUpdate u) {
        List<String> out = new ArrayList<>();
        for (View.Player p : u.game().players()) {
            for (View.Card c : p.hand()) out.add(c.cardKey());
            for (View.Card c : p.graveyard()) out.add(c.cardKey());
            for (View.Card c : p.exile()) out.add(c.cardKey());
            for (View.Card c : p.command()) out.add(c.cardKey());
            for (View.PermanentGroup g : p.battlefield()) out.add(g.cardKey());
            for (View.Reserve r : p.reserves()) out.add(r.cardKey());
        }
        for (View.StackItem s : u.game().stack()) out.add(s.cardKey());
        return out;
    }

    @Override public void close() {
        closed = true;
        try { server.close(); } catch (IOException e) { /* already closed */ }
        RelayClient.Hosting r = relay;
        if (r != null) r.close();
        synchronized (this) {
            for (Seat s : seats) {
                if (s.link != null) s.link.leaveGame();          // the table is gone: the game must not run on behind it
                if (s.connection != null) {
                    s.connection.send(Wire.encode(new HostMessage.Goodbye("The host closed the table.")));
                    s.connection.close();
                }
            }
        }
    }
}
