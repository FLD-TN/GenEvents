package com.dex.genevents.menu;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.util.Numbers;
import com.dex.gencore.util.Text;
import com.dex.genclans.api.Clan;
import com.dex.genclans.api.ClanRole;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.points.Points;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Items shared by Team Top and Team Payouts (gui.yml {@code team-menu}): Your Team, the Point System. */
final class TeamItems {

    private TeamItems() {
    }

    static String name(UUID player) {
        String n = player == null ? null : Bukkit.getOfflinePlayer(player).getName();
        return n == null ? "?" : n;
    }

    static ItemStack head(UUID owner, String name, List<String> lore) {
        ItemStack head = Icons.of(Material.PLAYER_HEAD, name, lore);
        if (owner != null && head.getItemMeta() instanceof SkullMeta sm) {
            OfflinePlayer op = Bukkit.getOfflinePlayer(owner);
            com.dex.gencore.util.Heads.owner(sm, owner, op.getName());
            head.setItemMeta(sm);
        }
        return head;
    }

    static String vices(Clan c, Cfg gui) {
        List<String> out = new ArrayList<>();
        for (UUID m : c.members()) if (c.roleOf(m) == ClanRole.VICE) out.add(name(m));
        return out.isEmpty() ? gui.str("team-menu.none", "Không có") : String.join(", ", out);
    }

    /** The viewer's own head with their team (Pika "Your Team"); click = Team Members. */
    static ItemStack yourTeam(GenEventsPlugin plugin, Player viewer, List<Points.Entry> ranking, int period) {
        Cfg gui = plugin.gui();
        UUID mine = plugin.clanOf(viewer.getUniqueId());
        Clan c = plugin.clan(mine).orElse(null);
        String title = gui.str("team-menu.your-team.name", "&#55D8FFBang hội của bạn");
        if (c == null) return head(viewer.getUniqueId(), title, gui.list("team-menu.your-team.no-team"));
        int place = 0;
        for (int i = 0; i < ranking.size(); i++) if (ranking.get(i).clan().equals(mine)) place = i + 1;
        return head(viewer.getUniqueId(), title, Text.fill(gui.list("team-menu.your-team.lore"),
                "clan", c.plainName(), "leader", name(c.leader()), "vices", vices(c, gui),
                "place", place == 0 ? "-" : Numbers.grouped(place),
                "points", Numbers.grouped(plugin.points().of(period, mine))));
    }

    /**
     * Owner 13/12/2026: slot 50 of Team Top and Team Payouts, the season total (every payout period added up): the
     * viewer's team (place, total, this period) and the season top. No click.
     */
    static ItemStack seasonTotal(GenEventsPlugin plugin, Player viewer, int period) {
        Cfg gui = plugin.gui();
        String p = "team-menu.season-total.";
        List<Points.Entry> season = plugin.points().top(Integer.MAX_VALUE, true, 100000, plugin::isClan);
        UUID mine = plugin.clanOf(viewer.getUniqueId());
        Clan c = plugin.clan(mine).orElse(null);
        List<String> lore = new ArrayList<>();
        if (c == null) {
            lore.addAll(gui.list(p + "no-team"));
        } else {
            int place = 0;
            long total = 0;
            for (int i = 0; i < season.size(); i++) {
                if (season.get(i).clan().equals(mine)) {
                    place = i + 1;
                    total = season.get(i).points();
                }
            }
            lore.addAll(Text.fill(gui.list(p + "lore"), "clan", c.plainName(),
                    "place", place == 0 ? "-" : Numbers.grouped(place), "points", Numbers.grouped(total),
                    "points_period", Numbers.grouped(plugin.points().of(period, mine)), "period", period));
        }
        int lines = Math.max(0, gui.integer(p + "top-lines", 5));
        if (lines > 0) {
            lore.addAll(gui.list(p + "top-title"));
            if (season.isEmpty()) lore.add(gui.str(p + "top-empty", "&7Chưa có bang hội nào có điểm"));
            for (int i = 0; i < Math.min(lines, season.size()); i++) {
                Points.Entry e = season.get(i);
                lore.add(Text.fill(gui.str(p + "top-line", "&#8FD3FF&l◦&#8FD3FF &f#%place% %clan%: &#FF6EC7%points%"),
                        "place", i + 1, "clan", plugin.clan(e.clan()).map(Clan::plainName).orElse("?"),
                        "points", Numbers.grouped(e.points())));
            }
        }
        Material m = Icons.material(gui.str(p + "material", "NETHER_STAR"), Material.NETHER_STAR);
        return Icons.texture(Icons.of(m, gui.str(p + "name", "&#C9A0FFĐiểm cả mùa"), lore), gui.str(p + "texture", ""));
    }

    static int seasonTotalSlot(GenEventsPlugin plugin) {
        return plugin.gui().integer("team-menu.season-total.slot", 50);
    }

    /** Pika "Weekly Point System" / "Point System": the points of every action. */
    static ItemStack points(GenEventsPlugin plugin, String path) {
        Cfg c = plugin.cfg();
        return Icons.of(plugin.gui(), path, Material.GOLDEN_SWORD,
                "koth", c.longValue("points.koth", 0), "stronghold", c.longValue("points.stronghold", 0),
                "warzone", c.longValue("points.warzone", 0), "outpost", c.longValue("points.outpost-hold", 50),
                "boss", c.longValue("points.boss", 100), "level", c.longValue("points.level", 5));
    }
}
