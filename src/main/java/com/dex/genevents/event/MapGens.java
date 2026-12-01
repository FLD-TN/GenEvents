package com.dex.genevents.event;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.genevents.GenEventsPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generators that belong to nobody: high tier generators on the event map (Cứ Điểm) that drop their items on the
 * ground for anyone brave enough to collect them, like the shop's generators (8 s x4, the drop's sell price = income x
 * interval / amount). Drops stop while {@code max-items} lie around. Two sources: {@code map-gens} in config.yml
 * (written by hand) and {@code mapgens.yml} (written by {@code /ge mapgen add / remove}, owner 26/11/2026: so the
 * config stays an untouched default and keeps updating with the jar).
 */
public final class MapGens implements org.bukkit.event.Listener {

    public record MapGen(String id, String world, double x, double y, double z, String generator, int interval,
                         int amount, int maxItems, boolean fromCommand) {
    }

    private final GenEventsPlugin plugin;
    private final File file;
    private List<MapGen> gens = List.of();
    /** {@code /ge mapgen} entries, by id (saved to mapgens.yml). */
    private final Map<String, MapGen> placed = new LinkedHashMap<>();
    private long tick;
    /** Floating "name xamount" over each map generator's drops (not saved: spawned again when missing). */
    private final Map<String, org.bukkit.entity.TextDisplay> holos = new java.util.HashMap<>();

    public MapGens(GenEventsPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "mapgens.yml");
    }

    public void load(Cfg c) {
        List<MapGen> out = new ArrayList<>();
        for (String id : c.keys("map-gens")) {
            Cfg s = c.section("map-gens." + id);
            if (s == null) continue;
            out.add(new MapGen(id, s.str("world", "genpvp_events"), s.num("x", 0), s.num("y", 64), s.num("z", 0),
                    s.str("generator", "nether_star"), Math.max(1, s.integer("interval-seconds", 8)),
                    Math.max(1, s.integer("amount", 4)), Math.max(1, s.integer("max-items", 64)), false));
        }
        placed.clear();
        if (file.exists()) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
            ConfigurationSection root = y.getConfigurationSection("map-gens");
            if (root != null) {
                for (String id : root.getKeys(false)) {
                    ConfigurationSection s = root.getConfigurationSection(id);
                    if (s == null) continue;
                    placed.put(id, new MapGen(id, s.getString("world", "world"), s.getDouble("x"), s.getDouble("y"),
                            s.getDouble("z"), s.getString("generator", "nether_star"), Math.max(1, s.getInt("interval-seconds", 8)),
                            Math.max(1, s.getInt("amount", 4)), Math.max(1, s.getInt("max-items", 64)), true));
                }
            }
        }
        out.addAll(placed.values());
        gens = List.copyOf(out);
        clearHolos();
    }

    /** Removes every floating name (reload, plugin disabled). */
    public void clearHolos() {
        for (var d : holos.values()) if (d != null && d.isValid()) d.remove();
        holos.clear();
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of(
                "GenEvents - mapgens.yml: máy rơi đồ trên map (không của ai, ai cũng nhặt được).",
                "Thêm / xoá bằng lệnh: /ge mapgen add <loại máy> [giây] [số món] [tối đa], /ge mapgen remove <id>, /ge mapgen list.",
                "Sửa tay xong thì /ge reload."));
        for (MapGen g : placed.values()) {
            String p = "map-gens." + g.id() + ".";
            y.set(p + "world", g.world());
            y.set(p + "x", g.x());
            y.set(p + "y", g.y());
            y.set(p + "z", g.z());
            y.set(p + "generator", g.generator());
            y.set(p + "interval-seconds", g.interval());
            y.set(p + "amount", g.amount());
            y.set(p + "max-items", g.maxItems());
        }
        try {
            y.save(file);
        } catch (IOException ex) {
            plugin.getLogger().severe("Could not save mapgens.yml: " + ex.getMessage());
        }
    }

    /** Adds a generator dropping at {@code at} (a free id: mg1, mg2...). */
    public MapGen add(Location at, String generator, int interval, int amount, int maxItems) {
        int n = 1;
        while (placed.containsKey("mg" + n) || exists("mg" + n)) n++;
        MapGen g = new MapGen("mg" + n, at.getWorld().getName(), at.getX(), at.getY(), at.getZ(), generator,
                Math.max(1, interval), Math.max(1, amount), Math.max(1, maxItems), true);
        placed.put(g.id(), g);
        save();
        List<MapGen> out = new ArrayList<>(gens);
        out.add(g);
        gens = List.copyOf(out);
        return g;
    }

    private boolean exists(String id) {
        for (MapGen g : gens) if (g.id().equals(id)) return true;
        return false;
    }

    /** Removes a {@code /ge mapgen} generator; false when there is none (or it is in config.yml). */
    public boolean remove(String id) {
        if (placed.remove(id) == null) return false;
        var holo = holos.remove(id);
        if (holo != null && holo.isValid()) holo.remove();
        save();
        gens = gens.stream().filter(g -> !(g.fromCommand() && g.id().equals(id))).toList();
        return true;
    }

    public List<MapGen> all() {
        return gens;
    }

    /** Every second. */
    public void tick() {
        tick++;
        for (MapGen g : gens) {
            World w = Bukkit.getWorld(g.world());
            if (w == null || !w.isChunkLoaded((int) Math.floor(g.x()) >> 4, (int) Math.floor(g.z()) >> 4)) continue;
            Location at = new Location(w, g.x(), g.y(), g.z());
            int lying = lying(w, at, g.generator());
            // owner 26/11/2026: drops only while a player stands within map-gens-player-radius blocks (8)
            if (tick % g.interval() == 0 && lying < g.maxItems() && playerNear(at)) {
                ItemStack drop = GenMenuApi.dropItem(g.generator(), Math.min(g.amount(), g.maxItems() - lying));
                if (drop != null) {
                    // dropped straight down, not flying off the platform
                    org.bukkit.entity.Item dropped = w.dropItem(at, drop);
                    dropped.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
                    // owner 01/12/2026: item cleaners (LagFixer) skip invulnerable items: map drops stay to be picked up
                    dropped.setInvulnerable(true);
                    lying += drop.getAmount();
                }
            }
            holo(g, w, at, lying);
        }
    }

    /**
     * A drop was picked up (player, hopper): the name over that generator is updated on the next tick instead of on
     * the next second (owner 26/11/2026: it stayed for a moment after the item was gone).
     */
    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(org.bukkit.event.entity.EntityPickupItemEvent event) {
        soon(event.getItem().getLocation());
    }

    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    public void onHopper(org.bukkit.event.inventory.InventoryPickupItemEvent event) {
        soon(event.getItem().getLocation());
    }

    private void soon(Location l) {
        if (l.getWorld() == null) return;
        for (MapGen g : gens) {
            if (!g.world().equals(l.getWorld().getName())) continue;
            double dx = g.x() - l.getX(), dy = g.y() - l.getY(), dz = g.z() - l.getZ();
            if (dx * dx + dy * dy + dz * dz > 16) continue;
            Bukkit.getScheduler().runTask(plugin, () -> refresh(g));
        }
    }

    private void refresh(MapGen g) {
        World w = Bukkit.getWorld(g.world());
        if (w == null || !w.isChunkLoaded((int) Math.floor(g.x()) >> 4, (int) Math.floor(g.z()) >> 4)) return;
        Location at = new Location(w, g.x(), g.y(), g.z());
        holo(g, w, at, lying(w, at, g.generator()));
    }

    /** A player (not spectating) within map-gens-player-radius blocks; 0 = no need. */
    private boolean playerNear(Location at) {
        double r = plugin.cfg().num("map-gens-player-radius", 8);
        if (r <= 0) return true;
        for (org.bukkit.entity.Player p : at.getNearbyPlayers(r)) {
            if (p.getGameMode() != org.bukkit.GameMode.SPECTATOR) return true;
        }
        return false;
    }

    /** Drops of this generator lying around it. */
    private static int lying(World w, Location at, String generator) {
        ItemStack like = GenMenuApi.dropItem(generator, 1);
        int n = 0;
        for (Entity e : w.getNearbyEntities(at, 2, 2, 2)) {
            if (e instanceof Item i && (like == null || i.getItemStack().isSimilar(like))) n += i.getItemStack().getAmount();
        }
        return n;
    }

    /** "Prism Shard x12" over the drops (gui.yml map-gen-hologram), hidden while none lie there. */
    private void holo(MapGen g, World w, Location at, int lying) {
        org.bukkit.entity.TextDisplay d = holos.get(g.id());
        if (lying <= 0) {
            if (d != null && d.isValid()) d.remove();
            holos.remove(g.id());
            return;
        }
        ItemStack like = GenMenuApi.dropItem(g.generator(), 1);
        net.kyori.adventure.text.Component name = like != null && like.hasItemMeta() && like.getItemMeta().hasDisplayName()
                ? like.getItemMeta().displayName() : net.kyori.adventure.text.Component.text(g.generator());
        // template around the item's own name (its colours kept): "%name% &7x&e%amount%"
        String tpl = com.dex.gencore.util.Text.fill(plugin.gui().str("map-gen-hologram", "%name% &7x&e%amount%"),
                "amount", com.dex.gencore.util.Numbers.grouped(lying));
        String[] parts = tpl.split("%name%", -1);
        net.kyori.adventure.text.Component text = com.dex.gencore.util.Text.color(parts[0]);
        for (int i = 1; i < parts.length; i++) text = text.append(name).append(com.dex.gencore.util.Text.color(parts[i]));
        if (d == null || !d.isValid()) {
            d = w.spawn(at.clone().add(0, plugin.cfg().num("map-gens-hologram-height", 0.6), 0),
                    org.bukkit.entity.TextDisplay.class, t -> {
                        t.setPersistent(false);
                        t.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
                        t.setShadowed(true);
                    });
            holos.put(g.id(), d);
        }
        d.text(text);
    }
}
