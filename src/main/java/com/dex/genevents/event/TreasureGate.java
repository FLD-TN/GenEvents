package com.dex.genevents.event;

import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.zone.Zones;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * Phòng kho báu world closed while the rooms are closed (owner 26/11/2026: everybody starts together, nobody waits in
 * the rooms before they open). Any teleport into it (/warp treasure, /home, /back, /tpa...) is refused while closed;
 * when the rooms close, and at login, players still in it are sent out ({@code treasure.leave-command}).
 * Staff with {@code genevents.treasure.bypass} are never stopped. config.yml {@code treasure.lock-world}.
 */
public final class TreasureGate implements Listener {

    private final GenEventsPlugin plugin;

    public TreasureGate(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    private String worldName() {
        return plugin.cfg().str("treasure.lock-world", "Treasure");
    }

    private boolean locked() {
        return !worldName().isBlank() && plugin.events().runningTreasure() == null;
    }

    private static boolean bypass(Player p) {
        return p.hasPermission("genevents.treasure.bypass");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.getTo() == null || event.getTo().getWorld() == null) return;
        if (!event.getTo().getWorld().getName().equals(worldName())) return;
        if (event.getFrom().getWorld() == event.getTo().getWorld()) return;
        if (!locked() || bypass(event.getPlayer())) return;
        event.setCancelled(true);
        long ms = plugin.events().untilNextOf(Zones.Type.TREASURE);
        plugin.messages().send(event.getPlayer(), "treasure-closed",
                "time", ms < 0 ? "-" : com.dex.gencore.season.WeekClock.duration(ms));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline() && locked() && !bypass(p) && p.getWorld().getName().equals(worldName())) sendOut(p);
        }, 10L);
    }

    /** The rooms closed: everybody still in the world goes out. */
    public void closed() {
        World w = Bukkit.getWorld(worldName());
        if (w == null) return;
        for (Player p : java.util.List.copyOf(w.getPlayers())) {
            if (!bypass(p)) sendOut(p);
        }
    }

    private void sendOut(Player p) {
        String cmd = plugin.cfg().str("treasure.leave-command", "spawn %player%");
        if (!cmd.isBlank()) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.replace("%player%", p.getName()));
        }
        // the command did not move him (no such command): the main world's spawn
        if (p.getWorld().getName().equals(worldName())) p.teleport(Bukkit.getWorlds().get(0).getSpawnLocation());
        plugin.messages().send(p, "treasure-sent-out");
    }
}
