package com.dex.genevents;

import com.dex.gencore.api.event.SeasonPhaseEvent;
import com.dex.genclans.api.event.ClanDisbandEvent;
import com.dex.genevents.zone.Zones;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;

/** Outpost damage buffs, kills (warzones, kill points), payouts on the weekly rollover, disbanded clans. */
public final class EventListener implements Listener {

    private final GenEventsPlugin plugin;

    public EventListener(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Player attacker = event.getDamager() instanceof Player p ? p
                : event.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player p2 ? p2 : null;
        double mult = 1;
        if (attacker != null) mult += plugin.events().buff(attacker.getUniqueId(), Zones.Buff.DAMAGE_DEALT) / 100.0;
        if (event.getEntity() instanceof Player victim) {
            mult -= plugin.events().buff(victim.getUniqueId(), Zones.Buff.DAMAGE_TAKEN) / 100.0;
        }
        if (mult != 1) event.setDamage(event.getDamage() * Math.max(0, mult));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        plugin.events().kill(killer, victim);
        long pts = plugin.cfg().longValue("points.kill", 0);
        java.util.UUID clan = plugin.clanOf(killer.getUniqueId());
        java.util.UUID victimClan = plugin.clanOf(victim.getUniqueId());
        if (pts > 0 && clan != null && !clan.equals(victimClan)) plugin.addPoints(clan, pts, "kill");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWeek(SeasonPhaseEvent event) {
        if (!event.weekChanged()) return;
        plugin.payouts().weekChanged(event.oldWeek(), event.week());
        if (plugin.cfg().bool("outposts.reset-weekly", false)) plugin.events().resetOutposts();
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        plugin.events().quit(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDisband(ClanDisbandEvent event) {
        plugin.events().forget(event.clan().uuid());
        if (plugin.cfg().bool("payout.forget-disbanded", true)) plugin.points().forget(event.clan().uuid());
    }
}
