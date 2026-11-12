package com.dex.genevents.menu;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.util.Numbers;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.points.Points;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * {@code team-top} (Pika "Team Top"): every clan ranked by the Weekly Top points of this payout period, 28 per
 * page (gold, iron and copper blocks for the podium), with the Weekly Point System and the player's own team.
 */
public final class TeamTopTab implements MenuTab {

    private static final int PER_PAGE = 28;

    private final GenEventsPlugin plugin;

    public TeamTopTab(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg gui() {
        return plugin.gui();
    }

    private List<Points.Entry> ranking() {
        int period = plugin.payouts().period(GenMenuApi.week());
        return plugin.points().top(period, false, 1000);
    }

    @Override
    public String id() {
        return "team-top";
    }

    @Override
    public ItemStack icon(Player viewer) {
        return Icons.of(gui(), "tabs.team-top", Material.GOLDEN_HELMET);
    }

    @Override
    public String title(Player viewer) {
        return gui().str("tabs.team-top.title", "Team Top");
    }

    @Override
    public int pages(Player viewer) {
        return Math.max(1, (ranking().size() + PER_PAGE - 1) / PER_PAGE);
    }

    @Override
    public void render(Player viewer, int page, Pane pane) {
        List<Points.Entry> all = ranking();
        for (int i = 0; i < PER_PAGE; i++) {
            int index = page * PER_PAGE + i;
            if (index >= all.size()) break;
            Points.Entry e = all.get(index);
            int place = index + 1;
            Material m = place == 1 ? Material.GOLD_BLOCK : place == 2 ? Material.IRON_BLOCK
                    : place == 3 ? Material.COPPER_BLOCK : Material.WHITE_BANNER;
            List<String> lore = new ArrayList<>(Text.fill(gui().list("team-top.entry-lore"), "place", place,
                    "points", Numbers.grouped(e.points()), "description", description(e.clan())));
            int shown = 0;
            for (UUID member : plugin.members(e.clan())) {
                if (shown++ >= 8) break;
                String n = Bukkit.getOfflinePlayer(member).getName();
                lore.add(Text.fill(gui().str("team-top.member", "&#FFD24C&l•&r&#FFD24C &f%player%"), "player", n == null ? "?" : n));
            }
            pane.content(i, Icons.of(m, plugin.clanName(e.clan()), lore), null);
        }
        if (all.isEmpty()) pane.content(17, Icons.of(gui(), "team-top.empty", Material.BARRIER), null);
        Cfg c = plugin.cfg();
        pane.footer(0, Icons.of(gui(), "team-top.points", Material.GOLDEN_SWORD,
                "koth", c.longValue("points.koth", 0), "stronghold", c.longValue("points.stronghold", 0),
                "warzone", c.longValue("points.warzone", 0), "outpost", c.longValue("points.outpost-per-minute", 0),
                "boss", c.longValue("points.boss", 100), "level", c.longValue("points.level", 5)), null);
        UUID mine = plugin.clanOf(viewer.getUniqueId());
        int period = plugin.payouts().period(GenMenuApi.week());
        int place = 0;
        for (int i = 0; i < all.size(); i++) if (all.get(i).clan().equals(mine)) place = i + 1;
        pane.footer(1, Icons.of(gui(), mine == null ? "team-top.mine-none" : "team-top.mine", Material.WHITE_BANNER,
                "clan", mine == null ? "-" : plugin.clanName(mine), "place", place == 0 ? "-" : "#" + place,
                "points", mine == null ? 0 : Numbers.grouped(plugin.points().of(period, mine)),
                "total", mine == null ? 0 : Numbers.grouped(plugin.points().total(mine, period)), "period", period), null);
    }

    private String description(UUID clan) {
        return plugin.clanDescription(clan);
    }
}
