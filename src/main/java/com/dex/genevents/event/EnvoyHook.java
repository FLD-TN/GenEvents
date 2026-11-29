package com.dex.genevents.event;

import com.dex.genevents.GenEventsPlugin;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

/**
 * CrazyEnvoys start / end (owner 29/11/2026): schedules with {@code wait-for: envoy} run again every-minutes-after-end
 * after the envoy ENDS, and the board shows it as running meanwhile. No compile dependency: the event classes are
 * looked up in CrazyEnvoys' own class loader; without CrazyEnvoys nothing happens.
 */
public final class EnvoyHook implements Listener {

    private EnvoyHook() {
    }

    @SuppressWarnings("unchecked")
    public static void register(GenEventsPlugin plugin) {
        Plugin ce = Bukkit.getPluginManager().getPlugin("CrazyEnvoys");
        if (ce == null) return;
        EnvoyHook hook = new EnvoyHook();
        try {
            ClassLoader cl = ce.getClass().getClassLoader();
            Class<? extends Event> start = (Class<? extends Event>) Class.forName(
                    "com.badbones69.crazyenvoys.api.events.EnvoyStartEvent", true, cl);
            Class<? extends Event> end = (Class<? extends Event>) Class.forName(
                    "com.badbones69.crazyenvoys.api.events.EnvoyEndEvent", true, cl);
            Bukkit.getPluginManager().registerEvent(start, hook, EventPriority.MONITOR, (l, e) -> {
                if (start.isInstance(e) && !(e instanceof org.bukkit.event.Cancellable c && c.isCancelled())) {
                    plugin.events().envoyStarted();
                }
            }, plugin, false);
            Bukkit.getPluginManager().registerEvent(end, hook, EventPriority.MONITOR, (l, e) -> {
                if (end.isInstance(e)) plugin.events().envoyEnded();
            }, plugin, false);
            plugin.getLogger().info("Hooked into CrazyEnvoys (wait-for: envoy schedules)");
        } catch (ReflectiveOperationException | ClassCastException | LinkageError ex) {
            plugin.getLogger().warning("CrazyEnvoys found but its events could not be hooked: " + ex);
        }
    }
}
