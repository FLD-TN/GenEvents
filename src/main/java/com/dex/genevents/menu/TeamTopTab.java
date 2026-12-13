package com.dex.genevents.menu;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.util.Numbers;
import com.dex.gencore.util.Text;
import com.dex.genclans.api.Clan;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.points.Points;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * {@code team-top} (Pika "Top bang hội"): the teams of the Weekly Top of this payout period, 15 per page on slots
 * 12-16, 21-25, 30-34 (top 30 = 2 pages); the arrow on 26 turns the page (back arrow on 20). 50 = Your Team,
 * 52 = Weekly Point System. A click on a team shows it in Team Members ({@code /clan info <team>}).
 */
public final class TeamTopTab implements MenuTab {

    /** team-menu.top.layout (content 5 x 7): O teams, < > pages. */
    private com.dex.gencore.gui.Layout layout() {
        return com.dex.gencore.gui.Layout.tab(gui(), "team-menu.top");
    }

    private final GenEventsPlugin plugin;

    public TeamTopTab(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg gui() {
        return plugin.gui();
    }

    private int period() {
        return plugin.payouts().period(GenMenuApi.week());
    }

    private List<Points.Entry> ranking() {
        int max = Math.max(1, gui().integer("team-menu.top.max-teams", 30));
        List<Points.Entry> out = new ArrayList<>();
        for (Points.Entry e : plugin.points().top(period(), false, max, plugin::isClan)) out.add(e);
        return out;
    }

    @Override
    public String id() {
        return "team-top";
    }

    @Override
    public ItemStack icon(Player viewer) {
        return Icons.of(gui(), "team-menu.tabs.top", Material.GOLD_NUGGET);
    }

    @Override
    public String title(Player viewer) {
        return gui().str("team-menu.tabs.top.title", "Top bang hội");
    }

    @Override
    public int pages(Player viewer) {
        int per = Math.max(1, layout().count('O'));
        return Math.max(1, (ranking().size() + per - 1) / per);
    }

    @Override
    public boolean framePaging(Player viewer) {
        return false;
    }

    @Override
    public void render(Player viewer, int page, Pane pane) {
        List<Points.Entry> all = ranking();
        var lay = layout();
        int[] SLOTS = lay.virtualAll('O');
        int pages = Math.max(1, (all.size() + Math.max(1, SLOTS.length) - 1) / Math.max(1, SLOTS.length));
        for (int i = 0; i < SLOTS.length; i++) {
            int index = page * SLOTS.length + i;
            if (index >= all.size()) break;
            Points.Entry e = all.get(index);
            Clan c = plugin.clan(e.clan()).orElse(null);
            if (c == null) continue;
            List<String> lore = new ArrayList<>();
            for (String line : wrap(plugin.clanDescription(e.clan()), gui().integer("team-menu.top.wrap", 30))) {
                lore.add(Text.fill(gui().str("team-menu.top.description", "&#ADA7AE%line%"), "line", line));
            }
            lore.addAll(Text.fill(gui().list("team-menu.top.entry-lore"), "place", Numbers.grouped(index + 1),
                    "points", Numbers.grouped(e.points())));
            for (UUID member : c.members()) {
                lore.add(Text.fill(gui().str("team-menu.top.member", "  &f&l◦&f %player%"), "player", TeamItems.name(member)));
            }
            lore.addAll(gui().list("team-menu.top.entry-click"));
            String key = c.key();
            pane.slot(SLOTS[i], TeamItems.head(c.leader(), Text.fill(gui().str("team-menu.top.name", "&#55D8FF%clan%"),
                    "clan", c.plainName()), lore), click -> {
                if (click == ClickType.LEFT) viewer.performCommand("clan info " + key);
            });
        }
        if (all.isEmpty()) pane.slot(com.dex.gencore.gui.Layout.virtual(lay.middle('O')), Icons.of(gui(), "team-menu.top.empty", Material.BARRIER), null);
        if (page + 1 < pages) {
            pane.slot(com.dex.gencore.gui.Layout.virtual(lay.slot('>')), Icons.of(gui(), "team-menu.top.next", Material.ARROW), click -> pane.page(page + 1));
        }
        if (page > 0) {
            pane.slot(com.dex.gencore.gui.Layout.virtual(lay.slot('<')), Icons.of(gui(), "team-menu.top.previous", Material.ARROW), click -> pane.page(page - 1));
        }
        pane.slot(gui().integer("team-menu.top.your-team-slot", 49), TeamItems.yourTeam(plugin, viewer, all, period()),
                click -> pane.openTab("team-members"));
        pane.slot(TeamItems.seasonTotalSlot(plugin), TeamItems.seasonTotal(plugin, viewer, period()), null);
        pane.slot(gui().integer("team-menu.top.weekly-points-slot", 51), TeamItems.points(plugin, "team-menu.weekly-points"), null);
    }

    /** Splits a description into lines of about {@code width} characters (colour codes kept). */
    static List<String> wrap(String text, int width) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            if (line.length() > 0 && Text.plain(line + " " + word).length() > width) {
                out.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) line.append(' ');
            line.append(word);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }
}
