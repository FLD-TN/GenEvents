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

    /**
     * WorldGuard regions (set by the plugin when WorldGuard is on): {@code contains(world, region, location)} and
     * {@code bounds(world, region)} = {minX, minY, minZ, maxX, maxY, maxZ} or {@code null}.
     */
    public interface Regions {
        boolean contains(String world, String region, Location l);

        int[] bounds(String world, String region);
    }

    private static volatile Regions regions;

    public static void regions(Regions r) {
        regions = r;
    }

    /**
     * A zone. {@code region} (optional, outposts): WorldGuard region used instead of the pos1/pos2 box (the platform
     * where the % moves). {@code area} (optional, outposts): bigger WorldGuard region around it, the outpost area
     * (scoreboard, players without a clan pushed out); none = the zone itself.
     */
    public record Zone(String id, Type type, String name, String world, int minX, int minY, int minZ, int maxX,
                       int maxY, int maxZ, Buff buff, double buffValue, String region, String area) {

        public Zone {
            region = region == null ? "" : region;
            area = area == null ? "" : area;
        }

        public Zone(String id, Type type, String name, String world, int minX, int minY, int minZ, int maxX,
                    int maxY, int maxZ, Buff buff, double buffValue) {
            this(id, type, name, world, minX, minY, minZ, maxX, maxY, maxZ, buff, buffValue, "", "");
        }

        public Zone withName(String n) {
            return new Zone(id, type, n, world, minX, minY, minZ, maxX, maxY, maxZ, buff, buffValue, region, area);
        }

        public Zone withBuff(Buff b, double v) {
            return new Zone(id, type, name, world, minX, minY, minZ, maxX, maxY, maxZ, b, v, region, area);
        }

        public Zone withRegion(String r) {
            return new Zone(id, type, name, world, minX, minY, minZ, maxX, maxY, maxZ, buff, buffValue, r, area);
        }

        public Zone withArea(String a) {
            return new Zone(id, type, name, world, minX, minY, minZ, maxX, maxY, maxZ, buff, buffValue, region, a);
        }

        public boolean contains(Location l) {
            if (l.getWorld() == null || !l.getWorld().getName().equals(world)) return false;
            Regions r = regions;
            if (!region.isEmpty() && r != null) return r.contains(world, region, l);
            return l.getBlockX() >= minX && l.getBlockX() <= maxX
                    && l.getBlockY() >= minY && l.getBlockY() <= maxY
                    && l.getBlockZ() >= minZ && l.getBlockZ() <= maxZ;
        }

        /** Inside the outpost area ({@code area} region; without one, the zone itself). */
        public boolean inArea(Location l) {
            if (area.isEmpty()) return contains(l);
            if (l.getWorld() == null || !l.getWorld().getName().equals(world)) return false;
            Regions r = regions;
            return r != null && r.contains(world, area, l);
        }

        /** {minX, minY, minZ, maxX, maxY, maxZ} of the platform: the region's when one is set. */
        public int[] box() {
            Regions r = regions;
            int[] b = region.isEmpty() || r == null ? null : r.bounds(world, region);
            return b != null ? b : new int[]{minX, minY, minZ, maxX, maxY, maxZ};
        }

        /** {minX, minY, minZ, maxX, maxY, maxZ} of the area. */
        public int[] areaBox() {
            Regions r = regions;
            int[] b = area.isEmpty() || r == null ? null : r.bounds(world, area);
            return b != null ? b : box();
        }

        public List<Player> players() {
            List<Player> out = new ArrayList<>();
            World w = Bukkit.getWorld(world);
            if (w == null) return out;
            for (Player p : w.getPlayers()) {
                if (p.isDead() || p.getGameMode() == org.bukkit.GameMode.SPECTATOR) continue;
                // GenBots' bots never hold a KOTH / outpost
                if (p.hasMetadata("genbots-bot")) continue;
                if (contains(p.getLocation())) out.add(p);
            }
            return out;
        }

        public Location center() {
            World w = Bukkit.getWorld(world);
            int[] b = box();
            return w == null ? null : new Location(w, (b[0] + b[3]) / 2.0 + 0.5, b[4] + 1, (b[2] + b[5]) / 2.0 + 0.5);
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
                        Buff.valueOf(s.getString("buff", "NONE").toUpperCase(Locale.ROOT)), s.getDouble("buff-value", 0),
                        s.getString("region", ""), s.getString("area", "")));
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
                "GAPPLE (buff-value = số phút giữa 2 lần Minh Chủ nhận Golden Apple; chiếm được = x1 Enchanted Golden Apple;",
                "túi đầy thì vào Kho bang hội).",
                "Outpost: region = region WorldGuard của bệ chiếm (thay cho pos1/pos2), area = region WorldGuard của khu outpost",
                "(đổi scoreboard, đẩy người không có bang). /ge zone region <id> <region>, /ge zone area <id> <region>."));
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
                if (!z.region().isEmpty()) y.set(p + "region", z.region());
                if (!z.area().isEmpty()) y.set(p + "area", z.area());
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
                type == Type.OUTPOST ? Buff.DAMAGE_DEALT : Buff.NONE, type == Type.OUTPOST ? 5 : 0);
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
