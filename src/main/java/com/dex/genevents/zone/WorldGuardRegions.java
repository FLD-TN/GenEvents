package com.dex.genevents.zone;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

/** The only class touching WorldGuard: loaded only when WorldGuard is enabled (outpost platform / area regions). */
public final class WorldGuardRegions implements Zones.Regions {

    private static ProtectedRegion region(String world, String id) {
        World w = Bukkit.getWorld(world);
        if (w == null) return null;
        RegionManager rm = WorldGuard.getInstance().getPlatform().getRegionContainer().get(BukkitAdapter.adapt(w));
        return rm == null ? null : rm.getRegion(id);
    }

    @Override
    public boolean contains(String world, String id, Location l) {
        ProtectedRegion r = region(world, id);
        return r != null && r.contains(l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }

    @Override
    public int[] bounds(String world, String id) {
        ProtectedRegion r = region(world, id);
        if (r == null) return null;
        BlockVector3 a = r.getMinimumPoint();
        BlockVector3 b = r.getMaximumPoint();
        return new int[]{a.x(), a.y(), a.z(), b.x(), b.y(), b.z()};
    }

    /** The region exists in that world. */
    public static boolean exists(String world, String id) {
        return region(world, id) != null;
    }
}
