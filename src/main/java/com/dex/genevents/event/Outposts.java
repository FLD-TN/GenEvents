package com.dex.genevents.event;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.season.WeekClock;
import com.dex.gencore.util.Text;
import com.dex.genclans.api.Clan;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.zone.Zones;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Cứ Điểm (owner 24-26/11/2026, after Pika GenPvP), ticked every server tick. Percentages are kept in hundredths
 * ({@link #FULL} = 100.00%).
 * <p>With an OUTPOST schedule (schedules.yml) they are fought only in its windows (12:00 + 21:00, 20 min); outside them
 * the owner has the buffs, inside them nobody has. No robbing phase (26/11/2026): when a window opens every Cứ Điểm is
 * Vô Chủ and every clan, the old owner too, claims from 0%. Every clan with someone on the platform gains
 * {@code claim-percent-per-second} divided by the number of clans there, at least {@code claim-min-percent-per-second}
 * (1 clan 1%/s, 2 clans 0.5, 3 clans 0.33, 4+ 0.25). A % never goes down in the window. The first clan at 100% wins and
 * the outpost is locked until the window closes; at the close the highest % wins, same % = who reached it first, nobody
 * has any % = neutral. The window owner winning = Giữ thành công, any other clan = Chiếm thành công.
 * <p>Without windows (always open) the old robbing phase still runs first ({@code rob-percent-per-player}).
 * Players without a clan cannot enter the outpost area. GAPPLE outposts give the leader a Golden Apple every buff-value
 * minutes held while a member is online, and one Enchanted Golden Apple per window for a capture or a hold (leader
 * offline or full = Kho bang hội; full vault = given later).
 */
public final class Outposts implements Listener {

    public static final int FULL = 10_000;

    public enum Phase { NEUTRAL, CAPPED, PROTECTED, CAPTURING, CAPPING, CONTESTED }

    /** A clan's claim on an ownerless outpost. */
    public static final class Claim {
        int pct;
        final long started;
        /** last time the clan stood alone on the platform */
        long seen;
        /** last milestone announced (25 / 50 / 75) */
        int milestone;
        /** when the claim reached its current % (same % at the close: who reached it first wins, owner 26/11/2026) */
        long reachedAt;
        /** hundredths not added yet (shared rates like 0.33%/s are not whole hundredths per tick) */
        double carry;

        Claim(int pct, long started) {
            this.pct = pct;
            this.started = started;
            this.seen = System.currentTimeMillis();
            this.reachedAt = started;
        }

        public int pct() {
            return pct;
        }
    }

    static final class St {
        UUID owner;
        long capturedAt;
        long protectedUntil;
        long nextGapple;
        int ownerPct = FULL;
        /** attacking clans of this attack (one "you started" message each) */
        final Set<UUID> attackers = new LinkedHashSet<>();
        long lastAlert;
        final LinkedHashMap<UUID, Claim> claims = new LinkedHashMap<>();
        /** the clan that lost it to the attackers: told every alert-seconds while others claim it */
        UUID lastOwner;
        /** the owner was taken down to 0%: clans claim it, the owner has no buffs until it pushes them all back */
        boolean claimPhase;
        /** the clan owning it when the window opened: only it can "hold" (Giữ thành công) */
        UUID windowOwner;
        /** taken by a clan in this window: no Giữ thành công any more (taking it back is a Chiếm thành công) */
        boolean lost;
        boolean holdRewarded;
        /** clans given the Chiếm thành công reward in this window (once each: no farming with a friendly clan) */
        final Set<UUID> captureRewarded = new HashSet<>();
        /** taken to 100% in this window: nobody fights it until the window closes */
        boolean locked;
        /** claim phase: 2+ clans on the platform, nobody gains (display) */
        boolean contested;
        /** players on the platform last tick (display) */
        List<Player> on = List.of();
    }

    private final GenEventsPlugin plugin;
    private final Map<String, St> states = new HashMap<>();
    private final Map<String, TextDisplay> holos = new HashMap<>();
    /** Middle of a held outpost (owner 29/11/2026): the leader's head and "Chủ nhân: <bang>". */
    private final Map<String, org.bukkit.entity.ItemDisplay> statueHeads = new HashMap<>();
    private final Map<String, TextDisplay> statueTexts = new HashMap<>();
    private final Map<String, String> statueKey = new HashMap<>();
    private final Map<String, String> holoText = new HashMap<>();
    /** player -> outpost area he is in (placeholders), refreshed every 10 ticks */
    private final Map<UUID, String> inArea = new HashMap<>();
    /** last "you need a clan" message */
    private final Map<UUID, Long> pushed = new HashMap<>();
    /** seconds on the platforms, written to the profile stats every minute */
    private final Map<UUID, Integer> seconds = new HashMap<>();
    private final File holoFile;
    private YamlConfiguration holoData;
    private long tick;

    public Outposts(GenEventsPlugin plugin) {
        this.plugin = plugin;
        this.holoFile = new File(plugin.getDataFolder(), "outpost-holograms.yml");
        this.holoData = YamlConfiguration.loadConfiguration(holoFile);
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    private Cfg gui() {
        return plugin.gui();
    }

    private List<Zones.Zone> zones() {
        return plugin.zones().of(Zones.Type.OUTPOST);
    }

    private St st(String id) {
        return states.computeIfAbsent(id, k -> new St());
    }

    // ------------------------------------------------------------------ load / save

    public void load() {
        states.clear();
        for (Zones.Zone z : zones()) {
            St s = st(z.id());
            s.owner = uuid(plugin.points().kv("outpost:" + z.id()));
            s.capturedAt = num(plugin.points().kv("outpost-at:" + z.id()));
            s.protectedUntil = num(plugin.points().kv("outpost-protect:" + z.id()));
            s.nextGapple = num(plugin.points().kv("outpost-gapple:" + z.id()));
            if (s.owner != null && !plugin.isClan(s.owner)) s.owner = null;
            s.lastOwner = s.owner != null ? null : uuid(plugin.points().kv("outpost-last:" + z.id()));
            s.claimPhase = s.owner != null && "1".equals(plugin.points().kv("outpost-claimphase:" + z.id()));
            if (s.claimPhase) s.ownerPct = 0;
            s.windowOwner = uuid(plugin.points().kv("outpost-window-owner:" + z.id()));
            s.lost = "1".equals(plugin.points().kv("outpost-window-lost:" + z.id()));
            s.locked = s.owner != null && "1".equals(plugin.points().kv("outpost-locked:" + z.id()));
            String claims = plugin.points().kv("outpost-claims:" + z.id());
            if ((s.owner == null || s.claimPhase) && claims != null && !claims.isBlank()) {
                for (String part : claims.split(";")) {
                    String[] f = part.split(":");
                    if (f.length != 3 && f.length != 4) continue;
                    UUID c = uuid(f[0]);
                    if (c == null || !plugin.isClan(c)) continue;
                    Claim cl = new Claim((int) Math.min(FULL - 1, num(f[1])), num(f[2]));
                    if (f.length == 4) cl.reachedAt = num(f[3]);
                    cl.milestone = milestoneAt(cl.pct);
                    s.claims.put(c, cl);
                }
            }
        }
    }

    /** Claims of ownerless outposts survive a restart. */
    public void saveClaims() {
        for (Zones.Zone z : zones()) {
            St s = states.get(z.id());
            // not loaded yet (start-up): never wipe the saved claims
            if (s == null) continue;
            StringBuilder b = new StringBuilder();
            for (Map.Entry<UUID, Claim> e : s.claims.entrySet()) {
                if (b.length() > 0) b.append(';');
                b.append(e.getKey()).append(':').append(e.getValue().pct).append(':').append(e.getValue().started)
                        .append(':').append(e.getValue().reachedAt);
            }
            String now = b.toString();
            String was = plugin.points().kv("outpost-claims:" + z.id());
            if (!now.equals(was == null ? "" : was)) plugin.points().kv("outpost-claims:" + z.id(), now);
        }
    }

    private static UUID uuid(String v) {
        try {
            return v == null || v.isBlank() ? null : UUID.fromString(v.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static long num(String v) {
        try {
            return v == null || v.isBlank() ? 0 : Long.parseLong(v.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private void setOwner(Zones.Zone z, St s, UUID owner) {
        // lost to attackers: that clan keeps hearing about the claims; taken: nobody "lost" it any more
        s.lastOwner = owner == null ? s.owner : null;
        plugin.points().kv("outpost-last:" + z.id(), s.lastOwner == null ? "" : s.lastOwner.toString());
        s.owner = owner;
        s.ownerPct = FULL;
        claimPhase(z, s, false);
        s.attackers.clear();
        s.claims.clear();
        long now = System.currentTimeMillis();
        s.capturedAt = owner == null ? 0 : now;
        s.protectedUntil = owner == null ? 0 : now + Math.max(0, cfg().longValue("outposts.protect-minutes", 0)) * 60_000L;
        s.nextGapple = owner == null ? 0 : now + gappleEvery(z);
        plugin.points().kv("outpost:" + z.id(), owner == null ? "" : owner.toString());
        plugin.points().kv("outpost-at:" + z.id(), String.valueOf(s.capturedAt));
        plugin.points().kv("outpost-protect:" + z.id(), String.valueOf(s.protectedUntil));
        plugin.points().kv("outpost-gapple:" + z.id(), String.valueOf(s.nextGapple));
        plugin.points().kv("outpost-claims:" + z.id(), "");
    }

    private void claimPhase(Zones.Zone z, St s, boolean on) {
        s.claimPhase = on;
        plugin.points().kv("outpost-claimphase:" + z.id(), on ? "1" : "");
    }

    // ------------------------------------------------------------------ reading

    public UUID owner(String id) {
        St s = states.get(id);
        return s == null ? null : s.owner;
    }

    public long capturedAt(String id) {
        St s = states.get(id);
        return s == null ? 0 : s.capturedAt;
    }

    /** Outposts whose buffs a clan has now: owned and not in the claim phase. */
    public List<Zones.Zone> ownedBy(UUID clan) {
        List<Zones.Zone> out = new ArrayList<>();
        // while a Cứ Điểm window is open nobody has the buffs (owner 25/11/2026)
        if (clan == null || (plugin.events().outpostWindowsUsed() && plugin.events().outpostWindowLeft() > 0)) return out;
        for (Zones.Zone z : zones()) {
            St s = states.get(z.id());
            if (s != null && clan.equals(s.owner) && !s.claimPhase) out.add(z);
        }
        return out;
    }

    public Phase phase(String id) {
        St s = states.get(id);
        if (s == null) return Phase.NEUTRAL;
        if (s.owner != null) {
            if (s.locked) return Phase.CAPPED;
            if (System.currentTimeMillis() < s.protectedUntil) return Phase.PROTECTED;
            // claim phase nobody has started yet: shown like a neutral outpost (it is Vô Chủ)
            if (s.claimPhase) return s.contested ? Phase.CONTESTED : s.claims.isEmpty() ? Phase.NEUTRAL : Phase.CAPPING;
            return s.ownerPct < FULL ? Phase.CAPTURING : Phase.CAPPED;
        }
        if (s.contested) return Phase.CONTESTED;
        return s.claims.isEmpty() ? Phase.NEUTRAL : Phase.CAPPING;
    }

    /** Milliseconds of protection left, 0 when none. */
    public long protectLeft(String id) {
        St s = states.get(id);
        return s == null || s.owner == null ? 0 : Math.max(0, s.protectedUntil - System.currentTimeMillis());
    }

    /** Claims, highest first; same %: who reached it first, then who started first. */
    public List<Map.Entry<UUID, Claim>> top(String id) {
        St s = states.get(id);
        if (s == null) return List.of();
        List<Map.Entry<UUID, Claim>> out = new ArrayList<>(s.claims.entrySet());
        out.sort((a, b) -> {
            int c = Integer.compare(b.getValue().pct, a.getValue().pct);
            if (c != 0) return c;
            c = Long.compare(a.getValue().reachedAt, b.getValue().reachedAt);
            return c != 0 ? c : Long.compare(a.getValue().started, b.getValue().started);
        });
        return out;
    }

    /** The outpost's % (hundredths): the owner's, else the leading claim. */
    public int percent(String id) {
        St s = states.get(id);
        if (s == null) return 0;
        if (s.owner != null && !s.claimPhase) return s.ownerPct;
        List<Map.Entry<UUID, Claim>> top = top(id);
        return top.isEmpty() ? 0 : top.get(0).getValue().pct;
    }

    /** The % a player sees: his clan's claim while claiming, else the outpost's. */
    public int percentFor(String id, UUID player) {
        St s = states.get(id);
        if (s != null && (s.owner == null || s.claimPhase) && player != null) {
            UUID c = plugin.clanOf(player);
            Claim cl = c == null ? null : s.claims.get(c);
            if (cl != null) return cl.pct;
        }
        return percent(id);
    }

    /** Clans attacking the owner right now (in order), or the leading claimer; empty when none. */
    public List<UUID> contenders(String id) {
        St s = states.get(id);
        if (s == null) return List.of();
        if (s.owner != null && !s.claimPhase) return phase(id) == Phase.CAPTURING ? List.copyOf(s.attackers) : List.of();
        List<UUID> out = new ArrayList<>();
        for (Map.Entry<UUID, Claim> e : top(id)) out.add(e.getKey());
        return out;
    }

    public static String pct(int hundredths) {
        return String.format(Locale.ROOT, "%.2f", hundredths / 100.0);
    }

    /** Outpost of the area a player is in, {@code null} when none. */
    public Zones.Zone areaOf(UUID player) {
        String id = player == null ? null : inArea.get(player);
        return id == null ? null : plugin.zones().get(id);
    }

    // ------------------------------------------------------------------ tick

    /** The outposts can be fought now: no windows in schedules.yml, or a window is open. */
    public boolean open() {
        return !plugin.events().outpostWindowsUsed() || plugin.events().outpostWindowLeft() > 0;
    }

    /**
     * A Cứ Điểm window closed: attacks stop (owner back to 100%); an owned outpost stays with its owner, one without
     * owner goes to the highest claim. {@code announce}: messages (false at start-up for a window the server missed).
     */
    public void windowClosed(boolean announce) {
        List<String> lines = new ArrayList<>();
        for (Zones.Zone z : zones()) {
            St s = st(z.id());
            s.contested = false;
            if (s.locked) {
                // taken to 100% in the window: decided (rewards given then)
                locked(z, s, false);
            } else if (s.owner != null && !s.claimPhase) {
                // never robbed down to 0%: the owner keeps it
                s.ownerPct = FULL;
                s.attackers.clear();
                if (announce) holdReward(z, s);
            } else {
                // claim phase: the highest % wins, same % = who reached it first (no edge for the old owner, owner
                // 26/11/2026); nobody has any % = neutral
                List<Map.Entry<UUID, Claim>> top = top(z.id());
                UUID winner = !top.isEmpty() && top.get(0).getValue().pct > 0 ? top.get(0).getKey() : null;
                if (winner == null) {
                    // robbed, then nobody claimed anything: the outpost becomes neutral (next window: claim at once)
                    UUID old = s.owner;
                    if (old != null) setOwner(z, s, null);
                    s.claims.clear();
                    plugin.points().kv("outpost-claims:" + z.id(), "");
                    if (announce && old != null) plugin.messages().broadcast("outpost-neutral", "name", z.name(),
                            "owner", plugin.clanName(old));
                } else if (announce) {
                    win(z, s, winner, false);
                } else {
                    if (!winner.equals(s.owner)) setOwner(z, s, winner);
                    claimPhase(z, s, false);
                    s.ownerPct = FULL;
                    s.claims.clear();
                    plugin.points().kv("outpost-claims:" + z.id(), "");
                }
            }
            // points: every outpost a clan holds when the window closes (owner 25/11/2026, no points per minute)
            long pts = cfg().longValue("points.outpost-hold", 50);
            if (announce && s.owner != null && pts > 0) plugin.addPoints(s.owner, pts, "outpost " + z.id());
            lines.add(Text.fill(plugin.messages().raw("outpost-closed-line"), "name", z.name(), "owner", ownerName(z.id()),
                    "points", s.owner != null && pts > 0 ? pts : 0));
        }
        if (!announce) return;
        plugin.messages().broadcast("outpost-closed", "next", plugin.events().nextOutpostClock());
        for (String line : lines) {
            for (Player p : Bukkit.getOnlinePlayers()) p.sendMessage(Text.color(line));
        }
    }

    /** Every server tick. */
    public void tick() {
        tick++;
        long now = System.currentTimeMillis();
        boolean open = open();
        int capRate = rate("outposts.rob-percent-per-player", 2.0);
        double claimPerSec = Math.max(0, cfg().num("outposts.claim-percent-per-second", 1.0));
        double claimMin = Math.max(0, cfg().num("outposts.claim-min-percent-per-second", 0.25));
        boolean windows = plugin.events().outpostWindowsUsed();
        boolean second = tick % 20 == 0;
        for (Zones.Zone z : zones()) {
            St s = st(z.id());
            if (s.owner != null && !plugin.isClan(s.owner)) setOwner(z, s, null);
            Map<UUID, List<Player>> byClan = new LinkedHashMap<>();
            List<Player> on = new ArrayList<>();
            for (Player p : z.players()) {
                if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) continue;
                UUID c = plugin.clanOf(p.getUniqueId());
                if (c == null) continue;
                on.add(p);
                byClan.computeIfAbsent(c, k -> new ArrayList<>()).add(p);
            }
            s.on = on;
            if (!open) {
                // closed: nobody attacks
                if (s.owner != null && !s.claimPhase) s.ownerPct = FULL;
            } else if (s.locked && s.owner != null) {
                // taken to 100% in this window: locked until it closes
                s.ownerPct = FULL;
            } else if (s.owner != null && !s.claimPhase && !windows) {
                // no windows (always open): the old robbing phase first
                attack(z, s, byClan, capRate, now);
            } else {
                // windows (owner 26/11/2026): no robbing, every window is a claim from 0% (started late, e.g. a
                // restart in the window: the claim phase starts now)
                if (s.owner != null && !s.claimPhase) startClaim(z, s);
                claim(z, s, byClan, claimPerSec, claimMin, now);
            }
            if (second) {
                for (Player p : on) seconds.merge(p.getUniqueId(), 1, Integer::sum);
                // claim phase: the gapple timer stops (holds where it was)
                // claim phase / window open (no buffs): the gapple timer stops
                // owner 26/11/2026: also stops while no member of the owning clan is online
                if (s.owner != null && (s.claimPhase || (open && plugin.events().outpostWindowsUsed())
                        || !anyOnline(s.owner))) s.nextGapple += 1000;
                else if (s.owner != null) gapple(z, s, now);
            }
        }
        if (tick % 10 == 0) {
            areas();
            actionbars();
            holograms();
        }
        if (second) pushOut();
        if (tick % 1200 == 0) {
            flushStats();
            owed();
            saveClaims();
        }
    }

    /** % per second from config -> hundredths per tick. */
    private int rate(String path) {
        return rate(path, 1.0);
    }

    private int rate(String path, double def) {
        return (int) Math.max(1, Math.round(cfg().num(path, def) * 100 / 20));
    }

    private void attack(Zones.Zone z, St s, Map<UUID, List<Player>> byClan, int rate, long now) {
        if (now < s.protectedUntil) {
            s.ownerPct = FULL;
            s.attackers.clear();
            return;
        }
        int attackers = 0;
        for (Map.Entry<UUID, List<Player>> e : byClan.entrySet()) {
            if (!e.getKey().equals(s.owner)) attackers += e.getValue().size();
        }
        if (attackers == 0) {
            if (s.ownerPct < FULL && !s.attackers.isEmpty()) sendClan(s.owner, "outpost-defended", "name", z.name());
            s.ownerPct = FULL;
            s.attackers.clear();
            return;
        }
        boolean fresh = s.attackers.isEmpty();
        for (UUID c : byClan.keySet()) {
            if (c.equals(s.owner) || !s.attackers.add(c)) continue;
            sendClan(c, "outpost-attack-start", "name", z.name(), "owner", plugin.clanName(s.owner));
            soundClan(c, "outposts.attack-sound");
        }
        // every robber counts (any clans, rob-max-players 0 = no limit); the owner's members never raise it back
        int cap = cfg().integer("outposts.rob-max-players", 0);
        int net = cap > 0 ? Math.min(attackers, cap) : attackers;
        s.ownerPct = Math.max(0, s.ownerPct - net * rate);
        long every = Math.max(1, cfg().longValue("outposts.alert-seconds", 15)) * 1000L;
        if (fresh || now - s.lastAlert >= every) {
            s.lastAlert = now;
            List<String> names = new ArrayList<>();
            for (UUID c : s.attackers) if (byClan.containsKey(c)) names.add(plugin.clanName(c));
            sendClan(s.owner, "outpost-under-attack", "name", z.name(), "clan", String.join("&7, ", names),
                    "percent", pct(s.ownerPct));
            soundClan(s.owner, "outposts.alert-sound");
        }
        if (s.ownerPct > 0) return;
        // 0%: the owner keeps it but loses the buffs; the clans now claim it
        s.claims.clear();
        claimPhase(z, s, true);
        plugin.messages().broadcast("outpost-lost", "name", z.name(), "owner", plugin.clanName(s.owner));
    }

    /** Highest milestone (outposts.claim-milestones, in %) reached by a claim, 0 when none. */
    private int milestoneAt(int hundredths) {
        int best = 0;
        for (String m : cfg().list("outposts.claim-milestones")) {
            try {
                int v = Integer.parseInt(m.trim());
                if (v > 0 && v < 100 && v * 100 <= hundredths && v > best) best = v;
            } catch (NumberFormatException ignored) {
                // not a number
            }
        }
        return best;
    }

    /** The window opened (or the server started in it): the outpost is Vô Chủ and every clan claims from 0%. */
    private void startClaim(Zones.Zone z, St s) {
        s.claims.clear();
        s.attackers.clear();
        s.contested = false;
        s.ownerPct = 0;
        if (s.owner != null) claimPhase(z, s, true);
        plugin.points().kv("outpost-claims:" + z.id(), "");
    }

    /**
     * Claim (owner 26/11/2026): every clan, the old owner too, has its own % from 0. Every clan with someone on the
     * platform gains claim-percent-per-second divided by the number of clans there, never less than
     * claim-min-percent-per-second (1 clan 1%/s, 2 clans 0.5, 3 clans 0.33, 4 and more 0.25). A % never goes down in
     * the window. The first clan at 100% wins (same tick: who reached it first, then who started first).
     */
    private void claim(Zones.Zone z, St s, Map<UUID, List<Player>> byClan, double perSec, double min, long now) {
        s.contested = byClan.size() > 1;
        if (byClan.isEmpty()) {
            claimAlert(z, s, byClan, now);
            return;
        }
        double each = Math.max(min, perSec / byClan.size());
        double perTick = each * 100 / 20;
        for (UUID c : byClan.keySet()) {
            Claim cl = s.claims.get(c);
            if (cl == null) {
                cl = new Claim(0, now);
                s.claims.put(c, cl);
                plugin.messages().broadcast("outpost-claim-start", "name", z.name(), "clan", plugin.clanName(c));
            }
            cl.seen = now;
            cl.carry += perTick;
            int add = (int) cl.carry;
            cl.carry -= add;
            if (add <= 0) continue;
            cl.pct = Math.min(FULL, cl.pct + add);
            cl.reachedAt = now;
            int m = milestoneAt(cl.pct);
            if (m > cl.milestone) {
                cl.milestone = m;
                // milestones: only the players in the Cứ Điểm world (no chat spam elsewhere)
                World w = Bukkit.getWorld(z.world());
                if (w != null) {
                    for (Player p : w.getPlayers()) {
                        plugin.messages().send(p, "outpost-claim-progress", "name", z.name(), "clan", plugin.clanName(c),
                                "percent", m);
                    }
                }
            }
        }
        claimAlert(z, s, byClan, now);
        List<Map.Entry<UUID, Claim>> top = top(z.id());
        if (!top.isEmpty() && top.get(0).getValue().pct >= FULL) win(z, s, top.get(0).getKey(), true);
    }

    /**
     * {@code clan} wins the outpost: 100% first ({@code lock}: nobody fights it until the window closes) or the highest
     * % when it closes. The clan owning it when the window opened = Giữ thành công, any other = Chiếm thành công.
     */
    private void win(Zones.Zone z, St s, UUID clan, boolean lock) {
        boolean held = clan.equals(s.owner) || (plugin.events().outpostWindowsUsed() && clan.equals(s.windowOwner) && !s.lost);
        if (clan.equals(s.owner)) {
            // same owner: keeps its time held and gapple timer
            claimPhase(z, s, false);
            s.ownerPct = FULL;
            s.attackers.clear();
            s.claims.clear();
            plugin.points().kv("outpost-claims:" + z.id(), "");
        } else {
            setOwner(z, s, clan);
        }
        s.contested = false;
        // without windows (always open) the outpost is fought again at once
        if (lock && plugin.events().outpostWindowsUsed()) locked(z, s, true);
        plugin.messages().broadcast(held ? "outpost-held" : "outpost-captured", "name", z.name(), "clan",
                plugin.clanName(clan), "minutes", cfg().longValue("outposts.protect-minutes", 0));
        soundClan(clan, "outposts.captured-sound");
        // owner 29/11/2026: reached 100% on the platform = big title for the clan's players there (a win at the
        // window's close, highest % while they are elsewhere: the chat line only)
        if (lock) {
            String title = gui().str(held ? "outpost-display.title.held" : "outpost-display.title.captured",
                    held ? "&a&lGIỮ THÀNH CÔNG" : "&a&lCHIẾM THÀNH CÔNG");
            String sub = Text.fill(gui().str("outpost-display.title.captured-sub", "%name%"), "name", z.name());
            for (Player p : z.players()) {
                if (clan.equals(plugin.clanOf(p.getUniqueId()))) Titles.once(p, title, sub);
            }
        }
        if (held) holdReward(z, s);
        else captureReward(z, clan);
    }

    private void locked(Zones.Zone z, St s, boolean on) {
        s.locked = on;
        plugin.points().kv("outpost-locked:" + z.id(), on ? "1" : "");
    }

    /** The owner (claim phase) hears every alert-seconds who is claiming it and how far the leader is. */
    private void claimAlert(Zones.Zone z, St s, Map<UUID, List<Player>> byClan, long now) {
        UUID target = s.owner != null ? s.owner : s.lastOwner;
        if (target == null || !plugin.isClan(target)) return;
        List<String> names = new ArrayList<>();
        int best = 0;
        for (UUID c : byClan.keySet()) {
            if (c.equals(target)) continue;
            names.add(plugin.clanName(c));
            Claim cl = s.claims.get(c);
            if (cl != null) best = Math.max(best, cl.pct);
        }
        long every = Math.max(1, cfg().longValue("outposts.alert-seconds", 15)) * 1000L;
        if (names.isEmpty() || now - s.lastAlert < every) return;
        s.lastAlert = now;
        sendClan(target, "outpost-under-claim", "name", z.name(), "clan", String.join("&7, ", names),
                "percent", pct(best));
        soundClan(target, "outposts.alert-sound");
    }

    private void sendClan(UUID clan, String key, Object... ph) {
        for (UUID m : plugin.members(clan)) {
            Player p = Bukkit.getPlayer(m);
            if (p != null) plugin.messages().send(p, key, ph);
        }
    }

    private void soundClan(UUID clan, String path) {
        String sound = cfg().str(path + ".sound", "");
        if (sound.isBlank()) return;
        float vol = (float) cfg().num(path + ".volume", 1.0);
        float pitch = (float) cfg().num(path + ".pitch", 1.0);
        for (UUID m : plugin.members(clan)) {
            Player p = Bukkit.getPlayer(m);
            if (p != null) p.playSound(p.getLocation(), sound.toLowerCase(Locale.ROOT), SoundCategory.MASTER, vol, pitch);
        }
    }

    // ------------------------------------------------------------------ gapple

    private long gappleEvery(Zones.Zone z) {
        return (long) (Math.max(1, z.buffValue()) * 60_000L);
    }

    /** GAPPLE: one apple for the leader every buff-value minutes the clan holds the outpost. */
    private void gapple(Zones.Zone z, St s, long now) {
        if (z.buff() != Zones.Buff.GAPPLE) return;
        if (s.nextGapple <= 0) s.nextGapple = now + gappleEvery(z);
        if (now < s.nextGapple) return;
        s.nextGapple = now + gappleEvery(z);
        plugin.points().kv("outpost-gapple:" + z.id(), String.valueOf(s.nextGapple));
        give(s.owner, material("outposts.gapple.item", Material.GOLDEN_APPLE),
                Math.max(1, cfg().integer("outposts.gapple.amount", 1)), z.name(), false);
    }

    /**
     * Outpost just taken to 100% (every Cứ Điểm; only GAPPLE gives the apple): Chiếm thành công, also for the clan that
     * owned it when the window opened and takes it back. Once per clan per window.
     */
    private void captureReward(Zones.Zone z, UUID clan) {
        if (clan == null) return;
        St s = st(z.id());
        if (clan.equals(s.windowOwner) && !s.lost) {
            holdReward(z, s);
            return;
        }
        if (!s.lost) {
            s.lost = true;
            plugin.points().kv("outpost-window-lost:" + z.id(), "1");
        }
        if (!s.captureRewarded.add(clan)) return;
        int n = cfg().integer("outposts.gapple.capture-amount", 1);
        if (z.buff() != Zones.Buff.GAPPLE || n <= 0) {
            sendClan(clan, "outpost-capture-done", "name", z.name());
        } else {
            give(clan, material("outposts.gapple.capture-item", Material.ENCHANTED_GOLDEN_APPLE), n, z.name(), false,
                    "outpost-capture");
        }
    }

    /**
     * Outpost held (Giữ thành công; every Cứ Điểm, only GAPPLE gives the apple): the clan owning it when the window
     * opened still owns it when the window closes and nobody took it in between.
     */
    private void holdReward(Zones.Zone z, St s) {
        if (s.owner == null || !s.owner.equals(s.windowOwner) || s.lost || s.holdRewarded) return;
        s.holdRewarded = true;
        int n = cfg().integer("outposts.gapple.capture-amount", 1);
        if (z.buff() != Zones.Buff.GAPPLE || n <= 0) {
            sendClan(s.owner, "outpost-hold-done", "name", z.name());
        } else {
            give(s.owner, material("outposts.gapple.capture-item", Material.ENCHANTED_GOLDEN_APPLE), n, z.name(), false,
                    "outpost-hold");
        }
    }

    /** A Cứ Điểm window opened: the current owners are the ones who can hold; rewards can be earned again. */
    public void windowOpened() {
        for (Zones.Zone z : zones()) {
            St s = st(z.id());
            s.holdRewarded = false;
            s.captureRewarded.clear();
            s.lost = false;
            s.contested = false;
            if (s.locked) locked(z, s, false);
            plugin.points().kv("outpost-window-lost:" + z.id(), "");
            s.windowOwner = s.owner;
            plugin.points().kv("outpost-window-owner:" + z.id(), s.owner == null ? "" : s.owner.toString());
            // no robbing phase (owner 26/11/2026): Vô Chủ at once, everybody from 0%
            startClaim(z, s);
        }
    }

    private Material material(String path, Material def) {
        Material m = Material.matchMaterial(cfg().str(path, def.name()));
        return m == null || !m.isItem() ? def : m;
    }

    /** Display name of a reward item: outpost-display.items.<MATERIAL>. */
    private String itemName(Material m) {
        return gui().str("outpost-display.items." + m.name(), m == Material.ENCHANTED_GOLDEN_APPLE ? "&dEnchanted Golden Apple"
                : m == Material.GOLDEN_APPLE ? "&eGolden Apple" : "&f" + m.name());
    }

    /** "Cứ Điểm <name>" for the clan history (gui.yml points-log.outpost-reward). */
    private String source(String outpostName) {
        return Text.fill(gui().str("points-log.outpost-reward", "Cứ Điểm %name%"), "name", outpostName + "&r");
    }

    private boolean anyOnline(UUID clan) {
        for (UUID m : plugin.members(clan)) if (Bukkit.getPlayer(m) != null) return true;
        return false;
    }

    /** Leader's inventory, else Kho bang hội, else kept for later ({@code outpost-owed:<clan>:<MATERIAL>}). */
    private void give(UUID clan, Material item, int amount, String from, boolean retry) {
        give(clan, item, amount, from, retry, "outpost-gapple");
    }

    /** {@code key}-leader / {@code key}-vault: the messages (outpost-gapple, outpost-capture, outpost-hold). */
    private void give(UUID clan, Material item, int amount, String from, boolean retry, String key) {
        Clan c = plugin.clan(clan).orElse(null);
        if (c == null) return;
        Player leader = Bukkit.getPlayer(c.leader());
        String name = itemName(item);
        int left = amount;
        if (leader != null) {
            var rest = leader.getInventory().addItem(new ItemStack(item, left)).values();
            int given = left - rest.stream().mapToInt(ItemStack::getAmount).sum();
            left -= given;
            if (given > 0) {
                plugin.messages().send(leader, key + "-leader", "name", from, "amount", given, "item", name);
                try {
                    plugin.clanService().logReward(clan, leader.getUniqueId(), new ItemStack(item, given), source(from));
                } catch (NoSuchMethodError | AbstractMethodError older) {
                    // GenClans older than the history API
                }
            }
        }
        if (left > 0) {
            ItemStack rest;
            try {
                rest = plugin.clanService().depositVault(clan, new ItemStack(item, left), source(from));
            } catch (NoSuchMethodError | AbstractMethodError older) {
                rest = plugin.clanService().depositVault(clan, new ItemStack(item, left));
            }
            int stored = left - (rest == null ? 0 : rest.getAmount());
            left -= stored;
            if (stored > 0) sendClan(clan, key + "-vault", "name", from, "amount", stored, "item", name);
        }
        if (left > 0) {
            String owedKey = "outpost-owed:" + clan + ":" + item.name();
            long owed = num(plugin.points().kv(owedKey));
            if (owed == 0 && !retry) sendClan(clan, "outpost-gapple-full", "name", from, "item", name);
            plugin.points().kv(owedKey, String.valueOf(owed + left));
        }
    }

    /** Every minute: apples that did not fit before go to the leader / vault when there is room now. */
    private void owed() {
        for (Clan c : plugin.clanService().clans()) {
            // older jars kept Enchanted Golden Apples under outpost-owed:<clan>
            String old = "outpost-owed:" + c.uuid();
            long legacy = num(plugin.points().kv(old));
            if (legacy > 0) {
                String key = old + ":" + Material.ENCHANTED_GOLDEN_APPLE.name();
                plugin.points().kv(key, String.valueOf(num(plugin.points().kv(key)) + legacy));
                plugin.points().kv(old, "");
            }
            for (Material m : new Material[]{Material.GOLDEN_APPLE, Material.ENCHANTED_GOLDEN_APPLE,
                    material("outposts.gapple.item", Material.GOLDEN_APPLE),
                    material("outposts.gapple.capture-item", Material.ENCHANTED_GOLDEN_APPLE)}) {
                String key = "outpost-owed:" + c.uuid() + ":" + m.name();
                long owed = num(plugin.points().kv(key));
                if (owed <= 0) continue;
                int batch = (int) Math.min(owed, 64);
                plugin.points().kv(key, String.valueOf(owed - batch));
                give(c.uuid(), m, batch, "Cứ Điểm", true);
            }
        }
    }

    // ------------------------------------------------------------------ area: no clan = pushed out

    private boolean needsClan(Player p) {
        if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) return false;
        if (p.hasPermission("genevents.outpost.bypass")) return false;
        UUID c = plugin.clanOf(p.getUniqueId());
        return c == null || !plugin.isClan(c);
    }

    private Zones.Zone areaAt(Location l) {
        if (l == null || l.getWorld() == null) return null;
        for (Zones.Zone z : zones()) {
            if (z.world().equals(l.getWorld().getName()) && z.inArea(l)) return z;
        }
        return null;
    }

    private void needClan(Player p) {
        long now = System.currentTimeMillis();
        Long last = pushed.get(p.getUniqueId());
        if (last != null && now - last < 3000) return;
        pushed.put(p.getUniqueId(), now);
        plugin.messages().send(p, "outpost-need-clan");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location to = event.getTo();
        Location from = event.getFrom();
        if (to.getBlockX() == from.getBlockX() && to.getBlockY() == from.getBlockY() && to.getBlockZ() == from.getBlockZ()) return;
        if (areaAt(to) == null || areaAt(from) != null || !needsClan(event.getPlayer())) return;
        event.setCancelled(true);
        needClan(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (areaAt(event.getTo()) == null || areaAt(event.getFrom()) != null || !needsClan(event.getPlayer())) return;
        event.setCancelled(true);
        needClan(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID u = event.getPlayer().getUniqueId();
        inArea.remove(u);
        pushed.remove(u);
    }

    /** Every second: someone without a clan still inside (left the clan there, joined inside) is thrown out. */
    private void pushOut() {
        for (Zones.Zone z : zones()) {
            World w = Bukkit.getWorld(z.world());
            if (w == null) continue;
            for (Player p : w.getPlayers()) {
                if (!z.inArea(p.getLocation()) || !needsClan(p)) continue;
                int[] b = z.areaBox();
                Vector c = new Vector((b[0] + b[3]) / 2.0 + 0.5, p.getLocation().getY(), (b[2] + b[5]) / 2.0 + 0.5);
                Vector v = p.getLocation().toVector().subtract(c).setY(0);
                if (v.lengthSquared() < 0.01) v = new Vector(1, 0, 0);
                p.setVelocity(v.normalize().multiply(1.6).setY(0.5));
                needClan(p);
            }
        }
    }

    // ------------------------------------------------------------------ display

    private void areas() {
        inArea.clear();
        for (Zones.Zone z : zones()) {
            World w = Bukkit.getWorld(z.world());
            if (w == null) continue;
            for (Player p : w.getPlayers()) {
                if (!inArea.containsKey(p.getUniqueId()) && z.inArea(p.getLocation())) inArea.put(p.getUniqueId(), z.id());
            }
        }
    }

    /** State text: {@code outpost-display.states[-upper].<phase>}. */
    public String state(String id, boolean upper) {
        if (!open()) {
            return Text.fill(gui().str("outpost-display." + (upper ? "states-upper." : "states.") + "closed",
                    upper ? "&7ĐANG ĐÓNG" : "&7Đang đóng &8(mở lúc %open%)"), "open", plugin.events().nextOutpostClock());
        }
        Phase ph = phase(id);
        String path = "outpost-display." + (upper ? "states-upper." : "states.") + ph.name().toLowerCase(Locale.ROOT);
        String def = switch (ph) {
            case NEUTRAL -> upper ? "&7TRUNG LẬP" : "&7Trung lập";
            case CAPPED, PROTECTED -> upper ? "&aĐÃ CHIẾM" : "&aĐã chiếm";
            case CAPTURING -> upper ? "&cĐANG CƯỚP" : "&cĐang cướp";
            case CAPPING -> upper ? "&eĐANG CHIẾM" : "&eĐang chiếm";
            case CONTESTED -> upper ? "&cTRANH CHẤP" : "&cĐang tranh chấp";
        };
        return Text.fill(gui().str(path, def), "time", WeekClock.duration(protectLeft(id)));
    }

    /** Owner shown on holo / scoreboard / menu: robbed down to 0% (claim phase) = Vô Chủ. */
    public String ownerName(String id) {
        UUID o = owner(id);
        St s = states.get(id);
        return o == null || (s != null && s.claimPhase) ? gui().str("outpost-display.nobody", "&7Vô Chủ") : plugin.clanName(o);
    }

    /** Reward lines of an outpost ({@code outpost-display.rewards.<buff>}, %value%). */
    public List<String> rewards(Zones.Zone z) {
        String v = com.dex.gencore.util.Numbers.format(z.buffValue());
        // GEN_MONEY 1.15 = +15%
        String bonus = com.dex.gencore.util.Numbers.format(Math.round((z.buffValue() - 1) * 1000) / 10.0);
        return Text.fill(gui().list("outpost-display.rewards." + z.buff().name().toLowerCase(Locale.ROOT)),
                "value", v, "bonus", bonus);
    }

    private void actionbars() {
        for (Zones.Zone z : zones()) {
            St s = states.get(z.id());
            if (s == null) continue;
            boolean prot = phase(z.id()) == Phase.PROTECTED;
            boolean open = open();
            for (Player p : z.players()) {
                UUID c = plugin.clanOf(p.getUniqueId());
                String text;
                if (!open) {
                    text = Text.fill(gui().str("outpost-display.actionbar-closed",
                                    "&6CỨ ĐIỂM &7➜ %name% &8| &fĐang đóng. Mở chiếm sau &e%time% &8|"),
                            "name", z.name(), "open", plugin.events().nextOutpostClock(),
                            "time", com.dex.genevents.PapiHook.windowTime(Math.max(0, plugin.events().untilOutpostWindow())));
                } else if (prot && (c == null || !c.equals(s.owner))) {
                    text = Text.fill(gui().str("outpost-display.actionbar-protected",
                                    "&6CỨ ĐIỂM &7➜ %name% &8| &fĐang được bảo vệ. Thử lại sau &e%time% &8|"),
                            "name", z.name(), "time", WeekClock.duration(protectLeft(z.id())));
                } else {
                    text = Text.fill(gui().str("outpost-display.actionbar",
                                    "&6CỨ ĐIỂM &7➜ %name% &8| &fTrạng thái: %state% &7· &f%percent%% &8|"),
                            "name", z.name(), "state", state(z.id(), true), "percent", pct(percentFor(z.id(), p.getUniqueId())));
                }
                p.sendActionBar(Text.color(text));
                // owner 29/11/2026: title while claiming - alone (only his clan) = Đang chiếm + his %, another clan
                // there too = TRANH CHẤP
                boolean claiming = open && !prot && !s.locked && c != null && (s.owner == null || s.claimPhase);
                if (!claiming) continue;
                boolean others = false;
                for (Player o : s.on) {
                    if (!c.equals(plugin.clanOf(o.getUniqueId()))) {
                        others = true;
                        break;
                    }
                }
                if (others) {
                    Titles.live(p, gui().str("outpost-display.title.contested", "&c&lTRANH CHẤP"),
                            gui().str("outpost-display.title.contested-sub", "&eCó người khác ở trong vùng"));
                } else {
                    Titles.live(p, Text.fill(gui().str("outpost-display.title.capturing", "&b&lĐANG CHIẾM"), "name", z.name()),
                            Text.fill(gui().str("outpost-display.title.capturing-sub", "&eTiến độ hiện tại: %percent%%"),
                                    "name", z.name(), "percent", pct(percentFor(z.id(), p.getUniqueId()))));
                }
            }
        }
    }

    private Location holoAt(Zones.Zone z) {
        World w = Bukkit.getWorld(z.world());
        if (w == null) return null;
        if (holoData.isSet(z.id() + ".x")) {
            return new Location(w, holoData.getDouble(z.id() + ".x"), holoData.getDouble(z.id() + ".y"),
                    holoData.getDouble(z.id() + ".z"), (float) holoData.getDouble(z.id() + ".yaw", 0), 0);
        }
        Location c = z.center();
        if (c == null) return null;
        c.setY(z.box()[4] + 1 + cfg().num("outposts.hologram.offset-y", 3.0));
        c.setYaw((float) cfg().num("outposts.hologram.yaw", 0));
        return c;
    }

    /** /ge holo outpost: moves an outpost's hologram ({@code null} = back over the platform). */
    public void move(Zones.Zone z, Location to) {
        if (to == null) {
            holoData.set(z.id(), null);
        } else {
            holoData.set(z.id() + ".x", to.getX());
            holoData.set(z.id() + ".y", to.getY());
            holoData.set(z.id() + ".z", to.getZ());
            // billboard FIXED: the text faces the admin who placed it
            holoData.set(z.id() + ".yaw", (double) ((to.getYaw() + 180) % 360));
        }
        try {
            holoData.save(holoFile);
        } catch (IOException ex) {
            plugin.getLogger().warning("Cannot save outpost-holograms.yml: " + ex.getMessage());
        }
        TextDisplay d = holos.remove(z.id());
        if (d != null) d.remove();
        holoText.remove(z.id());
        holograms();
    }

    private void holograms() {
        Set<String> ids = new HashSet<>();
        for (Zones.Zone z : zones()) {
            ids.add(z.id());
            Location at = holoAt(z);
            TextDisplay d = holos.get(z.id());
            if (at == null || !at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) {
                if (d != null) d.remove();
                holos.remove(z.id());
                holoText.remove(z.id());
                continue;
            }
            if (d == null || !d.isValid()) {
                d = at.getWorld().spawn(at, TextDisplay.class, e -> {
                    e.setPersistent(false);
                    style(e);
                });
                holos.put(z.id(), d);
                holoText.remove(z.id());
            }
            List<String> lines = new ArrayList<>();
            String window = com.dex.genevents.PapiHook.windowLine(plugin);
            for (String line : gui().list("outpost-display.hologram")) {
                // the window line, left out without windows
                if (line.trim().equals("%window%") && window.isEmpty()) continue;
                if (line.contains("%reward%")) {
                    for (String r : rewards(z)) lines.add(line.replace("%reward%", r));
                    continue;
                }
                lines.add(Text.fill(line, "name", z.name(), "owner", ownerName(z.id()), "state", state(z.id(), false),
                        "percent", pct(percent(z.id())), "window", window));
            }
            String text = String.join("\n", lines);
            if (!text.equals(holoText.get(z.id()))) {
                d.text(Text.color(text));
                holoText.put(z.id(), text);
            }
        }
        for (String id : List.copyOf(holos.keySet())) {
            if (ids.contains(id)) continue;
            TextDisplay d = holos.remove(id);
            if (d != null) d.remove();
            holoText.remove(id);
        }
        statues(ids);
    }

    /** The owner statue of every held outpost (Vô Chủ / robbed to 0% = none). */
    private void statues(Set<String> ids) {
        boolean on = gui().bool("outpost-display.owner-statue.enabled", true);
        for (Zones.Zone z : zones()) {
            UUID o = owner(z.id());
            St st = states.get(z.id());
            Location c = z.center();
            boolean show = on && o != null && (st == null || !st.claimPhase) && c != null
                    && c.getWorld().isChunkLoaded(c.getBlockX() >> 4, c.getBlockZ() >> 4);
            UUID leader = null;
            if (show && plugin.clanService() != null) {
                leader = plugin.clanService().clan(o).map(com.dex.genclans.api.Clan::leader).orElse(null);
            }
            if (!show || leader == null) {
                removeStatue(z.id());
                continue;
            }
            // owner 29/11/2026: heights from the platform surface under the middle (the zone's top can be far above it,
            // so head-height seemed to do nothing); any setting change rebuilds the statue at the next refresh
            Location base = surface(z, c);
            double headH = gui().num("outpost-display.owner-statue.head-height", 0.7);
            double textH = gui().num("outpost-display.owner-statue.text-height", 1.6);
            float scale = (float) gui().num("outpost-display.owner-statue.head-scale", 1.4);
            double turnDeg = gui().num("outpost-display.owner-statue.head-turn", 180);
            String key = o + ":" + leader + ":" + ownerName(z.id()) + ":" + base.getY() + ":" + headH + ":" + textH + ":"
                    + scale + ":" + turnDeg + ":" + gui().str("outpost-display.owner-statue.text", "");
            org.bukkit.entity.ItemDisplay head = statueHeads.get(z.id());
            TextDisplay text = statueTexts.get(z.id());
            if (key.equals(statueKey.get(z.id())) && head != null && head.isValid() && text != null && text.isValid()) continue;
            removeStatue(z.id());
            org.bukkit.inventory.ItemStack skull = new org.bukkit.inventory.ItemStack(org.bukkit.Material.PLAYER_HEAD);
            if (skull.getItemMeta() instanceof org.bukkit.inventory.meta.SkullMeta sm) {
                sm.setOwningPlayer(Bukkit.getOfflinePlayer(leader));
                skull.setItemMeta(sm);
            }
            Location hAt = base.clone().add(0, headH, 0);
            head = c.getWorld().spawn(hAt, org.bukkit.entity.ItemDisplay.class, e -> {
                e.setPersistent(false);
                e.setItemStack(skull);
                e.setBillboard(org.bukkit.entity.Display.Billboard.VERTICAL);
                // owner 29/11/2026: the face looked away from the player (billboard turns the back of the head item to
                // the camera): turned head-turn degrees (180) so the face looks at whoever looks at it
                float turn = (float) Math.toRadians(turnDeg);
                e.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(),
                        new org.joml.Quaternionf().rotationY(turn), new org.joml.Vector3f(scale, scale, scale),
                        new org.joml.Quaternionf()));
            });
            Location tAt = base.clone().add(0, textH, 0);
            String line = Text.fill(gui().str("outpost-display.owner-statue.text", "&fChủ nhân: %owner%"), "owner", ownerName(z.id()));
            text = c.getWorld().spawn(tAt, TextDisplay.class, e -> {
                e.setPersistent(false);
                e.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
                e.setShadowed(true);
                e.text(Text.color(line));
            });
            statueHeads.put(z.id(), head);
            statueTexts.put(z.id(), text);
            statueKey.put(z.id(), key);
        }
        for (String id : List.copyOf(statueHeads.keySet())) if (!ids.contains(id)) removeStatue(id);
    }

    /** The top of the highest solid block under the zone's middle (inside the zone), else the zone's top. */
    private static Location surface(Zones.Zone z, Location c) {
        int[] b = z.box();
        World w = c.getWorld();
        for (int y = b[4]; y >= b[1]; y--) {
            if (w.getBlockAt(c.getBlockX(), y, c.getBlockZ()).getType().isSolid()) {
                Location l = c.clone();
                l.setY(y + 1);
                return l;
            }
        }
        return c.clone();
    }

    private void removeStatue(String id) {
        var h = statueHeads.remove(id);
        if (h != null) h.remove();
        var t = statueTexts.remove(id);
        if (t != null) t.remove();
        statueKey.remove(id);
    }

    /**
     * Looks of the outpost hologram ({@code outposts.hologram}): text display with a background panel like Pika.
     * background = #AARRGGBB (AA = opacity) or none; billboard CENTER / FIXED / VERTICAL / HORIZONTAL.
     */
    private void style(TextDisplay e) {
        Cfg c = cfg();
        Display.Billboard bb;
        try {
            bb = Display.Billboard.valueOf(c.str("outposts.hologram.billboard", "CENTER").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            bb = Display.Billboard.CENTER;
        }
        e.setBillboard(bb);
        e.setBackgroundColor(argb(c.str("outposts.hologram.background", "#40000000")));
        e.setShadowed(c.bool("outposts.hologram.text-shadow", true));
        e.setSeeThrough(c.bool("outposts.hologram.see-through", false));
        e.setLineWidth(Math.max(50, c.integer("outposts.hologram.line-width", 400)));
        e.setAlignment(alignment(c.str("outposts.hologram.alignment", "CENTER")));
        float scale = (float) Math.max(0.1, c.num("outposts.hologram.scale", 1.0));
        e.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(),
                new org.joml.AxisAngle4f(), new org.joml.Vector3f(scale, scale, scale), new org.joml.AxisAngle4f()));
        e.setViewRange((float) Math.max(0.1, c.num("outposts.hologram.view-range", 1.0)));
    }

    private static TextDisplay.TextAlignment alignment(String v) {
        try {
            return TextDisplay.TextAlignment.valueOf(v.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return TextDisplay.TextAlignment.CENTER;
        }
    }

    /** "#AARRGGBB" / "#RRGGBB" (opaque) / "none" = transparent. */
    static Color argb(String v) {
        String h = v == null ? "" : v.trim().replace("#", "").replace("&", "");
        if (h.isEmpty() || h.equalsIgnoreCase("none")) return Color.fromARGB(0, 0, 0, 0);
        try {
            long n = Long.parseLong(h, 16);
            if (h.length() <= 6) n |= 0xFF000000L;
            return Color.fromARGB((int) (n >>> 24) & 0xFF, (int) (n >>> 16) & 0xFF, (int) (n >>> 8) & 0xFF, (int) n & 0xFF);
        } catch (NumberFormatException ex) {
            return Color.fromARGB(0x40, 0, 0, 0);
        }
    }

    /** Plugin off / reload: holograms go. */
    public void clear() {
        for (TextDisplay d : holos.values()) if (d != null) d.remove();
        holos.clear();
        for (String id : List.copyOf(statueHeads.keySet())) removeStatue(id);
        holoText.clear();
    }

    public void reload() {
        holoData = YamlConfiguration.loadConfiguration(holoFile);
        clear();
    }

    // ------------------------------------------------------------------ placeholders

    /**
     * {@code %genevents_op_<key>%}: the outpost area the player is in. here (true/false), name, owner, state,
     * state_upper, percent, my_percent, status, sbreward_<n>, claiming (true in the claim phase, contested too), reward_<n>, top_<n>_name, top_<n>_percent (with %).
     */
    public String placeholder(UUID player, String key) {
        Zones.Zone z = areaOf(player);
        if (key.equals("here")) return String.valueOf(z != null);
        if (z == null) return "";
        return field(z, player, key);
    }

    /** {@code %genevents_outpost_<id>_<field>%}: name, owner, state, state_upper, percent, x, z, line. */
    public String outpostField(Zones.Zone z, UUID player, String field) {
        if (field.equals("x") || field.equals("z")) {
            Location c = z.center();
            return c == null ? "?" : String.valueOf(field.equals("x") ? c.getBlockX() : c.getBlockZ());
        }
        if (field.equals("line")) {
            Location c = z.center();
            // outside the window: who holds it instead of "Đang đóng" on every line
            String line = open() ? gui().str("outpost-display.scoreboard-line", "%name% &7➜ %state%")
                    : gui().str("outpost-display.scoreboard-line-closed", "%name% &7➜ %owner%");
            return Text.legacy(Text.fill(line,
                    "name", z.name(), "state", state(z.id(), false), "owner", ownerName(z.id()),
                    "percent", pct(percent(z.id())), "x", c == null ? "?" : c.getBlockX(), "z", c == null ? "?" : c.getBlockZ()));
        }
        return field(z, player, field);
    }

    private String field(Zones.Zone z, UUID player, String key) {
        switch (key) {
            case "name":
                return Text.legacy(z.name());
            case "owner":
                return Text.legacy(ownerName(z.id()));
            case "state":
                return Text.legacy(state(z.id(), false));
            case "state_upper":
                return Text.legacy(state(z.id(), true));
            case "percent":
                return pct(percent(z.id()));
            case "my_percent":
                return pct(percentFor(z.id(), player));
            case "status":
                // closed: no % (meaningless outside the window)
                return Text.legacy(open()
                        ? Text.fill(gui().str("outpost-display.status-open", "%state% &7%percent%%"),
                                "state", state(z.id(), false), "percent", pct(percentFor(z.id(), player)))
                        : gui().str("outpost-display.status-closed", "&7Đang đóng"));
            case "claiming": {
                // claim phase, also while 2+ clans contest it (keeps the claim ranking scoreboard)
                Phase ph = phase(z.id());
                St st = states.get(z.id());
                // the whole window (claim ranking from the start), not once locked at 100%
                boolean window = open() && plugin.events().outpostWindowsUsed() && (st == null || !st.locked);
                return String.valueOf(window || ph == Phase.CAPPING || ph == Phase.CONTESTED);
            }
            default:
                break;
        }
        if (key.startsWith("sbreward_")) {
            int n = parse(key.substring(9));
            String v = com.dex.gencore.util.Numbers.format(z.buffValue());
            String bonus = com.dex.gencore.util.Numbers.format(Math.round((z.buffValue() - 1) * 1000) / 10.0);
            List<String> r = Text.fill(gui().list("outpost-display.scoreboard-rewards." + z.buff().name().toLowerCase(Locale.ROOT)),
                    "value", v, "bonus", bonus);
            if (r.isEmpty()) r = rewards(z).stream().map(l -> "&#FFD166• " + l).toList();
            return n >= 1 && n <= r.size() ? Text.legacy(r.get(n - 1)) : "";
        }
        if (key.startsWith("reward_")) {
            int n = parse(key.substring(7));
            List<String> r = rewards(z);
            return n >= 1 && n <= r.size() ? Text.legacy(r.get(n - 1)) : "";
        }
        if (key.startsWith("top_")) {
            String[] parts = key.split("_");
            if (parts.length != 3) return null;
            int n = parse(parts[1]);
            List<Map.Entry<UUID, Claim>> top = top(z.id());
            Map.Entry<UUID, Claim> e = n >= 1 && n <= top.size() ? top.get(n - 1) : null;
            return switch (parts[2]) {
                case "name" -> e == null ? Text.legacy(gui().str("outpost-display.top-empty", "&7---"))
                        : Text.legacy(plugin.clanName(e.getKey()));
                // with the % sign: an empty row stays empty
                case "percent" -> e == null ? "" : pct(e.getValue().pct) + "%";
                default -> null;
            };
        }
        return null;
    }

    private static int parse(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ clans / admin

    /** A clan was disbanded: it loses its outposts and claims. */
    public void forget(UUID clan) {
        for (Zones.Zone z : zones()) {
            St s = states.get(z.id());
            if (s == null) continue;
            if (clan.equals(s.owner)) setOwner(z, s, null);
            if (clan.equals(s.lastOwner)) {
                s.lastOwner = null;
                plugin.points().kv("outpost-last:" + z.id(), "");
            }
            s.claims.remove(clan);
            s.attackers.remove(clan);
        }
    }

    /** Season wipe / weekly reset: every outpost back to no owner. */
    public void reset() {
        for (Zones.Zone z : zones()) {
            St s = st(z.id());
            setOwner(z, s, null);
            s.lastOwner = null;
            plugin.points().kv("outpost-last:" + z.id(), "");
        }
    }

    public void flushStats() {
        for (Map.Entry<UUID, Integer> e : seconds.entrySet()) {
            com.dex.gencore.api.GenMenuApi.addStat(e.getKey(), "outpost-seconds", e.getValue());
        }
        seconds.clear();
    }
}
