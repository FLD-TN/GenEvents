package com.dex.genevents.menu;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.season.WeekClock;
import com.dex.gencore.util.Numbers;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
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
 * {@code team-payouts} (Pika "Giải thưởng bang hội"): one item per payout of the season on row 2 (slots by the number of
 * payouts, {@code team-menu.payouts.slots}). Past payouts show their date, prizes and winners; the next ones the
 * date, prizes and a countdown; the last one is the season-total payout (crown head). 49 = Your Team,
 * 51 = Point System.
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
        return Icons.of(gui(), "team-menu.tabs.payouts", Material.EMERALD);
    }

    @Override
    public String title(Player viewer) {
        return gui().str("team-menu.tabs.payouts.title", "Giải thưởng bang hội");
    }

    private String date(long ms) {
        ZoneId z;
        try {
            z = ZoneId.of(plugin.cfg().str("timezone", "Asia/Ho_Chi_Minh"));
        } catch (Exception ex) {
            z = ZoneId.systemDefault();
        }
        return DateTimeFormatter.ofPattern(gui().str("team-menu.payouts.date-format", "dd/MM/yy")).withZone(z)
                .format(Instant.ofEpochMilli(ms));
    }

    /** Row-2 slots for {@code count} payouts (Pika: 3 = 21, 23, 25; 4 = 21, 22, 24, 25). */
    private List<Integer> slots(int count) {
        List<Integer> out = new ArrayList<>();
        for (String s : gui().list("team-menu.payouts.slots." + count)) {
            try {
                out.add(Integer.parseInt(s.trim()));
            } catch (NumberFormatException ignored) {
                // skip
            }
        }
        if (out.size() >= count) return out;
        out.clear();
        int start = 20 + Math.max(0, (7 - count) / 2);
        for (int i = 0; i < count; i++) out.add(start + i);
        return out;
    }

    private String place(int rank) {
        return gui().str("team-menu.payouts.places." + rank, "#" + rank);
    }

    @Override
    public void render(Player viewer, int page, Pane pane) {
        int last = Math.min(7, plugin.payouts().lastPeriod());
        int top = Math.max(1, plugin.cfg().integer("payout.top", 3));
        List<Integer> slots = slots(last);
        String p = "team-menu.payouts.";
        for (int period = 1; period <= last; period++) {
            boolean paid = plugin.payouts().paid(period);
            boolean fin = period == last;
            long at = paid ? parse(plugin.points().kv("payout-at:" + period)) : plugin.payouts().payoutTime(period);
            Object[] ph = {"period", period, "date", date(at),
                    "left", WeekClock.duration(Math.max(0, at - System.currentTimeMillis()))};
            List<String> lore = new ArrayList<>(Text.fill(gui().list(p + (paid ? "past-top" : "next-top")), ph));
            if (fin) lore.addAll(Text.fill(gui().list(p + "final-text"), ph));
            lore.addAll(Text.fill(gui().list(p + "prize-top"), ph));
            String base = fin && plugin.cfg().has("payout.display.final-ranks") ? "payout.display.final-ranks."
                    : "payout.display.ranks.";
            for (int rank = 1; rank <= top; rank++) {
                lore.add(Text.fill(gui().str(p + "prize-line", " %place% &7▸ &#8CE299%prize%"),
                        "place", place(rank), "prize", plugin.cfg().str(base + rank, "-")));
            }
            if (paid) {
                lore.addAll(Text.fill(gui().list(p + "winners-top"), ph));
                int rank = 0;
                for (Map.Entry<String, Long> w : plugin.payouts().winners(period)) {
                    rank++;
                    lore.add(Text.fill(gui().str(p + "winner-line", "&7&l◦&7 %place% &f%clan%: &#FF6EC7%points% điểm"),
                            "place", place(rank), "clan", Text.plain(w.getKey()),
                            "points", Numbers.grouped(w.getValue())));
                }
                lore.addAll(Text.fill(gui().list(p + "past-bottom"), ph));
            } else {
                lore.addAll(Text.fill(gui().list(p + "next-bottom"), ph));
            }
            String item = fin ? "final" : "payout";
            String name = Text.fill(gui().str(p + (paid ? "name-past" : "name-next"), "Đợt thưởng #%period%"), ph);
            ItemStack icon = Icons.texture(Icons.of(Icons.material(gui().str(p + item + ".material",
                            fin ? "PLAYER_HEAD" : "EMERALD"), Material.EMERALD), name, lore),
                    gui().str(p + item + ".texture", ""));
            pane.slot(slots.get(period - 1), icon, null);
        }
        int period = plugin.payouts().period(GenMenuApi.week());
        pane.slot(49, TeamItems.yourTeam(plugin, viewer, plugin.points().top(period, false, 100000, plugin::isClan), period),
                click -> pane.openTab("team-members"));
        pane.slot(TeamItems.seasonTotalSlot(plugin), TeamItems.seasonTotal(plugin, viewer, period), null);
        pane.slot(51, TeamItems.points(plugin, "team-menu.points"), null);
    }

    private static long parse(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
