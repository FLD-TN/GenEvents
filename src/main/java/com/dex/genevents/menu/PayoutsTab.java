package com.dex.genevents.menu;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.season.WeekClock;
import com.dex.gencore.util.Numbers;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.points.Points;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code team-payouts} (Pika "Team Payouts"): one item per payout of the season. Past payouts show their date and
 * winners; the next ones their date, the prizes ({@code payout.display}) and a countdown; the last one is the
 * season-total payout.
 */
public final class PayoutsTab implements MenuTab {

    private final GenEventsPlugin plugin;

    public PayoutsTab(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg gui() {
        return plugin.gui();
    }

    @Override
    public String id() {
        return "team-payouts";
    }

    @Override
    public ItemStack icon(Player viewer) {
        return Icons.of(gui(), "tabs.team-payouts", Material.EMERALD);
    }

    @Override
    public String title(Player viewer) {
        return gui().str("tabs.team-payouts.title", "Team Payouts");
    }

    private String date(long ms) {
        ZoneId z;
        try {
            z = ZoneId.of(plugin.cfg().str("timezone", "Asia/Ho_Chi_Minh"));
        } catch (Exception ex) {
            z = ZoneId.systemDefault();
        }
        return DateTimeFormatter.ofPattern(gui().str("payouts.date-format", "dd/MM/yy")).withZone(z)
                .format(Instant.ofEpochMilli(ms));
    }

    @Override
    public void render(Player viewer, int page, Pane pane) {
        int last = plugin.payouts().lastPeriod();
        int top = Math.max(1, plugin.cfg().integer("payout.top", 3));
        int current = plugin.payouts().period(GenMenuApi.week());
        // centred on row 2
        int start = 14 + Math.max(0, (7 - last) / 2);
        for (int period = 1; period <= last && period <= 7; period++) {
            boolean paid = plugin.payouts().paid(period);
            boolean fin = period == last;
            List<String> lore = new ArrayList<>();
            long at = paid ? parse(plugin.points().kv("payout-at:" + period)) : plugin.payouts().payoutTime(period);
            Object[] ph = {"period", period, "date", date(at),
                    "left", WeekClock.duration(Math.max(0, at - System.currentTimeMillis()))};
            lore.addAll(Text.fill(gui().list(paid ? "payouts.past-top" : fin ? "payouts.final-top" : "payouts.next-top"), ph));
            lore.addAll(Text.fill(gui().list("payouts.prize-top"), ph));
            String base = fin && plugin.cfg().has("payout.display.final-ranks") ? "payout.display.final-ranks."
                    : "payout.display.ranks.";
            for (int rank = 1; rank <= top; rank++) {
                lore.add(Text.fill(gui().str("payouts.prize-line", "&#FFD24C&l•&r&#FFD24C &f%place%: %prize%"),
                        "place", gui().str("payouts.places." + rank, "#" + rank),
                        "prize", plugin.cfg().str(base + rank, "-")));
            }
            if (paid) {
                lore.addAll(Text.fill(gui().list("payouts.winners-top"), ph));
                int rank = 0;
                for (Map.Entry<String, Long> w : plugin.payouts().winners(period)) {
                    rank++;
                    lore.add(Text.fill(gui().str("payouts.winner-line", "&#FFD24C&l•&r&#FFD24C &f%place% %clan%: &#FF6EC7%points% Points"),
                            "place", gui().str("payouts.places." + rank, "#" + rank), "clan", w.getKey(),
                            "points", Numbers.grouped(w.getValue())));
                }
                lore.addAll(Text.fill(gui().list("payouts.past-bottom"), ph));
            } else {
                if (period == current) {
                    List<Points.Entry> now = plugin.points().top(period, fin && plugin.cfg().bool("payout.final-cumulative", true), top);
                    lore.addAll(Text.fill(gui().list("payouts.standing-top"), ph));
                    int rank = 0;
                    for (Points.Entry e : now) {
                        rank++;
                        lore.add(Text.fill(gui().str("payouts.winner-line", "&#FFD24C&l•&r&#FFD24C &f%place% %clan%: &#FF6EC7%points% Points"),
                                "place", gui().str("payouts.places." + rank, "#" + rank), "clan", plugin.clanName(e.clan()),
                                "points", Numbers.grouped(e.points())));
                    }
                }
                lore.addAll(Text.fill(gui().list("payouts.next-bottom"), ph));
            }
            ItemStack item = Icons.of(paid ? Material.EMERALD : fin ? Material.NETHER_STAR : Material.EMERALD,
                    Text.fill(gui().str("payouts.name", "&#55FF55Payout #%period%"), ph), lore);
            pane.content(start + period - 1, item, null);
        }
        Cfg c = plugin.cfg();
        pane.footer(0, Icons.of(gui(), "team-top.points", Material.GOLDEN_SWORD,
                "koth", c.longValue("points.koth", 0), "stronghold", c.longValue("points.stronghold", 0),
                "warzone", c.longValue("points.warzone", 0), "outpost", c.longValue("points.outpost-per-minute", 0),
                "boss", c.longValue("points.boss", 100), "level", c.longValue("points.level", 5)), null);
    }

    private static long parse(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
