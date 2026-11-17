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

    /** Pika "Weekly Point System" / "Point System": the points of every action. */
    static ItemStack points(GenEventsPlugin plugin, String path) {
        Cfg c = plugin.cfg();
        return Icons.of(plugin.gui(), path, Material.GOLDEN_SWORD,
                "koth", c.longValue("points.koth", 0), "stronghold", c.longValue("points.stronghold", 0),
                "warzone", c.longValue("points.warzone", 0), "outpost", c.longValue("points.outpost-per-minute", 0),
                "boss", c.longValue("points.boss", 100), "level", c.longValue("points.level", 5));
    }
}
