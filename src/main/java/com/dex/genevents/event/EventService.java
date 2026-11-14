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
        UUID capper;
        int progress;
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

        public UUID capper() {
            return capper;
        }

        public int progress() {
            return progress;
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
            if (s == null) continue;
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

    private ZoneId zoneId() {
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
        return true;
    }

    private static BarColor color(Zones.Type t) {
        return switch (t) {
            case KOTH -> BarColor.YELLOW;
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
                if (winner != null && winner.equals(c)) com.dex.gencore.api.GenMenuApi.addStat(p, statType + "-won", 1);
            }
        }
        if (winner == null) {
            plugin.messages().broadcast("event-end-none", "name", z.name());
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
                "points", pts);
        plugin.reward("rewards." + type, winner, z.name());
    }

    /** Every second. */
    public void tick() {
        seconds++;
        if (seconds % 20 == 0) checkSchedules();
        long now = System.currentTimeMillis();
        for (Running r : List.copyOf(running.values())) {
            if (now >= r.endsAt) {
                stop(r.zone.id(), null);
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

    private void capture(Running r) {
        Set<UUID> clans = clansIn(r.zone);
        int need = cfg().integer("capture-seconds." + r.zone.type().name().toLowerCase(Locale.ROOT), 180);
        if (clans.size() == 1) {
            UUID only = clans.iterator().next();
            // a player without a clan blocks the zone but never captures it (like outposts)
            if (!plugin.isClan(only)) return;
            if (!only.equals(r.capper)) {
                r.capper = only;
                r.progress = 0;
                plugin.messages().broadcast("event-capturing", "name", r.zone.name(), "clan", plugin.clanName(only));
            }
            r.progress++;
            if (r.progress >= need) stop(r.zone.id(), only);
        }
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
            int need = cfg().integer("capture-seconds." + r.zone.type().name().toLowerCase(Locale.ROOT), 180);
            progress = Math.min(1, r.progress / (double) need);
            title = Text.fill(plugin.gui().str("bossbar.capture", "%name% &7- %clan% &f%progress%/%need%s &7(còn %left%)"),
                    "name", r.zone.name(), "clan", r.capper == null ? "&7-" : plugin.clanName(r.capper),
                    "progress", r.progress, "need", need, "left", com.dex.gencore.season.WeekClock.duration(left));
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
