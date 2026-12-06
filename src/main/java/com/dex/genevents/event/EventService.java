package com.dex.genevents.event;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.zone.Zones;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;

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
 * Everything that runs in the event world, ticked every second: KOTH / Stronghold captures, warzones (kills inside
 * count), treasure rooms (a player alone in the zone gets rewards), and the schedule of {@code schedules.yml}.
 * Outposts: {@link Outposts} (every tick); the outpost buffs are read here.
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
        /** Phòng kho báu: seconds each player has stood in the room without leaving (Pika: leaving resets it) */
        final Map<UUID, Integer> standing = new HashMap<>();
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

    /**
     * A planned run of {@code schedules.yml}. {@code every} (minutes, 0 = fixed {@code times}): runs again that long
     * after the last run ended ({@code every-minutes-after-end}); {@code first}: minutes after the first start-up.
     * type START (zone event), COMMANDS (commands only, bosses), OUTPOST (the Cứ Điểm windows: times + minutes).
     */
    public record Schedule(String id, String zone, String type, List<String> times, Set<DayOfWeek> days,
                           int minutes, List<String> commands, int every, int first, String waitFor,
                           String name, List<String> reminders, String reminder, int runningMinutes) {

        /** wait-for: envoy - a COMMANDS schedule counted from the end of the CrazyEnvoys event it started. */
        public boolean waitsForEnvoy() {
            return waitFor.equalsIgnoreCase("envoy");
        }

        public boolean interval() {
            return every > 0;
        }
    }

    private final GenEventsPlugin plugin;
    private final TreasureLobby treasureLobby;
    private final TreasureGate treasureGate;
    private final Map<String, Running> running = new LinkedHashMap<>();
    private final Set<String> firedThisMinute = new HashSet<>();
    private List<Schedule> schedules = List.of();
    /** When a schedule last ran its commands (running-minutes: shown as running that long, e.g. Giải Câu Cá). */
    private final Map<String, Long> ranAt = new HashMap<>();
    /** Reminders already sent: "<start minute>:<id>:<seconds>". */
    private final Set<String> reminded = new HashSet<>();
    private int seconds;

    public EventService(GenEventsPlugin plugin) {
        this.plugin = plugin;
        this.treasureLobby = new TreasureLobby(plugin);
        this.treasureGate = new TreasureGate(plugin);
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    // ------------------------------------------------------------------ schedules

    public void loadSchedules(Cfg c) {
        List<Schedule> out = new ArrayList<>();
        outpostOff = false;
        for (String id : c.keys("schedules")) {
            Cfg s = c.section("schedules." + id);
            // enabled: false = kept in the file but not run (owner 24/11/2026: Warzone / Treasure off for now)
            if (s == null) continue;
            if (!s.bool("enabled", true)) {
                // owner 01/12/2026: an OUTPOST schedule switched off = the Cứ Điểm stay closed (not always open)
                if (s.str("type", "START").equalsIgnoreCase("OUTPOST")) outpostOff = true;
                continue;
            }
            Set<DayOfWeek> days = new HashSet<>();
            for (String d : s.list("days")) {
                try {
                    days.add(DayOfWeek.valueOf(d.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ex) {
                    plugin.getLogger().warning("[schedules.yml] " + id + ": unknown day " + d);
                }
            }
            int every = Math.max(0, s.integer("every-minutes-after-end", 0));
            out.add(new Schedule(id, s.str("zone", ""), s.str("type", "START").toUpperCase(Locale.ROOT),
                    s.list("times"), days, Math.max(1, s.integer("minutes", 15)), s.list("commands"), every,
                    Math.max(1, s.integer("first-minutes", Math.max(1, every))), s.str("wait-for", "").trim(),
                    s.str("name", id), s.list("reminder-seconds"), s.str("reminder", ""),
                    Math.max(0, s.integer("running-minutes", 0))));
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

    /** Milliseconds until the next start of a schedule, {@code -1} when it never runs (or runs right now). */
    public long untilNext(Schedule s) {
        if (s.interval()) {
            if (!s.zone().isEmpty() && running.containsKey(s.zone())) return -1;
            if (s.waitsForEnvoy() && (envoyActive || waitingEnvoy(s))) return -1;
            long next = nextRun(s);
            if (next == Long.MAX_VALUE) return -1;
            return Math.max(1000, next - System.currentTimeMillis());
        }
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

    // ------------------------------------------------------------------ interval schedules

    /** Next run of an interval schedule (epoch ms), kept in genevents.db so a restart does not reset it. */
    private long nextRun(Schedule s) {
        String v = plugin.points().kv("sched-next:" + s.id());
        long next = 0;
        try {
            next = v == null || v.isBlank() ? 0 : Long.parseLong(v.trim());
        } catch (NumberFormatException ignored) {
            // reset below
        }
        // waiting for an event that is not running any more (restart during it): count again from now
        boolean lost = next == Long.MAX_VALUE && (s.waitsForEnvoy() ? !envoyActive && !waitingEnvoy(s)
                : s.zone().isEmpty() || !running.containsKey(s.zone()));
        if (next <= 0 || lost) {
            next = System.currentTimeMillis() + (lost ? s.every() : s.first()) * 60_000L;
            plugin.points().kv("sched-next:" + s.id(), String.valueOf(next));
        }
        return next;
    }

    private void setNext(Schedule s, long at) {
        plugin.points().kv("sched-next:" + s.id(), String.valueOf(at));
    }

    /**
     * Every second: an interval schedule runs every-minutes-after-end after its last run ended, whatever else is
     * running (owner 25/11/2026: no postponing). START: the next run is set when the event ends; COMMANDS (bosses):
     * counted from when the commands ran.
     */
    private void checkIntervals() {
        long now = System.currentTimeMillis();
        for (Schedule s : schedules) {
            if (!s.interval()) continue;
            Zones.Zone z = s.zone().isEmpty() ? null : plugin.zones().get(s.zone());
            if (s.type().equals("START") && (z == null || running.containsKey(z.id()))) continue;
            if (now < nextRun(s)) continue;
            for (String c : s.commands()) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c);
            ranAt.put(s.id(), now);
            if (s.type().equals("START")) {
                setNext(s, Long.MAX_VALUE);
                start(z, s.minutes());
            } else if (s.waitsForEnvoy()) {
                // owner 29/11/2026: the next one every-minutes-after-end after this envoy ENDS (EnvoyEndEvent)
                setNext(s, Long.MAX_VALUE);
                envoyAskedAt.put(s.id(), now);
            } else {
                setNext(s, now + s.every() * 60_000L);
            }
        }
    }

    // ------------------------------------------------------------------ CrazyEnvoys (wait-for: envoy)

    /** A CrazyEnvoys event is running (EnvoyStartEvent .. EnvoyEndEvent). */
    private volatile boolean envoyActive;
    /** When a wait-for: envoy schedule ran its commands (it waits ENVOY_START_WAIT for the envoy to start). */
    private final Map<String, Long> envoyAskedAt = new HashMap<>();
    private static final long ENVOY_START_WAIT = 60_000L;

    public boolean envoyActive() {
        return envoyActive;
    }

    /** Commands ran, the envoy has not started yet (it may not: too few players...). */
    private boolean waitingEnvoy(Schedule s) {
        Long at = envoyAskedAt.get(s.id());
        return at != null && System.currentTimeMillis() - at < ENVOY_START_WAIT;
    }

    public void envoyStarted() {
        envoyActive = true;
        envoyAskedAt.clear();
    }

    /** The envoy ended (all crates taken / time up / stopped): wait-for: envoy schedules count from now. */
    public void envoyEnded() {
        envoyActive = false;
        envoyAskedAt.clear();
        long now = System.currentTimeMillis();
        for (Schedule s : schedules) if (s.interval() && s.waitsForEnvoy()) setNext(s, now + s.every() * 60_000L);
    }

    /** An event ended: interval schedules of its zone run again every-minutes-after-end from now. */
    private void ended(Zones.Zone z) {
        long now = System.currentTimeMillis();
        for (Schedule s : schedules) {
            if (s.interval() && s.zone().equals(z.id())) setNext(s, now + s.every() * 60_000L);
        }
    }

    // ------------------------------------------------------------------ Cứ Điểm windows (type OUTPOST)

    /** /ge start outpost: window opened by hand until this time (0 = none); its length for the bossbar. */
    private long manualEnd;
    private long manualLength;
    /** /ge stop outpost during a scheduled window: closed until that window would end. */
    private long manualClosedUntil;
    /** A window was opened by hand since start: windows stay in use (its close is settled) even without a schedule. */
    private boolean manualUsed;

    /** An OUTPOST schedule with enabled: false: windows in use but none opens (only /ge start outpost). */
    private boolean outpostOff;

    /** True when schedules.yml has an OUTPOST schedule: the Cứ Điểm can only be fought in its windows. */
    public boolean outpostWindowsUsed() {
        if (manualUsed || outpostOff) return true;
        for (Schedule s : schedules) if (s.type().equals("OUTPOST")) return true;
        return false;
    }

    /** Opens the Cứ Điểm window by hand for {@code minutes} (all 4 at once, like a scheduled window). */
    public void startOutpostWindow(int minutes) {
        long now = System.currentTimeMillis();
        manualLength = Math.max(1, minutes) * 60_000L;
        manualEnd = now + manualLength;
        manualClosedUntil = 0;
        manualUsed = true;
    }

    /** Closes the Cứ Điểm window now (a scheduled one stays closed until its end). False when none is open. */
    public boolean stopOutpostWindow() {
        long left = outpostWindowLeft();
        if (left <= 0) return false;
        long now = System.currentTimeMillis();
        manualEnd = 0;
        manualClosedUntil = now + scheduledWindowLeft();
        return true;
    }

    /** Default length (minutes) of a window opened by hand: the OUTPOST schedule's, else 20. */
    public int outpostWindowMinutes() {
        int best = 0;
        for (Schedule s : schedules) if (s.type().equals("OUTPOST")) best = Math.max(best, s.minutes());
        return best > 0 ? best : 20;
    }

    /** Milliseconds left of the open Cứ Điểm window, 0 when closed. */
    public long outpostWindowLeft() {
        long now = System.currentTimeMillis();
        long manual = manualEnd > now ? manualEnd - now : 0;
        if (manual > 0) return Math.max(manual, scheduledWindowLeft());
        if (manualClosedUntil > now) return 0;
        return scheduledWindowLeft();
    }

    private long scheduledWindowLeft() {
        ZonedDateTime now = ZonedDateTime.now(zoneId());
        long nowMs = System.currentTimeMillis();
        long best = 0;
        for (Schedule s : schedules) {
            if (!s.type().equals("OUTPOST")) continue;
            for (int d = -1; d <= 0; d++) {
                ZonedDateTime day = now.plusDays(d);
                if (!s.days().isEmpty() && !s.days().contains(day.getDayOfWeek())) continue;
                for (String t : s.times()) {
                    String[] hm = t.trim().split(":");
                    try {
                        long start = day.withHour(Integer.parseInt(hm[0])).withMinute(Integer.parseInt(hm[1]))
                                .withSecond(0).withNano(0).toInstant().toEpochMilli();
                        long end = start + s.minutes() * 60_000L;
                        if (nowMs >= start && nowMs < end) best = Math.max(best, end - nowMs);
                    } catch (RuntimeException ignored) {
                        // bad time
                    }
                }
            }
        }
        return best;
    }

    /** Milliseconds until the next Cứ Điểm window opens, -1 when none. */
    public long untilOutpostWindow() {
        long best = -1;
        for (Schedule s : schedules) {
            if (!s.type().equals("OUTPOST")) continue;
            long ms = untilNext(s);
            if (ms >= 0 && (best < 0 || ms < best)) best = ms;
        }
        return best;
    }

    /** Clock time ("21:00") of the next Cứ Điểm window, "-" when none. */
    public String nextOutpostClock() {
        long ms = untilOutpostWindow();
        if (ms < 0) return "-";
        ZonedDateTime at = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + ms).atZone(zoneId());
        return String.format("%02d:%02d", at.getHour(), at.getMinute());
    }

    private Boolean windowWasOpen;
    private BossBar windowBar;
    private final Set<String> closeWarned = new HashSet<>();

    /** Length (ms) of the open window (the longest OUTPOST schedule), for the bossbar progress. */
    private long windowLength() {
        long best = 1;
        for (Schedule s : schedules) if (s.type().equals("OUTPOST")) best = Math.max(best, s.minutes() * 60_000L);
        if (manualEnd > System.currentTimeMillis()) best = Math.max(best, manualLength);
        return best;
    }

    /** While a window is open: bossbar for everyone online, chat before it closes. */
    private void windowBar(long left) {
        if (left <= 0) {
            if (windowBar != null) windowBar.removeAll();
            closeWarned.clear();
            return;
        }
        long secs = (left + 999) / 1000;
        if (windowBar == null) windowBar = Bukkit.createBossBar("", BarColor.YELLOW, BarStyle.SOLID);
        windowBar.setTitle(Text.legacy(Text.fill(plugin.gui().str("outpost-display.bossbar",
                "&6Tranh Đoạt Cứ Điểm &7| Còn lại: &f%left%"), "left", clock((int) secs))));
        windowBar.setProgress(Math.max(0, Math.min(1, left / (double) windowLength())));
        Set<Player> should = new HashSet<>();
        // every player online sees it (owner 25/11/2026)
        should.addAll(Bukkit.getOnlinePlayers());
        for (Player p : List.copyOf(windowBar.getPlayers())) if (!should.contains(p)) windowBar.removePlayer(p);
        for (Player p : should) if (!windowBar.getPlayers().contains(p)) windowBar.addPlayer(p);
        for (String at : cfg().list("outposts.close-warning-seconds")) {
            if (!at.trim().equals(String.valueOf(secs)) || !closeWarned.add(at.trim())) continue;
            plugin.messages().broadcast("outpost-closing", "time", com.dex.gencore.season.WeekClock.duration(secs * 1000));
        }
    }
    private final Set<String> windowReminded = new HashSet<>();

    /** Every second: window opened / closed, reminders before it opens. */
    private void outpostWindows() {
        if (!outpostWindowsUsed()) {
            windowWasOpen = null;
            return;
        }
        long left = outpostWindowLeft();
        boolean open = left > 0;
        if (windowWasOpen == null) {
            windowWasOpen = open;
            // started while closed: claims left over from a window the server missed the end of are settled quietly
            if (!open) plugin.outposts().windowClosed(false);
            return;
        }
        if (open && !windowWasOpen) {
            long minutes = (left + 59_999) / 60_000;
            plugin.outposts().windowOpened();
            plugin.messages().broadcast("outpost-open", "minutes", minutes);
            for (Player p : Bukkit.getOnlinePlayers()) plugin.messages().title(p, "outpost-open-title", "minutes", minutes);
        } else if (!open && windowWasOpen) {
            plugin.outposts().windowClosed(true);
        }
        windowWasOpen = open;
        windowBar(left);
        if (open) return;
        long ms = untilOutpostWindow();
        if (ms <= 0) return;
        long secs = (ms + 999) / 1000;
        for (String at : cfg().list("outposts.reminder-seconds")) {
            if (!at.trim().equals(String.valueOf(secs))) continue;
            long startMinute = (System.currentTimeMillis() + ms) / 60_000L;
            if (!windowReminded.add(startMinute + ":" + secs)) continue;
            plugin.messages().broadcast("outpost-reminder", "time", com.dex.gencore.season.WeekClock.duration(secs * 1000));
        }
        if (windowReminded.size() > 200) windowReminded.clear();
    }

    private void checkSchedules() {
        ZonedDateTime now = ZonedDateTime.now(zoneId());
        String minute = String.format("%02d:%02d", now.getHour(), now.getMinute());
        String stamp = now.toLocalDate() + " " + minute;
        firedThisMinute.removeIf(k -> !k.startsWith(stamp));
        for (Schedule s : schedules) {
            if (s.interval() || s.type().equals("OUTPOST")) continue;
            if (!s.days().isEmpty() && !s.days().contains(now.getDayOfWeek())) continue;
            boolean match = false;
            for (String t : s.times()) {
                String[] hm = t.trim().split(":");
                if (hm.length == 2 && String.format("%02d:%02d", parse(hm[0]), parse(hm[1])).equals(minute)) match = true;
            }
            if (!match || !firedThisMinute.add(stamp + " " + s.id())) continue;
            for (String c : s.commands()) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c);
            ranAt.put(s.id(), System.currentTimeMillis());
            if (s.type().equals("START") && plugin.zones().get(s.zone()) != null) {
                start(plugin.zones().get(s.zone()), s.minutes());
            }
        }
    }

    /** ms left of a schedule's running-minutes after its commands ran, -1 when not running (or not used). */
    public long commandsLeft(String id) {
        for (Schedule s : schedules) {
            if (!s.id().equalsIgnoreCase(id) || s.runningMinutes() <= 0) continue;
            Long at = ranAt.get(s.id());
            if (at == null) return -1;
            long left = at + s.runningMinutes() * 60_000L - System.currentTimeMillis();
            return left > 0 ? left : -1;
        }
        return -1;
    }

    /** Every second: schedules with reminder-seconds + reminder broadcast "starts in %time%" (%name% %time%). */
    private void scheduleReminders() {
        for (Schedule s : schedules) {
            if (s.reminders().isEmpty() || s.reminder().isBlank()) continue;
            long ms = untilNext(s);
            if (ms <= 0) continue;
            long secs = (ms + 999) / 1000;
            for (String at : s.reminders()) {
                if (!at.trim().equals(String.valueOf(secs))) continue;
                long startMinute = (System.currentTimeMillis() + ms) / 60_000L;
                if (!reminded.add(startMinute + ":" + s.id() + ":" + secs)) continue;
                Bukkit.broadcastMessage(Text.legacy(Text.fill(s.reminder(), "name", s.name(),
                        "time", com.dex.gencore.season.WeekClock.duration(secs * 1000))));
            }
        }
        if (reminded.size() > 500) reminded.clear();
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
        if (z.type() == Zones.Type.TREASURE) {
            // owner 26/11/2026: the map has one room each side, every treasure zone opens (and closes) together
            boolean any = false;
            for (Zones.Zone room : plugin.zones().of(Zones.Type.TREASURE)) {
                if (running.containsKey(room.id())) continue;
                BossBar rb = Bukkit.createBossBar(Text.legacy(room.name()), color(room.type()), BarStyle.SOLID);
                running.put(room.id(), new Running(room, System.currentTimeMillis() + minutes * 60_000L, rb));
                any = true;
            }
            if (any) plugin.messages().broadcast("event-start-treasure", "name", z.name(), "minutes", minutes);
            return any;
        }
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
        if (r.zone.type() == Zones.Type.TREASURE) {
            // the other rooms close with it
            for (Running other : List.copyOf(running.values())) {
                if (other.zone.type() != Zones.Type.TREASURE) continue;
                running.remove(other.zone.id());
                other.bar.removeAll();
                ended(other.zone);
            }
            // everybody out: the next opening starts from the same place for all
            Bukkit.getScheduler().runTask(plugin, treasureGate::closed);
        }
        r.bar.removeAll();
        ended(r.zone);
        if (r.personal() && plugin.kothDisplay() != null) plugin.kothDisplay().ended();
        // owner 29/11/2026: KOTH over = a sound for everyone online (with the end message)
        if (r.zone.type() == Zones.Type.KOTH && plugin.kothDisplay() != null) plugin.kothDisplay().endSound();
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
            plugin.messages().broadcast(z.type() == Zones.Type.KOTH ? "koth-end-none"
                    : z.type() == Zones.Type.TREASURE ? "treasure-end" : "event-end-none", "name", z.name());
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
        treasureLobby.tick();
        outpostWindows();
        checkIntervals();
        scheduleReminders();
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
            // (treasure() adds its own participants)
            switch (r.zone.type()) {
                case KOTH, STRONGHOLD -> capture(r);
                case TREASURE -> treasure(r);
                default -> {
                }
            }
            bar(r);
        }
    }

    /**
     * One second of KOTH (each player for himself) or Bang Hội Chiến (clans; players without a clan are pushed out).
     * The first player in holds the zone as long as he stays inside, whoever else is there; once he is out, a random
     * player inside takes over. His second counts for himself (KOTH) or his clan (Bang Hội Chiến).
     */
    private void capture(Running r) {
        r.second++;
        Map<UUID, UUID> in = claim(r, true);
        if (r.holder == null) return;
        UUID key = !r.personal() ? in.get(r.holder) : r.holder;
        r.held.merge(key, 1, Integer::sum);
        r.heldAt.put(key, r.second);
    }

    /**
     * Every few ticks (owner 28/11/2026: no 1 second wait before an empty zone is taken): who is inside now and the
     * holder change. The held seconds are still counted once per second in {@link #capture}.
     */
    public void claimTick() {
        for (Running r : List.copyOf(running.values())) {
            if (r.zone.type() != Zones.Type.KOTH && r.zone.type() != Zones.Type.STRONGHOLD) continue;
            UUID before = r.holder;
            claim(r, false);
            // boss bar shows the new holder right away too
            if (!java.util.Objects.equals(before, r.holder)) bar(r);
        }
    }

    /** Players inside (player -> clan) and the holder update; {@code push} throws clanless players out (once a second). */
    private Map<UUID, UUID> claim(Running r, boolean push) {
        boolean clanWar = !r.personal();
        Map<UUID, UUID> in = new LinkedHashMap<>();
        for (Player p : r.zone.players()) {
            if (p.isDead() || (p.getGameMode() != org.bukkit.GameMode.SURVIVAL
                    && p.getGameMode() != org.bukkit.GameMode.ADVENTURE)) continue;
            UUID c = plugin.clanOf(p.getUniqueId());
            if (clanWar && (c == null || !plugin.isClan(c))) {
                if (push) pushOut(p, r.zone);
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
        return in;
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

    /**
     * Phòng kho báu (Pika): each player has his own timer; every reward-seconds he stood in the room without leaving he
     * gets the reward, leaving resets it. Actionbar: "Nhận Treasure Gem sau 18s".
     */
    private void treasure(Running r) {
        List<Player> in = r.zone.players();
        int every = Math.max(1, cfg().integer("treasure.reward-seconds", 30));
        Set<UUID> here = new HashSet<>();
        for (Player p : in) here.add(p.getUniqueId());
        r.standing.keySet().retainAll(here);
        // alone-only (Pika): 2+ players in the room = paused, the time already stood is kept (leaving still resets it)
        boolean counts = !cfg().bool("treasure.alone-only", true) || in.size() == 1;
        for (Player p : in) {
            r.participants.add(p.getUniqueId());
            int t = counts ? r.standing.merge(p.getUniqueId(), 1, Integer::sum) : r.standing.getOrDefault(p.getUniqueId(), 0);
            if (t >= every) {
                r.standing.put(p.getUniqueId(), 0);
                for (String c : cfg().list("treasure.commands")) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "player", p.getName()));
                }
                plugin.messages().send(p, "treasure-reward");
                t = 0;
            }
            p.sendActionBar(Text.color(counts
                    ? Text.fill(plugin.gui().str("treasure-actionbar", "&#E8AE31Phòng Kho Báu &7➜ &fNhận thưởng sau &e%time%&f."),
                            "time", (every - t) + "s")
                    : Text.fill(plugin.gui().str("treasure-actionbar-paused",
                            "&#E8AE31Phòng Kho Báu &7➜ &#D6564DTạm Dừng &8| &fCó quá nhiều người trong vùng."),
                            "time", (every - t) + "s")));
        }
    }

    /** Listener closing the treasure world while the rooms are closed. */
    public TreasureGate treasureGate() {
        return treasureGate;
    }

    /** One running treasure room (they run together), {@code null} when closed. */
    public Running runningTreasure() {
        for (Running r : running.values()) if (r.zone.type() == Zones.Type.TREASURE) return r;
        return null;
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
        } else if (r.zone.type() == Zones.Type.TREASURE) {
            progress = left / (double) Math.max(1, r.endsAt - r.startedAt);
            title = Text.fill(plugin.gui().str("bossbar.treasure", "&#E8AE31Phòng Kho Báu &7| Còn lại: &f%left%"),
                    "name", r.zone.name(), "left", clock((int) (left / 1000)));
        } else {
            progress = left / (double) Math.max(1, r.endsAt - r.startedAt);
            title = Text.fill(plugin.gui().str("bossbar.timed", "%name% &7(còn %left%)"), "name", r.zone.name(),
                    "left", com.dex.gencore.season.WeekClock.duration(left));
        }
        r.bar.setTitle(Text.legacy(title));
        r.bar.setProgress(Math.max(0, Math.min(1, progress)));
        org.bukkit.World w = Bukkit.getWorld(r.zone.world());
        Set<Player> should = new HashSet<>(w == null ? List.of() : w.getPlayers());
        if (r.zone.type() == Zones.Type.TREASURE) {
            // owner 26/11/2026: one bar for both rooms (the first room's), every player online sees it (like Cứ Điểm)
            should = r == runningTreasure() ? new HashSet<>(Bukkit.getOnlinePlayers()) : new HashSet<>();
        } else if (r.zone.type() == Zones.Type.KOTH) {
            // owner 01/12/2026: the KOTH bar in every world (like Phòng Kho Báu and Cứ Điểm)
            should = new HashSet<>(Bukkit.getOnlinePlayers());
        }
        for (Player p : List.copyOf(r.bar.getPlayers())) if (!should.contains(p)) r.bar.removePlayer(p);
        for (Player p : should) if (!r.bar.getPlayers().contains(p)) r.bar.addPlayer(p);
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

    // ------------------------------------------------------------------ outposts (event/Outposts)

    public UUID outpostOwner(String id) {
        return plugin.outposts().owner(id);
    }

    /** Outposts owned by a clan. */
    public List<Zones.Zone> outpostsOf(UUID clan) {
        return plugin.outposts().ownedBy(clan);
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
        plugin.outposts().forget(clan);
    }

    /** Weekly reset (optional, {@code outposts.reset-weekly}) / season wipe of outposts. */
    public void resetOutposts() {
        plugin.outposts().reset();
    }

    public void stopAll() {
        try {
            plugin.outposts().flushStats();
        } catch (Throwable ignored) {
            // GenCore already gone
        }
        for (Running r : running.values()) r.bar.removeAll();
        treasureLobby.remove();
        if (windowBar != null) windowBar.removeAll();
        running.clear();
    }
}
