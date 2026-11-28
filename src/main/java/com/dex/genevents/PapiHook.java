package com.dex.genevents;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.season.WeekClock;
import com.dex.genevents.zone.Zones;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.UUID;

/**
 * {@code %genevents_points%} (this payout), {@code %genevents_total%}, {@code %genevents_period%},
 * {@code %genevents_next_koth%}, {@code %genevents_next_stronghold%}, {@code %genevents_next_treasure%},
 * {@code %genevents_next_outpost%} (time until the next Cứ Điểm window, "Đang diễn ra" while open),
 * {@code %genevents_next_outpost_clock%} (its clock time "12:00", "Đang diễn ra" while open),
 * {@code %genevents_outpost_window%} (outpost-display.window-line: countdown to the window / time left in it), {@code %genevents_outpost_<id>%} (owner),
 * {@code %genevents_outpost_<id>_<name|owner|state|state_upper|percent|x|z|line>%}, {@code %genevents_op_<key>%} (the
 * outpost area the player is in, see {@link com.dex.genevents.event.Outposts#placeholder}),
 * {@code %genevents_koth_<near|active|zone|holder|time_left|top_<1-5>_name|top_<1-5>_time|my_rank|my_time|next|next_in>%}
 * (KOTH scoreboard of TAB).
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

    private String next(Zones.Type t) {
        long ms = plugin.events().untilNextOf(t);
        return ms < 0 ? "-" : WeekClock.duration(ms);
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
