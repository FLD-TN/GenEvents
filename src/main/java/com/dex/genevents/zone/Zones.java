package com.dex.genevents.zone;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

/**
 * {@code zones.yml}: boxes of the event world made with {@code /ge pos1}, {@code /ge pos2},
 * {@code /ge zone create <id> <type>}. Outposts also carry a {@code buff}.
 */
public final class Zones {

    public enum Type { KOTH, STRONGHOLD, OUTPOST, WARZONE, TREASURE }

    public enum Buff { NONE, DAMAGE_DEALT, DAMAGE_TAKEN, GEN_MONEY, GAPPLE }

    public record Zone(String id, Type type, String name, String world, int minX, int minY, int minZ, int maxX,
                       int maxY, int maxZ, Buff buff, double buffValue) {

        public boolean contains(Location l) {
            return l.getWorld() != null && l.getWorld().getName().equals(world)
                    && l.getBlockX() >= minX && l.getBlockX() <= maxX
                    && l.getBlockY() >= minY && l.getBlockY() <= maxY
                    && l.getBlockZ() >= minZ && l.getBlockZ() <= maxZ;
        }

        public List<Player> players() {
            List<Player> out = new ArrayList<>();
            World w = Bukkit.getWorld(world);
            if (w == null) return out;
            for (Player p : w.getPlayers()) {
                if (p.isDead() || p.getGameMode() == org.bukkit.GameMode.SPECTATOR) continue;
                if (contains(p.getLocation())) out.add(p);
            }
            return out;
        }

        public Location center() {
            World w = Bukkit.getWorld(world);
            return w == null ? null : new Location(w, (minX + maxX) / 2.0 + 0.5, maxY + 1, (minZ + maxZ) / 2.0 + 0.5);
        }
    }

    private final File file;
    private final Logger log;
    private final Map<String, Zone> zones = new LinkedHashMap<>();

    public Zones(File file, Logger log) {
        this.file = file;
        this.log = log;
    }

    public void load() {
        zones.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection root = y.getConfigurationSection("zones");
        if (root == null) return;
        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) continue;
            try {
                zones.put(id, new Zone(id, Type.valueOf(s.getString("type", "KOTH").toUpperCase(Locale.ROOT)),
                        s.getString("name", id), s.getString("world", "world"),
                        s.getInt("min.x"), s.getInt("min.y"), s.getInt("min.z"),
                        s.getInt("max.x"), s.getInt("max.y"), s.getInt("max.z"),
                        Buff.valueOf(s.getString("buff", "NONE").toUpperCase(Locale.ROOT)), s.getDouble("buff-value", 0)));
            } catch (IllegalArgumentException ex) {
                log.warning("[zones.yml] " + id + ": " + ex.getMessage());
            }
        }
    }

    public void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of(
                "GenEvents - zones.yml: vùng sự kiện. Tạo bằng /ge pos1, /ge pos2, /ge zone create <id> <loại>.",
                "type: KOTH / STRONGHOLD / OUTPOST / WARZONE / TREASURE. name: tên hiển thị.",
                "Outpost: buff = DAMAGE_DEALT / DAMAGE_TAKEN (buff-value = %), GEN_MONEY (buff-value = hệ số, 2 = x2),",
                "GAPPLE (buff-value = số phút giữa 2 lần nhận táo vàng phù phép khi đứng trên bệ)."));
        for (Zone z : zones.values()) {
            String p = "zones." + z.id() + ".";
            y.set(p + "type", z.type().name());
            y.set(p + "name", z.name());
            y.set(p + "world", z.world());
            y.set(p + "min.x", z.minX());
            y.set(p + "min.y", z.minY());
            y.set(p + "min.z", z.minZ());
            y.set(p + "max.x", z.maxX());
            y.set(p + "max.y", z.maxY());
            y.set(p + "max.z", z.maxZ());
            if (z.type() == Type.OUTPOST) {
                y.set(p + "buff", z.buff().name());
                y.set(p + "buff-value", z.buffValue());
            }
        }
        try {
            y.save(file);
        } catch (IOException ex) {
            log.severe("Could not save zones.yml: " + ex.getMessage());
        }
    }

    public Zone create(String id, Type type, Location a, Location b) {
        Zone z = new Zone(id, type, id, a.getWorld().getName(),
                Math.min(a.getBlockX(), b.getBlockX()), Math.min(a.getBlockY(), b.getBlockY()),
                Math.min(a.getBlockZ(), b.getBlockZ()), Math.max(a.getBlockX(), b.getBlockX()),
                Math.max(a.getBlockY(), b.getBlockY()), Math.max(a.getBlockZ(), b.getBlockZ()),
                type == Type.OUTPOST ? Buff.DAMAGE_DEALT : Buff.NONE, type == Type.OUTPOST ? 4 : 0);
        zones.put(id, z);
        save();
        return z;
    }

    public void put(Zone z) {
        zones.put(z.id(), z);
        save();
    }

    public boolean remove(String id) {
        boolean r = zones.remove(id) != null;
        if (r) save();
        return r;
    }

    public Zone get(String id) {
        return id == null ? null : zones.get(id);
    }

    public Collection<Zone> all() {
        return zones.values();
    }

    public List<Zone> of(Type type) {
        List<Zone> out = new ArrayList<>();
        for (Zone z : zones.values()) if (z.type() == type) out.add(z);
        return out;
    }

    public Zone at(Location l, Type type) {
        for (Zone z : zones.values()) if (z.type() == type && z.contains(l)) return z;
        return null;
    }
}
