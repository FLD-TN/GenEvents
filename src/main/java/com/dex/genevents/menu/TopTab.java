package com.dex.genevents.menu;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.util.Numbers;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.points.Points;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.UUID;

/** {@code top}: the clan's Weekly Top points, the ranking of this payout and of the season. */
public final class TopTab implements MenuTab {

    private final GenEventsPlugin plugin;

    public TopTab(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String id() {
        return "top";
    }

    @Override
    public ItemStack icon(Player viewer) {
        return Icons.of(plugin.gui(), "tabs.top", Material.GOLDEN_HELMET);
    }

    @Override
    public String title(Player viewer) {
        return plugin.gui().str("tabs.top.title", "Bảng điểm");
    }

    @Override
    public void render(Player viewer, int page, Pane pane) {
        int period = plugin.payouts().period(GenMenuApi.week());
        UUID clan = plugin.clanOf(viewer.getUniqueId());
        pane.content(3, Icons.of(plugin.gui(), "top.mine", Material.WHITE_BANNER,
                "clan", clan == null ? "-" : plugin.clanName(clan), "period", period,
                "points", clan == null ? 0 : Numbers.grouped(plugin.points().of(period, clan)),
                "total", clan == null ? 0 : Numbers.grouped(plugin.points().total(clan, period))), null);
        List<Points.Entry> now = plugin.points().top(period, false, 6);
        List<Points.Entry> season = plugin.points().top(period, true, 6);
        for (int i = 0; i < 6; i++) {
            if (i < now.size()) pane.content(row(i, 0), line(i, now.get(i), "top.period-line"), null);
            if (i < season.size()) pane.content(row(i, 4), line(i, season.get(i), "top.season-line"), null);
        }
        pane.content(7, Icons.of(plugin.gui(), "top.period-head", Material.CLOCK, "period", period), null);
        pane.content(11, Icons.of(plugin.gui(), "top.season-head", Material.NETHER_STAR), null);
    }

    /** Rows 2-4 under the headers of row 1, two columns of three per ranking. */
    private static int row(int i, int column) {
        int r = 2 + i % 3;
        int c = column + (i / 3) * 2;
        return r * 7 + c;
    }

    private ItemStack line(int i, Points.Entry e, String path) {
        Material m = i == 0 ? Material.GOLD_BLOCK : i == 1 ? Material.IRON_BLOCK : i == 2 ? Material.COPPER_BLOCK
                : Material.PAPER;
        return Icons.of(m, com.dex.gencore.util.Text.fill(plugin.gui().str(path + ".name", "&f#%rank% %clan%"),
                        "rank", i + 1, "clan", plugin.clanName(e.clan())),
                com.dex.gencore.util.Text.fill(plugin.gui().list(path + ".lore"), "points", Numbers.grouped(e.points())));
    }
}
