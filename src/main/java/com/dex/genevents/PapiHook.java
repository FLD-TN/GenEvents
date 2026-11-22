package com.dex.genevents;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.season.WeekClock;
import com.dex.genevents.zone.Zones;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.UUID;

/**
 * {@code %genevents_points%} (this payout), {@code %genevents_total%}, {@code %genevents_period%},
 * {@code %genevents_next_koth%}, {@code %genevents_next_stronghold%}, {@code %genevents_outpost_<id>%} (owner),
 * {@code %genevents_koth_<near|active|zone|holder|time_left|top_<1-5>_name|top_<1-5>_time|my_rank|my_time|next|next_in>%}
 * (KOTH scoreboard of TAB).
 */
public final class PapiHook extends PlaceholderExpansion {

    private final GenEventsPlugin plugin;
    private final com.dex.gencore.hook.MainThreadCache cache;

    public PapiHook(GenEventsPlugin plugin) {
        this.plugin = plugin;
        this.cache = com.dex.gencore.api.GenMenuApi.placeholderCache(plugin, this::compute);
    }

    public void stopCache() {
        cache.stop();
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

    private String next(Zones.Type t) {
        long ms = plugin.events().untilNextOf(t);
        return ms < 0 ? "-" : WeekClock.duration(ms);
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        return cache.get(player, params);
    }

    private String compute(OfflinePlayer player, String params) {
        String p = params.toLowerCase();
        int period = plugin.payouts().period(GenMenuApi.week());
        if (p.equals("period")) return String.valueOf(period);
        if (p.equals("next_koth")) return next(Zones.Type.KOTH);
        if (p.equals("next_stronghold")) return next(Zones.Type.STRONGHOLD);
        if (p.startsWith("koth_") && plugin.kothDisplay() != null) {
            return plugin.kothDisplay().placeholder(player == null ? null : player.getUniqueId(), p.substring(5));
        }
        if (p.startsWith("outpost_")) {
            UUID owner = plugin.events().outpostOwner(params.substring(8));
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
