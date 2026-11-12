package com.dex.genevents.event;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.genevents.GenEventsPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Generators that belong to nobody ({@code map-gens} in config.yml): high tier generators on the event map that drop
 * their items for anyone brave enough to collect them. Drops stop while {@code max-items} lie around.
 */
public final class MapGens {

    public record MapGen(String id, String world, double x, double y, double z, String generator, int interval,
                         int amount, int maxItems) {
    }

    private final GenEventsPlugin plugin;
    private List<MapGen> gens = List.of();
    private long tick;

    public MapGens(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    public void load(Cfg c) {
        List<MapGen> out = new ArrayList<>();
        for (String id : c.keys("map-gens")) {
            Cfg s = c.section("map-gens." + id);
            if (s == null) continue;
            out.add(new MapGen(id, s.str("world", "genpvp_events"), s.num("x", 0), s.num("y", 64), s.num("z", 0),
                    s.str("generator", "nether_star"), Math.max(1, s.integer("interval-seconds", 10)),
                    Math.max(1, s.integer("amount", 4)), Math.max(1, s.integer("max-items", 64))));
        }
        gens = List.copyOf(out);
    }

    public List<MapGen> all() {
        return gens;
    }

    /** Every second. */
    public void tick() {
        tick++;
        for (MapGen g : gens) {
            if (tick % g.interval() != 0) continue;
            World w = Bukkit.getWorld(g.world());
            if (w == null || !w.isChunkLoaded((int) Math.floor(g.x()) >> 4, (int) Math.floor(g.z()) >> 4)) continue;
            Location at = new Location(w, g.x(), g.y(), g.z());
            int lying = 0;
            for (Entity e : w.getNearbyEntities(at, 2, 2, 2)) {
                if (e instanceof Item i) lying += i.getItemStack().getAmount();
            }
            if (lying >= g.maxItems()) continue;
            ItemStack drop = GenMenuApi.dropItem(g.generator(), Math.min(g.amount(), g.maxItems() - lying));
            if (drop == null) continue;
            w.dropItem(at, drop);
        }
    }
}
