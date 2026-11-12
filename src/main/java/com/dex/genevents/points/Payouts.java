package com.dex.genevents.points;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.List;
import java.util.UUID;

/**
 * Payouts every {@code weeks-per-payout} weeks: the top clans of the period get the commands of
 * {@code payout.ranks.<n>} (once per member and once per clan). The last payout of the season ranks the sum of
 * every period when {@code final-cumulative} (Pika: the final payout counts all weeks).
 */
public final class Payouts {

    private final GenEventsPlugin plugin;

    public Payouts(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    public int weeksPerPayout() {
        return Math.max(1, cfg().integer("payout.weeks-per-payout", 2));
    }

    public int seasonWeeks() {
        return Math.max(1, cfg().integer("payout.season-weeks", 6));
    }

    /** The payout period of a week (weeks 1-2 = 1...). */
    public int period(int week) {
        int w = Math.max(1, Math.min(week, seasonWeeks()));
        return (w - 1) / weeksPerPayout() + 1;
    }

    public int lastPeriod() {
        return period(seasonWeeks());
    }

    /** The week changed: pays every period that just ended (once). */
    public void weekChanged(int oldWeek, int newWeek) {
        for (int w = Math.max(1, oldWeek); w < newWeek && w <= seasonWeeks(); w++) {
            if (w % weeksPerPayout() == 0 || w == seasonWeeks()) pay(period(w));
        }
    }

    /** Pays a period now (also {@code /ge payout <period>}); false when already paid. */
    public boolean pay(int period) {
        String key = "paid:" + period;
        if ("1".equals(plugin.points().kv(key))) return false;
        plugin.points().kv(key, "1");
        boolean last = period >= lastPeriod();
        boolean cumulative = last && cfg().bool("payout.final-cumulative", true);
        int top = Math.max(1, cfg().integer("payout.top", 3));
        List<Points.Entry> ranking = plugin.points().top(period, cumulative, top);
        String base = last && cfg().has("payout.final-ranks") ? "payout.final-ranks." : "payout.ranks.";
        plugin.messages().broadcast(last ? "payout-final" : "payout", "period", period);
        int rank = 0;
        for (Points.Entry e : ranking) {
            rank++;
            String clanName = plugin.clanName(e.clan());
            plugin.messages().broadcast("payout-line", "rank", rank, "clan", clanName, "points", e.points());
            for (String c : cfg().list(base + rank + ".clan-commands")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "clan", Text.plain(clanName),
                        "rank", rank, "points", e.points(), "period", period));
            }
            for (UUID m : plugin.members(e.clan())) {
                OfflinePlayer op = Bukkit.getOfflinePlayer(m);
                if (op.getName() == null) continue;
                for (String c : cfg().list(base + rank + ".member-commands")) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "player", op.getName(),
                            "clan", Text.plain(clanName), "rank", rank, "points", e.points(), "period", period));
                }
            }
        }
        plugin.getLogger().info("Payout of period " + period + (cumulative ? " (season total)" : "") + ": "
                + ranking.size() + " clan(s)");
        return true;
    }
}
