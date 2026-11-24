package com.dex.genevents.event;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.zone.Zones;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Everything that runs in the event world, ticked every second: KOTH / Stronghold captures (one clan alone in the
 * zone fills its timer, a contested zone pauses, someone else alone takes over from 0), outposts (owned until
 * another clan captures them; points per minute and buffs for the owner), warzones (kills inside count), treasure
 * rooms (a player alone in the zone gets rewards), and the schedule of {@code schedules.yml}.
 */
public final class EventService {

    /** A KOTH / Stronghold / Warzone / Treasure that is running. */
    public static final class Running {
        final Zones.Zone zone;
        final long endsAt;
        final long startedAt = System.currentTimeMillis();
        /**
         * KOTH (one player) / Bang Hội Chiến (clan): the player holding the zone now. The first one in holds it while
         * he stays inside; when he is out, a random player inside takes over (BoxKOTH, owner 22/11/2026).
         */
        UUID holder;
        final java.util.LinkedHashSet<UUID> order = new java.util.LinkedHashSet<>();
        /** seconds held: per player (KOTH) or per clan (Bang Hội Chiến) */
        final Map<UUID, Integer> held = new HashMap<>();
        /** second when a total last grew: on a tie the one who got there first wins */
        final Map<UUID, Integer> heldAt = new HashMap<>();
        int second;
        int treasureTick;
        final Map<UUID, Integer> kills = new HashMap<>();
        /** Players who stood in the zone while it ran (profile stats). */
        final Set<UUID> participants = new HashSet<>();
        final BossBar bar;

        Running(Zones.Zone zone, long endsAt, BossBar bar) {
            this.zone = zone;
            this.endsAt = endsAt;
            this.bar = bar;
        }

        public Zones.Zone zone() {
            return zone;
        }

        /** The player holding the zone now, {@code null} when nobody. */
        public UUID holder() {
            return holder;
        }

        /** Seconds held by a player (KOTH) or a clan (Bang Hội Chiến). */
        public int held(UUID id) {
            return held.getOrDefault(id, 0);
        }

        /** Most seconds held; ties go to the one who reached it first. {@code null} when nobody held it. */
        public UUID leader() {
            UUID best = null;
            for (Map.Entry<UUID, Integer> e : held.entrySet()) {
                if (best == null || e.getValue() > held.get(best)
                        || (e.getValue().equals(held.get(best)) && heldAt.get(e.getKey()) < heldAt.get(best))) {
                    best = e.getKey();
                }
            }
            return best;
        }

        public boolean personal() {
            return zone.type() == Zones.Type.KOTH;
        }

        /** Players (KOTH) / clans by seconds held, most first; ties: who got there first. */
        public List<UUID> top() {
            List<UUID> out = new ArrayList<>(held.keySet());
            out.sort((a, b) -> {
                int c = Integer.compare(held.get(b), held.get(a));
                return c != 0 ? c : Integer.compare(heldAt.get(a), heldAt.get(b));
            });
            return out;
        }

        public long endsAt() {
            return endsAt;
        }
    }

    /** A planned run of {@code schedules.yml}. */
    public record Schedule(String id, String zone, String type, List<String> times, Set<DayOfWeek> days,
                           int minutes, List<String> commands) {
    }

    private final GenEventsPlugin plugin;
    private final Map<String, Running> running = new LinkedHashMap<>();
    /** outpost id -> owner clan */
    private final Map<String, UUID> outpostOwner = new HashMap<>();
    /** outpost id -> clan capturing and seconds so far */
    private final Map<String, Object[]> outpostCapture = new HashMap<>();
    private final Map<String, Long> lastGapple = new HashMap<>();
    private final Set<String> firedThisMinute = new HashSet<>();
    private List<Schedule> schedules = List.of();
    private int seconds;

    public EventService(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    // ------------------------------------------------------------------ schedules

    public void loadSchedules(Cfg c) {
        List<Schedule> out = new ArrayList<>();
        for (String id : c.keys("schedules")) {
            Cfg s = c.section("schedules." + id);
            // enabled: false = kept in the file but not run (owner 24/11/2026: Warzone / Treasure off for now)
            if (s == null || !s.bool("enabled", true)) continue;
            Set<DayOfWeek> days = new HashSet<>();
            for (String d : s.list("days")) {
                try {
                    days.add(DayOfWeek.valueOf(d.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ex) {
                    plugin.getLogger().warning("[schedules.yml] " + id + ": unknown day " + d);
                }
            }
            out.add(new Schedule(id, s.str("zone", ""), s.str("type", "START").toUpperCase(Locale.ROOT),
                    s.list("times"), days, Math.max(1, s.integer("minutes", 15)), s.list("commands")));
        }
        schedules = List.copyOf(out);
    }

    public List<Schedule> schedules() {
        return schedules;
    }

    public ZoneId zoneId() {
        try {
            return ZoneId.of(cfg().str("timezone", "Asia/Ho_Chi_Minh"));
        } catch (Exception ex) {
            return ZoneId.systemDefault();
        }
    }

    /** Milliseconds until the next start of a schedule, {@code -1} when it never runs. */
    public long untilNext(Schedule s) {
        ZonedDateTime now = ZonedDateTime.now(zoneId());
        long best = -1;
        for (int d = 0; d <= 7; d++) {
            ZonedDateTime day = now.plusDays(d);
            if (!s.days().isEmpty() && !s.days().contains(day.getDayOfWeek())) continue;
            for (String t : s.times()) {
                String[] hm = t.trim().split(":");
                try {
                    ZonedDateTime at = day.withHour(Integer.parseInt(hm[0])).withMinute(Integer.parseInt(hm[1]))
                            .withSecond(0).withNano(0);
                    long ms = at.toInstant().toEpochMilli() - System.currentTimeMillis();
                    if (ms > 0 && (best < 0 || ms < best)) best = ms;
                } catch (RuntimeException ignored) {
                    // bad time
                }
            }
            if (best >= 0 && d > 0) break;
        }
        return best;
    }

    /** Next start of a zone (its START schedules), {@code -1} when not scheduled. */
    public long untilNextZone(String zoneId) {
        long best = -1;
        for (Schedule s : schedules) {
            if (!s.zone().equals(zoneId) || !s.type().equals("START")) continue;
            long ms = untilNext(s);
            if (ms >= 0 && (best < 0 || ms < best)) best = ms;
        }
        return best;
    }

    /** Next run of a schedule by id (bosses), {@code -1} when unknown. */
    public long untilNextSchedule(String id) {
        for (Schedule s : schedules) if (s.id().equals(id)) return untilNext(s);
        return -1;
    }

    /** The clan capturing an outpost right now, {@code null} when nobody. */
    public UUID outpostCapturer(String id) {
        Object[] cap = outpostCapture.get(id);
        return cap == null ? null : (UUID) cap[0];
    }

    /** Seconds the capturer has stood on an outpost. */
    public int outpostCaptureSeconds(String id) {
        Object[] cap = outpostCapture.get(id);
        return cap == null ? 0 : (int) cap[1];
    }

    /** When the owner captured an outpost (epoch ms), {@code 0} when unknown. */
    public long outpostCapturedAt(String id) {
        try {
            String v = plugin.points().kv("outpost-at:" + id);
            return v == null ? 0 : Long.parseLong(v);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /** Next start of any schedule of a zone type (for the menu / placeholders). */
    public long untilNextOf(Zones.Type type) {
        long best = -1;
        for (Schedule s : schedules) {
            Zones.Zone z = plugin.zones().get(s.zone());
            if (z == null || z.type() != type || !s.type().equals("START")) continue;
            long ms = untilNext(s);
            if (ms >= 0 && (best < 0 || ms < best)) best = ms;
        }
        return best;
    }

    private void checkSchedules() {
        ZonedDateTime now = ZonedDateTime.now(zoneId());
        String minute = String.format("%02d:%02d", now.getHour(), now.getMinute());
        String stamp = now.toLocalDate() + " " + minute;
        firedThisMinute.removeIf(k -> !k.startsWith(stamp));
        for (Schedule s : schedules) {
            if (!s.days().isEmpty() && !s.days().contains(now.getDayOfWeek())) continue;
            boolean match = false;
            for (String t : s.times()) {
                String[] hm = t.trim().split(":");
                if (hm.length == 2 && String.format("%02d:%02d", parse(hm[0]), parse(hm[1])).equals(minute)) match = true;
            }
            if (!match || !firedThisMinute.add(stamp + " " + s.id())) continue;
            for (String c : s.commands()) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c);
            if (s.type().equals("START") && plugin.zones().get(s.zone()) != null) {
                start(plugin.zones().get(s.zone()), s.minutes());
            }
        }
    }

    private static int parse(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ running events

    public Map<String, Running> running() {
        return running;
    }

    /** Starts an event on a zone for {@code minutes}; false when already running or an outpost. */
    public boolean start(Zones.Zone z, int minutes) {
        if (running.containsKey(z.id()) || z.type() == Zones.Type.OUTPOST) return false;
        BossBar bar = Bukkit.createBossBar(Text.legacy(z.name()), color(z.type()), BarStyle.SOLID);
        Running r = new Running(z, System.currentTimeMillis() + minutes * 60_000L, bar);
        running.put(z.id(), r);
        String key = "event-start-" + z.type().name().toLowerCase(Locale.ROOT);
        plugin.messages().broadcast(key, "name", z.name(), "minutes", minutes);
        if (z.type() == Zones.Type.KOTH && plugin.kothDisplay() != null) plugin.kothDisplay().started(r);
        return true;
    }

    private static BarColor color(Zones.Type t) {
        return switch (t) {
            case KOTH -> BarColor.RED;
            case STRONGHOLD -> BarColor.RED;
            case WARZONE -> BarColor.PURPLE;
            default -> BarColor.GREEN;
        };
    }

    /** Ends an event; the winner (if any) gets points and rewards. */
    public void stop(String zoneId, UUID winner) {
        Running r = running.remove(zoneId);
        if (r == null) return;
        r.bar.removeAll();
        if (r.personal() && plugin.kothDisplay() != null) plugin.kothDisplay().ended();
        Zones.Zone z = r.zone;
        String type = z.type().name().toLowerCase(Locale.ROOT);
        if (z.type() == Zones.Type.WARZONE) {
            winner = null;
            int best = 0;
            for (Map.Entry<UUID, Integer> e : r.kills.entrySet()) {
                if (e.getValue() > best) {
                    best = e.getValue();
                    winner = e.getKey();
                }
            }
        }
        String statType = z.type() == Zones.Type.STRONGHOLD ? "stronghold" : z.type() == Zones.Type.KOTH ? "koth"
                : z.type() == Zones.Type.WARZONE ? "warzone" : null;
        if (statType != null) {
            for (UUID p : r.participants) {
                com.dex.gencore.api.GenMenuApi.addStat(p, statType + "-joined", 1);
                UUID c = plugin.clanOf(p);
                boolean won = r.personal() ? p.equals(winner) : winner != null && winner.equals(c);
                if (won) com.dex.gencore.api.GenMenuApi.addStat(p, statType + "-won", 1);
            }
        }
        if (winner == null) {
            plugin.messages().broadcast(z.type() == Zones.Type.KOTH ? "koth-end-none" : "event-end-none", "name", z.name());
            return;
        }
        if (r.personal()) {
            kothWon(r, winner);
            return;
        }
        // Profile > Team: Event Wins
        String ew = com.dex.gencore.api.GenMenuApi.profile(winner, "event-wins");
        long wins = 0;
        try {
            wins = ew == null ? 0 : Long.parseLong(ew.trim());
        } catch (NumberFormatException ignored) {
            // 0
        }
        com.dex.gencore.api.GenMenuApi.profile(winner, "event-wins", wins + 1);
        long pts = cfg().longValue("points." + type, 0);
        if (pts > 0) plugin.addPoints(winner, pts, type + " " + z.id());
        plugin.messages().broadcast("event-won", "name", z.name(), "clan", plugin.clanName(winner),
                "points", pts, "time", clock(r.held(winner)));
        plugin.reward("rewards." + type, winner, z.name());
    }

    /** KOTH is won by one player: his rewards, and the points go to his clan when he has one. */
    private void kothWon(Running r, UUID player) {
        Zones.Zone z = r.zone;
        var op = Bukkit.getOfflinePlayer(player);
        String name = op.getName() == null ? "?" : op.getName();
        UUID clan = plugin.clanOf(player);
        long pts = cfg().longValue("points.koth", 0);
        boolean clanned = clan != null && plugin.isClan(clan);
        if (pts > 0 && clanned) plugin.addPoints(clan, pts, "koth " + z.id());
        plugin.messages().broadcast(clanned ? "event-won-player" : "event-won-player-noclan", "name", z.name(),
                "player", name, "clan", clanned ? plugin.clanName(clan) : "", "points", clanned ? pts : 0,
                "time", clock(r.held(player)));
        if (cfg().bool("rewards.online-only", true) && !op.isOnline()) return;
        for (String c : cfg().list("rewards.koth.player-commands")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "player", name,
                    "clan", clanned ? Text.plain(plugin.clanName(clan)) : "", "event", Text.plain(z.name())));
        }
    }

    /** Every second. */
    public void tick() {
        seconds++;
        if (seconds % 20 == 0) checkSchedules();
        long now = System.currentTimeMillis();
        for (Running r : List.copyOf(running.values())) {
            if (now >= r.endsAt) {
                // KOTH / Bang Hội Chiến: who held it longest wins when the time is up
                boolean held = r.zone.type() == Zones.Type.KOTH || r.zone.type() == Zones.Type.STRONGHOLD;
                stop(r.zone.id(), held ? r.leader() : null);
                continue;
            }
            if (r.zone.type() != Zones.Type.TREASURE) {
                for (Player p : r.zone.players()) r.participants.add(p.getUniqueId());
            }
            switch (r.zone.type()) {
                case KOTH, STRONGHOLD -> capture(r);
                case TREASURE -> treasure(r);
                default -> {
                }
            }
            bar(r);
        }
        outposts();
    }

    /**
     * One second of KOTH (each player for himself) or Bang Hội Chiến (clans; players without a clan are pushed out).
     * The first player in holds the zone as long as he stays inside, whoever else is there; once he is out, a random
     * player inside takes over. His second counts for himself (KOTH) or his clan (Bang Hội Chiến).
     */
    private void capture(Running r) {
        r.second++;
        boolean clanWar = !r.personal();
        Map<UUID, UUID> in = new LinkedHashMap<>();
        for (Player p : r.zone.players()) {
            if (p.isDead() || (p.getGameMode() != org.bukkit.GameMode.SURVIVAL
                    && p.getGameMode() != org.bukkit.GameMode.ADVENTURE)) continue;
            UUID c = plugin.clanOf(p.getUniqueId());
            if (clanWar && (c == null || !plugin.isClan(c))) {
                pushOut(p, r.zone);
                continue;
            }
            in.put(p.getUniqueId(), c);
        }
        r.order.retainAll(in.keySet());
        r.order.addAll(in.keySet());
        boolean lost = false;
        if (r.holder != null && !in.containsKey(r.holder)) {
            r.holder = null;
            lost = true;
        }
        if (r.holder == null && !in.isEmpty()) {
            List<UUID> inside = new ArrayList<>(in.keySet());
            r.holder = lost ? inside.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(inside.size()))
                    : r.order.iterator().next();
            Player h = Bukkit.getPlayer(r.holder);
            UUID c = in.get(r.holder);
            org.bukkit.World w = Bukkit.getWorld(r.zone.world());
            if (!clanWar) {
                // KOTH: message + sound to the players around it
                if (h != null && plugin.kothDisplay() != null) plugin.kothDisplay().holderChanged(r, h);
            } else if (w != null && h != null) {
                for (Player p : w.getPlayers()) {
                    plugin.messages().send(p, clanWar ? "event-capturing" : "event-capturing-player", "name", r.zone.name(),
                            "player", h.getName(), "clan", c == null ? "" : plugin.clanName(c));
                }
            }
        }
        if (r.holder == null) return;
        UUID key = clanWar ? in.get(r.holder) : r.holder;
        r.held.merge(key, 1, Integer::sum);
        r.heldAt.put(key, r.second);
    }

    /** last "you need a clan" message per player */
    private final Map<UUID, Long> pushed = new HashMap<>();

    /** Bang Hội Chiến: a player without a clan is thrown back out of the zone. */
    private void pushOut(Player p, Zones.Zone z) {
        org.bukkit.Location c = z.center();
        if (c != null && c.getWorld() == p.getWorld()) {
            org.bukkit.util.Vector v = p.getLocation().toVector().subtract(c.toVector()).setY(0);
            if (v.lengthSquared() < 0.01) v = new org.bukkit.util.Vector(1, 0, 0);
            p.setVelocity(v.normalize().multiply(1.4).setY(0.5));
        }
        long now = System.currentTimeMillis();
        Long last = pushed.get(p.getUniqueId());
        if (last == null || now - last > 3000) {
            pushed.put(p.getUniqueId(), now);
            plugin.messages().send(p, "clanwar-need-clan");
        }
    }

    /** Seconds as m:ss. */
    public static String clock(int seconds) {
        return (seconds / 60) + ":" + String.format("%02d", seconds % 60);
    }

    /** Name of a holder / winner: the player (KOTH) or the clan (Bang Hội Chiến). */
    public String nameOf(Running r, UUID id) {
        if (id == null) return plugin.gui().str("games.nobody", "&cChưa có ai");
        if (r.personal()) {
            String n = Bukkit.getOfflinePlayer(id).getName();
            return n == null ? "?" : n;
        }
        return plugin.clanName(id);
    }

    private void treasure(Running r) {
        List<Player> in = r.zone.players();
        int every = cfg().integer("treasure.reward-seconds", 30);
        if (++r.treasureTick % every != 0) return;
        // Pika: everyone standing in the zone (alone-only: true = only a player alone in it)
        if (cfg().bool("treasure.alone-only", false) && in.size() != 1) return;
        for (Player p : in) {
            for (String c : cfg().list("treasure.commands")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "player", p.getName()));
            }
            plugin.messages().send(p, "treasure-reward");
        }
    }

    private void bar(Running r) {
        long left = Math.max(0, r.endsAt - System.currentTimeMillis());
        String title;
        double progress;
        if (r.zone.type() == Zones.Type.KOTH || r.zone.type() == Zones.Type.STRONGHOLD) {
            progress = left / (double) Math.max(1, r.endsAt - r.startedAt);
            UUID lead = r.leader();
            Player h = r.holder == null ? null : Bukkit.getPlayer(r.holder);
            String holder = h == null ? plugin.gui().str("games.nobody", "&cChưa có ai") : r.personal() ? h.getName()
                    : h.getName() + " &7(" + plugin.clanName(plugin.clanOf(h.getUniqueId())) + "&7)";
            title = Text.fill(plugin.gui().str(r.personal() ? "bossbar.koth" : "bossbar.clanwar",
                            "%name% &7- &f%holder% &7| Dẫn đầu: &f%leader% &e%lead_time% &7| còn %left%"),
                    "name", r.zone.name(), "holder", holder, "leader", lead == null ? "-" : nameOf(r, lead),
                    "lead_time", clock(lead == null ? 0 : r.held(lead)),
                    "left", r.personal() ? clock((int) (left / 1000)) : com.dex.gencore.season.WeekClock.duration(left));
        } else {
            progress = left / (double) Math.max(1, r.endsAt - r.startedAt);
            title = Text.fill(plugin.gui().str("bossbar.timed", "%name% &7(còn %left%)"), "name", r.zone.name(),
                    "left", com.dex.gencore.season.WeekClock.duration(left));
        }
        r.bar.setTitle(Text.legacy(title));
        r.bar.setProgress(Math.max(0, Math.min(1, progress)));
        org.bukkit.World w = Bukkit.getWorld(r.zone.world());
        Set<Player> should = new HashSet<>(w == null ? List.of() : w.getPlayers());
        for (Player p : List.copyOf(r.bar.getPlayers())) if (!should.contains(p)) r.bar.removePlayer(p);
        for (Player p : should) if (!r.bar.getPlayers().contains(p)) r.bar.addPlayer(p);
    }

    /** Clans of the players standing in a zone (clanless players count as their own side). */
    private Set<UUID> clansIn(Zones.Zone z) {
        Set<UUID> out = new HashSet<>();
        for (Player p : z.players()) {
            UUID c = plugin.clanOf(p.getUniqueId());
            out.add(c == null ? p.getUniqueId() : c);
        }
        return out;
    }

    /** A kill: counted for warzones it happened in. */
    public void kill(Player killer, Player victim) {
        UUID clan = plugin.clanOf(killer.getUniqueId());
        if (clan == null) return;
        for (Running r : running.values()) {
            if (r.zone.type() == Zones.Type.WARZONE && r.zone.contains(victim.getLocation())) {
                r.kills.merge(clan, 1, Integer::sum);
            }
        }
    }

    // ------------------------------------------------------------------ outposts

    public void loadOutposts() {
        for (Zones.Zone z : plugin.zones().of(Zones.Type.OUTPOST)) {
            String v = plugin.points().kv("outpost:" + z.id());
            if (v != null && !v.isEmpty()) {
                try {
                    outpostOwner.put(z.id(), UUID.fromString(v));
                } catch (IllegalArgumentException ignored) {
                    // bad value
                }
            }
        }
    }

    public UUID outpostOwner(String id) {
        return outpostOwner.get(id);
    }

    /** Outposts owned by a clan. */
    public List<Zones.Zone> outpostsOf(UUID clan) {
        List<Zones.Zone> out = new ArrayList<>();
        if (clan == null) return out;
        for (Zones.Zone z : plugin.zones().of(Zones.Type.OUTPOST)) if (clan.equals(outpostOwner.get(z.id()))) out.add(z);
        return out;
    }

    /** Seconds players spent holding / capturing outposts, written to the stats every minute. */
    private final Map<UUID, Integer> outpostSeconds = new HashMap<>();

    public void flushStats() {
        for (Map.Entry<UUID, Integer> e : outpostSeconds.entrySet()) {
            com.dex.gencore.api.GenMenuApi.addStat(e.getKey(), "outpost-seconds", e.getValue());
        }
        outpostSeconds.clear();
    }

    private void outposts() {
        if (seconds % 60 == 0) flushStats();
        int need = cfg().integer("capture-seconds.outpost", 60);
        boolean minute = seconds % 60 == 0;
        for (Zones.Zone z : plugin.zones().of(Zones.Type.OUTPOST)) {
            Set<UUID> clans = clansIn(z);
            UUID owner = outpostOwner.get(z.id());
            if (clans.size() == 1) {
                UUID only = clans.iterator().next();
                if (!only.equals(owner) && plugin.isClan(only)) {
                    Object[] cap = outpostCapture.get(z.id());
                    if (cap == null || !only.equals(cap[0])) cap = new Object[]{only, 0};
                    cap[1] = (int) cap[1] + 1;
                    outpostCapture.put(z.id(), cap);
                    if ((int) cap[1] >= need) {
                        outpostCapture.remove(z.id());
                        outpostOwner.put(z.id(), only);
                        plugin.points().kv("outpost:" + z.id(), only.toString());
                        plugin.points().kv("outpost-at:" + z.id(), String.valueOf(System.currentTimeMillis()));
                        plugin.messages().broadcast("outpost-captured", "name", z.name(), "clan", plugin.clanName(only));
                    } else {
                        for (Player p : z.players()) {
                            plugin.messages().actionbar(p, "outpost-capturing", "name", z.name(),
                                    "progress", cap[1], "need", need);
                        }
                    }
                }
            } else if (clans.isEmpty()) {
                outpostCapture.remove(z.id());
            }
            for (Player p : z.players()) {
                UUID c = plugin.clanOf(p.getUniqueId());
                if (c != null && clans.size() == 1 && c.equals(clans.iterator().next())) {
                    outpostSeconds.merge(p.getUniqueId(), 1, Integer::sum);
                }
            }
            if (owner != null && minute) {
                long pts = cfg().longValue("points.outpost-per-minute", 0);
                if (pts > 0) plugin.addPoints(owner, pts, "outpost " + z.id());
            }
            if (owner != null && z.buff() == Zones.Buff.GAPPLE) gapple(z, owner);
        }
    }

    /** Members of the owner standing on the platform get an enchanted golden apple every buff-value minutes. */
    private void gapple(Zones.Zone z, UUID owner) {
        long every = (long) (Math.max(1, z.buffValue()) * 60_000L);
        for (Player p : z.players()) {
            if (!owner.equals(plugin.clanOf(p.getUniqueId()))) continue;
            String key = z.id() + ":" + p.getUniqueId();
            long now = System.currentTimeMillis();
            Long last = lastGapple.get(key);
            if (last == null) {
                lastGapple.put(key, now);
                continue;
            }
            if (now - last < every) continue;
            lastGapple.put(key, now);
            p.getInventory().addItem(new ItemStack(Material.ENCHANTED_GOLDEN_APPLE)).values()
                    .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
            plugin.messages().send(p, "outpost-gapple", "name", z.name());
        }
    }

    /** Sum of an outpost buff the player's clan owns (percent, or the money multiplier). */
    public double buff(UUID player, Zones.Buff buff) {
        UUID clan = plugin.clanOf(player);
        double v = buff == Zones.Buff.GEN_MONEY ? 1 : 0;
        for (Zones.Zone z : outpostsOf(clan)) {
            if (z.buff() != buff) continue;
            v = buff == Zones.Buff.GEN_MONEY ? v * Math.max(1, z.buffValue()) : v + z.buffValue();
        }
        return v;
    }

    /** A clan was disbanded: it loses its outposts. */
    public void forget(UUID clan) {
        outpostOwner.entrySet().removeIf(e -> {
            if (!e.getValue().equals(clan)) return false;
            plugin.points().kv("outpost:" + e.getKey(), "");
            return true;
        });
    }

    /** Weekly reset of outposts (optional, {@code outposts.reset-weekly}). */
    public void resetOutposts() {
        for (String id : outpostOwner.keySet()) plugin.points().kv("outpost:" + id, "");
        outpostOwner.clear();
    }

    /** A player left: their gapple timers go. */
    public void quit(UUID player) {
        String suffix = ":" + player;
        lastGapple.keySet().removeIf(k -> k.endsWith(suffix));
    }

    public void stopAll() {
        try {
            flushStats();
        } catch (Throwable ignored) {
            // GenCore already gone
        }
        for (Running r : running.values()) r.bar.removeAll();
        running.clear();
    }

    /** Map of zone id -> owner for placeholders. */
    public Map<String, UUID> owners() {
        return outpostOwner;
    }
}
