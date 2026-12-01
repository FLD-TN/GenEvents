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

    /** When a period is paid (epoch ms): the start of the week after its last week. */
    public long payoutTime(int period) {
        int lastWeek = Math.min(seasonWeeks(), period * weeksPerPayout());
        return com.dex.gencore.api.GenMenuApi.weekStart(lastWeek + 1);
    }

    /** Winners recorded when a period was paid: clan name (& codes) and points, best first. */
    public java.util.List<java.util.Map.Entry<String, Long>> winners(int period) {
        java.util.List<java.util.Map.Entry<String, Long>> out = new java.util.ArrayList<>();
        String v = plugin.points().kv("payout-winners:" + period);
        if (v == null || v.isEmpty()) return out;
        for (String part : v.split("")) {
            String[] kv = part.split("", 2);
            try {
                out.add(java.util.Map.entry(kv[0], kv.length > 1 ? Long.parseLong(kv[1]) : 0L));
            } catch (NumberFormatException ignored) {
                // skip
            }
        }
        return out;
    }

    public boolean paid(int period) {
        return "1".equals(plugin.points().kv("paid:" + period));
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
        return pay(period, false);
    }

    /**
     * {@code force}: pays again a period already paid ({@code /ge payout <period> force}, staff fixing a payout that
     * went wrong). Every payout is written to {@code payouts.log}.
     */
    public boolean pay(int period, boolean force) {
        String key = "paid:" + period;
        if (!force && "1".equals(plugin.points().kv(key))) return false;
        plugin.points().kv(key, "1");
        log("period " + period + (force ? " (forced again)" : ""));
        boolean last = period >= lastPeriod();
        boolean cumulative = last && cfg().bool("payout.final-cumulative", true);
        int top = Math.max(1, cfg().integer("payout.top", 3));
        List<Points.Entry> ranking = plugin.points().top(period, cumulative, top, plugin::isClan);
        String base = last && cfg().has("payout.final-ranks") ? "payout.final-ranks." : "payout.ranks.";
        plugin.messages().broadcast(last ? "payout-final" : "payout", "period", period);
        // the next period starts from 0; the paid points stay in the season total
        if (!last) plugin.messages().broadcast("payout-renown", "period", period);
        plugin.points().kv("payout-at:" + period, String.valueOf(System.currentTimeMillis()));
        StringBuilder winners = new StringBuilder();
        for (Points.Entry e : ranking) {
            if (winners.length() > 0) winners.append('');
            winners.append(plugin.clanName(e.clan())).append('').append(e.points());
        }
        plugin.points().kv("payout-winners:" + period, winners.toString());
        int rank = 0;
        for (Points.Entry e : ranking) {
            // Team Overview "Trophies": one per payout placing
            String t = com.dex.gencore.api.GenMenuApi.profile(e.clan(), "trophies");
            long trophies = 0;
            try {
                trophies = t == null ? 0 : Long.parseLong(t.trim());
            } catch (NumberFormatException ignored) {
                // 0
            }
            com.dex.gencore.api.GenMenuApi.profile(e.clan(), "trophies", trophies + 1);
        }
        for (Points.Entry e : ranking) {
            rank++;
            String clanName = plugin.clanName(e.clan());
            plugin.messages().broadcast(cumulative ? "payout-line-final" : "payout-line", "rank", rank, "clan", clanName,
                    "points", e.points());
            for (String c : cfg().list(base + rank + ".clan-commands")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "clan", Text.plain(clanName),
                        "rank", rank, "points", e.points(), "period", period));
            }
            long minMs = (long) (cfg().num("payout.min-member-hours", 24) * 3_600_000L);
            long paidAt = System.currentTimeMillis();
            for (UUID m : plugin.members(e.clan())) {
                OfflinePlayer op = Bukkit.getOfflinePlayer(m);
                if (op.getName() == null) continue;
                // joined just before the payout (clan hopping): no member reward this time
                long joined = com.dex.gencore.api.GenMenuApi.clanJoinedAt(m);
                if (minMs > 0 && joined > 0 && paidAt - joined < minMs) {
                    log("  #" + rank + " " + Text.plain(clanName) + ": " + op.getName() + " skipped (member for less than "
                            + cfg().num("payout.min-member-hours", 24) + "h)");
                    continue;
                }
                log("  #" + rank + " " + Text.plain(clanName) + " (" + e.points() + " points): " + op.getName());
                for (String c : cfg().list(base + rank + ".member-commands")) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "player", op.getName(),
                            "clan", Text.plain(clanName), "rank", rank, "points", e.points(), "period", period));
                }
            }
        }
        plugin.getLogger().info("Payout of period " + period + (cumulative ? " (season total)" : "") + ": "
                + ranking.size() + " clan(s)");
        plugin.syncRenown();
        return true;
    }

    /**
     * Owner 01/12/2026, testing the reset day: shows what a payout of {@code period} would give now (ranking, reward
     * per member, number of members) without giving anything, marking it paid or touching points / trophies.
     */
    public void test(int period) {
        boolean last = period >= lastPeriod();
        boolean cumulative = last && cfg().bool("payout.final-cumulative", true);
        int top = Math.max(1, cfg().integer("payout.top", 3));
        List<Points.Entry> ranking = plugin.points().top(period, cumulative, top, plugin::isClan);
        String display = last && cfg().has("payout.display.final-ranks") ? "payout.display.final-ranks." : "payout.display.ranks.";
        plugin.messages().broadcast("payout-test", "period", period);
        if (ranking.isEmpty()) plugin.messages().broadcast("payout-test-empty");
        int rank = 0;
        for (Points.Entry e : ranking) {
            rank++;
            plugin.messages().broadcast("payout-test-line", "rank", rank, "clan", plugin.clanName(e.clan()),
                    "points", e.points(), "members", plugin.members(e.clan()).size(),
                    "reward", cfg().str(display + rank, ""));
        }
        log("period " + period + " TEST only (nothing given): " + ranking.size() + " clan(s)");
    }

    /** plugins/GenEvents/data/payouts.log: who got what and when (complaints, repaying a payout that went wrong). */
    private void log(String line) {
        java.io.File f = plugin.dataFile("payouts.log");
        String stamp = java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' ');
        try {
            java.nio.file.Files.writeString(f.toPath(), stamp + " " + line + System.lineSeparator(),
                    java.nio.charset.StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException ex) {
            plugin.getLogger().warning("Could not write payouts.log: " + ex.getMessage());
        }
    }
}
