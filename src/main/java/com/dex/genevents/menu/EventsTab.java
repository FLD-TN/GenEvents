package com.dex.genevents.menu;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.season.WeekClock;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.event.EventService;
import com.dex.genevents.zone.Zones;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.UUID;

/** {@code events} (Chiến đấu group): running events, the next KOTH / Stronghold / Warzone / Treasure, outposts. */
public final class EventsTab implements MenuTab {

    private final GenEventsPlugin plugin;

    public EventsTab(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg gui() {
        return plugin.gui();
    }

    private String next(Zones.Type type) {
        long ms = plugin.events().untilNextOf(type);
        return ms < 0 ? gui().str("events.none", "&7Chưa có lịch") : WeekClock.duration(ms);
    }

    @Override
    public String id() {
        return "events";
    }

    @Override
    public ItemStack icon(Player viewer) {
        return Icons.of(gui(), "tabs.events", Material.NETHERITE_SWORD, "koth", next(Zones.Type.KOTH),
                "stronghold", next(Zones.Type.STRONGHOLD));
    }

    @Override
    public String title(Player viewer) {
        return gui().str("tabs.events.title", "Sự kiện");
    }

    @Override
    public void render(Player viewer, int page, Pane pane) {
        int i = 0;
        for (Zones.Type t : new Zones.Type[]{Zones.Type.KOTH, Zones.Type.STRONGHOLD, Zones.Type.WARZONE, Zones.Type.TREASURE}) {
            String key = t.name().toLowerCase();
            pane.content(i++, Icons.of(gui(), "events." + key, Material.CLOCK, "next", next(t)), null);
        }
        int slot = 7;
        for (EventService.Running r : plugin.events().running().values()) {
            if (slot >= 14) break;
            pane.content(slot++, Icons.of(gui(), "events.running", Material.BLAZE_POWDER, "name", r.zone().name(),
                    "clan", r.capper() == null ? "-" : plugin.clanName(r.capper()), "progress", r.progress(),
                    "left", WeekClock.duration(Math.max(0, r.endsAt() - System.currentTimeMillis()))), null);
        }
        slot = 14;
        for (Zones.Zone z : plugin.zones().of(Zones.Type.OUTPOST)) {
            if (slot >= 28) break;
            UUID owner = plugin.events().outpostOwner(z.id());
            pane.content(slot++, Icons.of(gui(), "events.outpost", Material.BEACON, "name", z.name(),
                    "clan", owner == null ? gui().str("events.no-owner", "&7Chưa ai chiếm") : plugin.clanName(owner),
                    "buff", gui().str("buffs." + z.buff().name().toLowerCase(), z.buff().name()),
                    "value", com.dex.gencore.util.Numbers.format(z.buffValue())), null);
        }
    }
}
