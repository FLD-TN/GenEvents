package com.dex.genevents;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.season.WeekClock;
import com.dex.genevents.zone.Zones;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.UUID;

/**
 * {@code %genevents_points%} (this payout), {@code %genevents_total%}, {@code %genevents_period%},
 * {@code %genevents_top_<n>_<name|points|points_formatted|members|leader>%} (clan top of this payout period),
 * {@code %genevents_next_koth%}, {@code %genevents_next_stronghold%}, {@code %genevents_next_treasure%},
 * {@code %genevents_next_outpost%} (time until the next Cứ Điểm window, "Đang diễn ra" while open),
 * {@code %genevents_next_outpost_clock%} (its clock time "12:00", "Đang diễn ra" while open),
 * {@code %genevents_outpost_window%} (outpost-display.window-line: countdown to the window / time left in it), {@code %genevents_outpost_<id>%} (owner),
 * {@code %genevents_outpost_<id>_<name|owner|state|state_upper|percent|x|z|line>%}, {@code %genevents_op_<key>%} (the
 * outpost area the player is in, see {@link com.dex.genevents.event.Outposts#placeholder}),
 * {@code %genevents_koth_<near|active|zone|holder|time_left|top_<1-5>_name|top_<1-5>_time|my_rank|my_time|next|next_in>%}
 * (KOTH scoreboard of TAB).
 * {@code %genevents_ev_<outpost|stronghold|koth|treasure|warzone>_<at|in|left|state>%} and
 * {@code %genevents_sched_<schedule id>_<at|in|left|state>%}: next start / countdown / time left / one state line
 * (owner 29/11/2026, CommandTimer events board).
 * {@code %genevents_boss_<games.items id>_<state|status|health|max|in|at|location>%}: a boss item of the Games & Events tab
 * (owner 08/12/2026, boss hologram): state = alive line with health while it is up, else the countdown line;
 * status = short one for the CommandTimer board ("Đang xuất hiện" / countdown), at / in = "-" while it is up.
 */
public final class PapiHook extends PlaceholderExpansion {

    private static final java.util.List<String> OUTPOST_FIELDS = java.util.List.of("state_upper", "name", "owner",
            "state", "percent", "x", "z", "line");

    private final GenEventsPlugin plugin;
    private final com.dex.gencore.hook.MainThreadCache cache;
    /** koth_ / op_: live scoreboard values, computed again every 4 ticks (owner 28/11/2026: holder shown at once) */
    private final com.dex.gencore.hook.MainThreadCache fastCache;

    public PapiHook(GenEventsPlugin plugin) {
        this.plugin = plugin;
        this.cache = com.dex.gencore.api.GenMenuApi.placeholderCache(plugin, this::compute);
        this.fastCache = com.dex.gencore.api.GenMenuApi.placeholderCache(plugin, this::compute, 4L);
    }

    public void stopCache() {
        cache.stop();
        fastCache.stop();
    }

    @Override
    public String getIdentifier() {
        return "genevents";
    }

    @Override
    public String getAuthor() {
        return "Dex";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    /** Short for the scoreboard (owner 26/11/2026): "12h05m", "19m", the last minute "45s". */
    public static String windowTime(long ms) {
        long secs = (ms + 999) / 1000;
        if (secs <= 60) return secs + "s";
        long h = secs / 3600;
        long m = (secs % 3600) / 60;
        return h > 0 ? h + "h" + String.format("%02d", m) + "m" : m + "m";
    }

    /** outpost-display.window-line: "Mở chiếm sau: 12h05m" / "Đang diễn ra (còn 15m)", "" without windows. */
    public static String windowLine(GenEventsPlugin plugin) {
        long left = plugin.events().outpostWindowLeft();
        boolean open = left > 0;
        long ms = open ? left : plugin.events().untilOutpostWindow();
        if (ms < 0) return "";
        return com.dex.gencore.util.Text.fill(plugin.gui().str("outpost-display.window-line." + (open ? "open" : "closed"),
                open ? "&aĐang diễn ra &7(còn %time%)" : "&fMở chiếm sau: &e%time%"), "time", windowTime(ms));
    }

    /** Running now: ms left, else -1. */
    private long leftOf(boolean byType, String key) {
        long now = System.currentTimeMillis();
        if (byType && key.equals("outpost")) {
            long left = plugin.events().outpostWindowLeft();
            return left > 0 ? left : -1;
        }
        String zone = null;
        Zones.Type type = null;
        if (byType) {
            try {
                type = Zones.Type.valueOf(key.toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return -1;
            }
        } else {
            for (var s : plugin.events().schedules()) {
                if (!s.id().equalsIgnoreCase(key)) continue;
                // CrazyEnvoys running: its end time is not known here
                if (s.waitsForEnvoy() && plugin.events().envoyActive()) return 0;
                // COMMANDS with running-minutes (Giải Câu Cá): running that long after its commands ran
                long cmdLeft = plugin.events().commandsLeft(s.id());
                if (cmdLeft > 0) return Math.max(1000, cmdLeft);
                zone = s.zone();
            }
            if (zone == null || zone.isEmpty()) return -1;
        }
        for (var r : plugin.events().running().values()) {
            if (type != null ? r.zone().type() == type : r.zone().id().equalsIgnoreCase(zone)) {
                return Math.max(1000, r.endsAt() - now);
            }
        }
        return -1;
    }

    /** Until the next start, -1 when none (or not known while it runs). */
    private long untilOf(boolean byType, String key) {
        if (!byType) return plugin.events().untilNextSchedule(key);
        if (key.equals("outpost")) return plugin.events().untilOutpostWindow();
        try {
            return plugin.events().untilNextOf(Zones.Type.valueOf(key.toUpperCase(java.util.Locale.ROOT)));
        } catch (IllegalArgumentException ex) {
            return -1;
        }
    }

    /** at: "21:00" (+ " (ngày mai)" / " (T4)"), in: "2h05m", left: time left while running, state: one coloured line. */
    private String timing(boolean byType, String key, String field) {
        String none = plugin.gui().str("schedule-placeholders.none", "-");
        long left = leftOf(byType, key);
        long until = untilOf(byType, key);
        switch (field) {
            case "left" -> {
                return left <= 0 ? none : windowTime(left);
            }
            case "in" -> {
                return until < 0 ? none : windowTime(until);
            }
            case "at" -> {
                return until < 0 ? none : clockAt(until);
            }
            case "state" -> {
                String line;
                if (left == 0) {
                    line = plugin.gui().str("schedule-placeholders.running-open", "&aĐang diễn ra");
                } else if (left > 0) {
                    line = com.dex.gencore.util.Text.fill(plugin.gui().str("schedule-placeholders.running",
                            "&aĐang diễn ra"), "left", windowTime(left), "left_full", fullTime(left));
                } else if (until >= 0) {
                    line = com.dex.gencore.util.Text.fill(plugin.gui().str("schedule-placeholders.waiting",
                            "&e%in_full%"), "in", windowTime(until), "in_full", fullTime(until), "at", clockAt(until));
                } else {
                    line = plugin.gui().str("schedule-placeholders.unscheduled", "&7Chưa có lịch");
                }
                return com.dex.gencore.util.Text.legacy(line);
            }
            default -> {
                return none;
            }
        }
    }

    /** "2 giờ 15 phút 30 giây", from the biggest unit that is not 0 ("15 phút 30 giây", "30 giây"). */
    private String fullTime(long ms) {
        long secs = Math.max(0, (ms + 999) / 1000);
        long h = secs / 3600;
        long m = (secs % 3600) / 60;
        long s = secs % 60;
        String hs = plugin.gui().str("schedule-placeholders.hours", "%n% giờ");
        String ms2 = plugin.gui().str("schedule-placeholders.minutes", "%n% phút");
        String ss = plugin.gui().str("schedule-placeholders.seconds", "%n% giây");
        StringBuilder sb = new StringBuilder();
        if (h > 0) sb.append(hs.replace("%n%", String.valueOf(h))).append(' ');
        if (h > 0 || m > 0) sb.append(ms2.replace("%n%", String.valueOf(m))).append(' ');
        sb.append(ss.replace("%n%", String.valueOf(s)));
        return sb.toString();
    }

    private String clockAt(long until) {
        java.time.ZoneId zone = plugin.events().zoneId();
        java.time.ZonedDateTime now = java.time.ZonedDateTime.now(zone);
        java.time.ZonedDateTime at = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + until).atZone(zone);
        String clock = String.format("%02d:%02d", at.getHour(), at.getMinute());
        long days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate());
        if (days <= 0) return clock;
        if (days == 1) return clock + plugin.gui().str("schedule-placeholders.tomorrow", " (ngày mai)");
        int dow = at.getDayOfWeek().getValue();
        String day = dow == 7 ? "CN" : "T" + (dow + 1);
        return clock + com.dex.gencore.util.Text.fill(plugin.gui().str("schedule-placeholders.later", " (%day%)"), "day", day);
    }

    /**
     * Max health of a boss item: max-health-placeholder, else %mygenmobs_maxhealth_X% when health-placeholder is
     * %mygenmobs_health_X% (follows the MythicMobs file, owner 08/12/2026), else the max-health number.
     */
    public static long maxHealth(com.dex.gencore.config.Cfg c) {
        String ph = c.str("max-health-placeholder", "");
        if (ph.isBlank()) {
            String hp = c.str("health-placeholder", "").trim();
            if (hp.toLowerCase(java.util.Locale.ROOT).startsWith("%mygenmobs_health_")) {
                ph = "%mygenmobs_maxhealth_" + hp.substring("%mygenmobs_health_".length());
            }
        }
        long max = number(ph);
        return max > 0 ? max : c.longValue("max-health", 2000);
    }

    /** A PlaceholderAPI text read as a whole number, -1 when blank / not a number / PlaceholderAPI missing. */
    public static long number(String placeholder) {
        if (placeholder == null || placeholder.isBlank()) return -1;
        try {
            String v = me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(null, placeholder).trim();
            return Math.round(Double.parseDouble(v.replace(",", ".")));
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** Boss item {@code games.items.<id>} of gui.yml: health from its health-placeholder, countdown from its schedule. */
    private String boss(String id, String field) {
        String none = plugin.gui().str("schedule-placeholders.none", "-");
        com.dex.gencore.config.Cfg items = plugin.gui().section("games.items");
        com.dex.gencore.config.Cfg c = null;
        if (items != null) {
            for (String key : items.keys()) {
                if (key.equalsIgnoreCase(id)) c = items.section(key);
            }
        }
        if (c == null) return none;
        long health = Math.max(0, number(c.str("health-placeholder", "")));
        long max = maxHealth(c);
        long until = plugin.events().untilNextSchedule(c.str("schedule", ""));
        String healthText = com.dex.gencore.util.Numbers.grouped(health);
        String maxText = com.dex.gencore.util.Numbers.grouped(max);
        switch (field) {
            case "health" -> {
                return healthText;
            }
            case "max" -> {
                return maxText;
            }
            case "location" -> {
                return com.dex.gencore.util.Text.legacy(c.str("location", "-"));
            }
            case "in" -> {
                return health > 0 || until < 0 ? none : fullTime(until);
            }
            case "at" -> {
                return health > 0 || until < 0 ? none : clockAt(until);
            }
            case "status" -> {
                // short one for the CommandTimer events board, same look as %genevents_sched_<id>_state%
                String line;
                if (health > 0) {
                    line = plugin.gui().str("boss-placeholders.alive-short", "&aĐang xuất hiện");
                } else if (until >= 0) {
                    line = com.dex.gencore.util.Text.fill(plugin.gui().str("schedule-placeholders.waiting",
                            "&e%in_full%"), "in", windowTime(until), "in_full", fullTime(until), "at", clockAt(until));
                } else {
                    line = plugin.gui().str("schedule-placeholders.unscheduled", "&7Chưa có lịch");
                }
                return com.dex.gencore.util.Text.legacy(line);
            }
            case "state" -> {
                String line;
                if (health > 0) {
                    line = com.dex.gencore.util.Text.fill(plugin.gui().str("boss-placeholders.alive",
                            "&aĐang xuất hiện &8- &c%health%&7/&c%max% ❤"), "health", healthText, "max", maxText);
                } else if (until >= 0) {
                    line = com.dex.gencore.util.Text.fill(plugin.gui().str("boss-placeholders.waiting",
                            "&fXuất hiện sau: &e%in_full% &7(lúc %at%)"), "in", windowTime(until), "in_full",
                            fullTime(until), "at", clockAt(until));
                } else {
                    line = plugin.gui().str("schedule-placeholders.unscheduled", "&7Chưa có lịch");
                }
                return com.dex.gencore.util.Text.legacy(line);
            }
            default -> {
                return none;
            }
        }
    }

    private String next(Zones.Type t) {
        long ms = plugin.events().untilNextOf(t);
        return ms < 0 ? "-" : WeekClock.duration(ms);
    }

    /** {@code top_<n>_<field>} of this payout period; an empty place: "-" for the name, 0 for the numbers. */
    private String top(int period, String rest) {
        int cut = rest.indexOf('_');
        if (cut <= 0) return null;
        int n;
        try {
            n = Integer.parseInt(rest.substring(0, cut));
        } catch (NumberFormatException ex) {
            return null;
        }
        if (n < 1 || n > 100) return null;
        String field = rest.substring(cut + 1);
        java.util.List<com.dex.genevents.points.Points.Entry> top = plugin.points().top(period, false, n, plugin::isClan);
        com.dex.genevents.points.Points.Entry e = top.size() >= n ? top.get(n - 1) : null;
        return switch (field) {
            case "name" -> e == null ? "-" : com.dex.gencore.util.Text.legacy(plugin.clanName(e.clan())) + "§r";
            case "points" -> e == null ? "0" : String.valueOf(e.points());
            case "points_formatted" -> e == null ? "0" : com.dex.gencore.util.Numbers.grouped(e.points());
            case "members" -> e == null ? "0" : String.valueOf(plugin.members(e.clan()).size());
            case "leader" -> {
                String name = e == null ? null : plugin.clan(e.clan())
                        .map(c -> org.bukkit.Bukkit.getOfflinePlayer(c.leader()).getName()).orElse(null);
                yield name == null ? "-" : name;
            }
            default -> null;
        };
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        String p = params.toLowerCase(java.util.Locale.ROOT);
        boolean live = p.startsWith("koth_") || p.startsWith("op_");
        return (live ? fastCache : cache).get(player, params);
    }

    private String compute(OfflinePlayer player, String params) {
        String p = params.toLowerCase();
        int period = plugin.payouts().period(GenMenuApi.week());
        if (p.equals("period")) return String.valueOf(period);
        // owner 13/12/2026: top_<n>_<name|points|points_formatted|members|leader>, Weekly Top of the running payout period
        // (back to 0 after every payout), for the clan top hologram
        if (p.startsWith("top_")) return top(period, p.substring(4));
        if (p.equals("next_koth")) return next(Zones.Type.KOTH);
        if (p.equals("next_stronghold")) return next(Zones.Type.STRONGHOLD);
        if (p.equals("next_treasure")) return next(Zones.Type.TREASURE);
        if (p.equals("outpost_window")) {
            String line = windowLine(plugin);
            return line.isEmpty() ? "-" : com.dex.gencore.util.Text.legacy(line);
        }
        if (p.equals("next_outpost_clock")) {
            if (plugin.events().outpostWindowLeft() > 0) {
                return com.dex.gencore.util.Text.legacy(plugin.gui().str("games.running-now", "&aĐang diễn ra"));
            }
            return plugin.events().nextOutpostClock();
        }
        if (p.equals("next_outpost")) {
            if (plugin.events().outpostWindowLeft() > 0) {
                return com.dex.gencore.util.Text.legacy(plugin.gui().str("games.running-now", "&aĐang diễn ra"));
            }
            long ms = plugin.events().untilOutpostWindow();
            return ms < 0 ? "-" : WeekClock.duration(ms);
        }
        // owner 29/11/2026 (CommandTimer events board): ev_<outpost|stronghold|koth|treasure|warzone>_<at|in|left|state>
        // and sched_<schedules.yml id>_<at|in|left|state> (bosses...)
        if (p.startsWith("ev_") || p.startsWith("sched_")) {
            String rest = p.substring(p.indexOf('_') + 1);
            int cut = rest.lastIndexOf('_');
            if (cut > 0) return timing(p.startsWith("ev_"), rest.substring(0, cut), rest.substring(cut + 1));
        }
        if (p.startsWith("boss_")) {
            String rest = p.substring(5);
            int cut = rest.lastIndexOf('_');
            if (cut > 0) return boss(rest.substring(0, cut), rest.substring(cut + 1));
        }
        if (p.startsWith("koth_") && plugin.kothDisplay() != null) {
            return plugin.kothDisplay().placeholder(player == null ? null : player.getUniqueId(), p.substring(5));
        }
        if (p.startsWith("op_")) {
            return plugin.outposts().placeholder(player == null ? null : player.getUniqueId(), p.substring(3));
        }
        if (p.startsWith("outpost_")) {
            String rest = params.substring(8);
            Zones.Zone z = plugin.zones().get(rest);
            if (z == null) {
                // %genevents_outpost_<id>_<field>%
                for (String f : OUTPOST_FIELDS) {
                    if (!p.endsWith("_" + f)) continue;
                    Zones.Zone zz = plugin.zones().get(rest.substring(0, rest.length() - f.length() - 1));
                    if (zz != null && zz.type() == Zones.Type.OUTPOST) {
                        return plugin.outposts().outpostField(zz, player == null ? null : player.getUniqueId(), f);
                    }
                }
                return "-";
            }
            UUID owner = plugin.events().outpostOwner(rest);
            return owner == null ? "-" : com.dex.gencore.util.Text.legacy(plugin.clanName(owner));
        }
        if (player == null) return "";
        UUID clan = plugin.clanOf(player.getUniqueId());
        if (clan == null) return "0";
        return switch (p) {
            case "points" -> String.valueOf(plugin.points().of(period, clan));
            case "total" -> String.valueOf(plugin.points().total(clan, period));
            default -> null;
        };
    }
}
