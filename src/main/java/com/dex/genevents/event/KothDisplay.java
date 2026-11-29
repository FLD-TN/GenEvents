package com.dex.genevents.event;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.season.WeekClock;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.zone.Zones;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Looks of the KOTH (owner 22/11/2026, after the BoxKOTH "Bang Hội Chiến" plugin, but per player): the TAB
 * scoreboard placeholders ({@code %genevents_koth_*%}, shown within {@code koth-display.near-radius} blocks of a running
 * KOTH), a live ranking hologram and a "next KOTH" hologram per zone, the start title, the holder message + sound,
 * the holder glowing and the reminders before a scheduled start. Texts: gui.yml {@code koth-display}, messages.yml.
 */
public final class KothDisplay {

    private final GenEventsPlugin plugin;
    /** player -> id of the running KOTH zone he is near */
    private final Map<UUID, String> near = new HashMap<>();
    /** zone id -> [ranking, info] */
    private final Map<String, TextDisplay[]> holos = new HashMap<>();
    private final Set<UUID> glowing = new HashSet<>();
    private final Set<String> reminded = new HashSet<>();
    private final File holoFile;
    private YamlConfiguration holoData;

    public KothDisplay(GenEventsPlugin plugin) {
        this.plugin = plugin;
        this.holoFile = new File(plugin.getDataFolder(), "koth-holograms.yml");
        this.holoData = YamlConfiguration.loadConfiguration(holoFile);
        Bukkit.getScheduler().runTaskTimer(plugin, this::nearTick, 10L, 10L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::second, 20L, 20L);
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    private Cfg gui() {
        return plugin.gui();
    }

    private List<Zones.Zone> zones() {
        return plugin.zones().of(Zones.Type.KOTH);
    }

    private EventService.Running running(String zoneId) {
        EventService.Running r = plugin.events().running().get(zoneId);
        return r != null && r.zone().type() == Zones.Type.KOTH ? r : null;
    }

    // ------------------------------------------------------------------ near (scoreboard)

    /** Blocks from the player to the zone box (0 inside). */
    private static double distance(Zones.Zone z, Location l) {
        double dx = Math.max(0, Math.max(z.minX() - l.getX(), l.getX() - (z.maxX() + 1)));
        double dy = Math.max(0, Math.max(z.minY() - l.getY(), l.getY() - (z.maxY() + 1)));
        double dz = Math.max(0, Math.max(z.minZ() - l.getZ(), l.getZ() - (z.maxZ() + 1)));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private void nearTick() {
        double radius = cfg().num("koth-display.near-radius", 10);
        double out = radius + cfg().num("koth-display.hysteresis", 3);
        for (Player p : Bukkit.getOnlinePlayers()) {
            String was = near.get(p.getUniqueId());
            String now = null;
            for (Zones.Zone z : zones()) {
                if (running(z.id()) == null || !z.world().equalsIgnoreCase(p.getWorld().getName())) continue;
                double d = distance(z, p.getLocation());
                // a little further to leave than to enter: no flickering on the edge
                if (d <= radius || (z.id().equals(was) && d <= out)) {
                    now = z.id();
                    break;
                }
            }
            if (now == null) near.remove(p.getUniqueId());
            else near.put(p.getUniqueId(), now);
        }
        near.keySet().removeIf(u -> Bukkit.getPlayer(u) == null);
    }

    /** The running KOTH a player sees: the one he is near, else the first running one. */
    private EventService.Running view(UUID player) {
        String id = player == null ? null : near.get(player);
        EventService.Running r = id == null ? null : running(id);
        if (r != null) return r;
        for (Zones.Zone z : zones()) {
            r = running(z.id());
            if (r != null) return r;
        }
        return null;
    }

    // ------------------------------------------------------------------ placeholders

    /** {@code %genevents_koth_<key>%}. */
    public String placeholder(UUID player, String key) {
        EventService.Running r = view(player);
        String noTime = gui().str("koth-display.empty.time", "--:--");
        String noName = gui().str("koth-display.empty.top", "---");
        switch (key) {
            case "near":
                return String.valueOf(player != null && near.containsKey(player));
            case "active":
                return String.valueOf(r != null);
            case "zone":
                return r == null ? "" : Text.legacy(r.zone().name());
            case "holder": {
                Player h = r == null || r.holder() == null ? null : Bukkit.getPlayer(r.holder());
                return h == null ? Text.legacy(gui().str("koth-display.empty.holder", "&7Không có ai")) : h.getName();
            }
            case "time_left":
                return r == null ? noTime : EventService.clock((int) Math.max(0, (r.endsAt() - System.currentTimeMillis()) / 1000));
            case "my_time":
                return r == null || player == null ? noTime : EventService.clock(r.held(player));
            case "my_rank": {
                if (r == null || player == null) return "-";
                int i = r.top().indexOf(player);
                return i < 0 ? "-" : String.valueOf(i + 1);
            }
            case "next":
                return nextClock();
            case "next_in": {
                long ms = plugin.events().untilNextOf(Zones.Type.KOTH);
                return ms < 0 ? Text.legacy(gui().str("koth-display.empty.next", "Chưa lên lịch")) : WeekClock.duration(ms);
            }
            default:
                break;
        }
        if (key.startsWith("top_")) {
            String[] parts = key.split("_");
            if (parts.length != 3) return null;
            int n;
            try {
                n = Integer.parseInt(parts[1]);
            } catch (NumberFormatException ex) {
                return null;
            }
            List<UUID> top = r == null ? List.of() : r.top();
            UUID who = n >= 1 && n <= top.size() ? top.get(n - 1) : null;
            return switch (parts[2]) {
                case "name" -> who == null ? noName : name(who);
                case "time" -> who == null ? noTime : EventService.clock(r.held(who));
                default -> null;
            };
        }
        return null;
    }

    private static String name(UUID player) {
        String n = Bukkit.getOfflinePlayer(player).getName();
        return n == null ? "?" : n;
    }

    /** Clock time of the next KOTH start ("19:00"), or the "not scheduled" text. */
    private String nextClock() {
        long ms = plugin.events().untilNextOf(Zones.Type.KOTH);
        if (ms < 0) return Text.legacy(gui().str("koth-display.empty.next", "Chưa lên lịch"));
        ZonedDateTime at = Instant.ofEpochMilli(System.currentTimeMillis() + ms).atZone(plugin.events().zoneId());
        return String.format("%02d:%02d", at.getHour(), at.getMinute());
    }

    // ------------------------------------------------------------------ every second

    private void second() {
        holograms();
        glow();
        reminders();
    }

    private void glow() {
        if (!cfg().bool("koth-display.holder-glow", true)) return;
        Set<UUID> should = new HashSet<>();
        for (Zones.Zone z : zones()) {
            EventService.Running r = running(z.id());
            if (r != null && r.holder() != null) should.add(r.holder());
        }
        for (UUID u : should) {
            Player p = Bukkit.getPlayer(u);
            if (p != null && !p.isGlowing()) p.setGlowing(true);
            glowing.add(u);
        }
        for (UUID u : List.copyOf(glowing)) {
            if (should.contains(u)) continue;
            glowing.remove(u);
            Player p = Bukkit.getPlayer(u);
            if (p != null) p.setGlowing(false);
        }
    }

    /** "KOTH starts in ..." from 30 minutes before every 5 minutes, then 60 and 10 seconds before. */
    private void reminders() {
        if (!cfg().bool("koth-display.reminder.enabled", true)) return;
        long from = cfg().longValue("koth-display.reminder.start-before-seconds", 1800);
        long every = Math.max(1, cfg().longValue("koth-display.reminder.interval-seconds", 300));
        List<String> extra = cfg().list("koth-display.reminder.also-at-seconds");
        for (Zones.Zone z : zones()) {
            if (running(z.id()) != null) continue;
            long ms = plugin.events().untilNextZone(z.id());
            if (ms <= 0) continue;
            long secs = (ms + 999) / 1000;
            boolean hit = (secs <= from && secs % every == 0) || extra.contains(String.valueOf(secs));
            if (!hit) continue;
            long startMinute = (System.currentTimeMillis() + ms) / 60_000L;
            if (!reminded.add(z.id() + ":" + startMinute + ":" + secs)) continue;
            plugin.messages().broadcast("koth-reminder", "name", z.name(), "time", WeekClock.duration(secs * 1000));
        }
        if (reminded.size() > 500) reminded.clear();
    }

    // ------------------------------------------------------------------ holograms

    private Location holoAt(Zones.Zone z, String kind) {
        String path = z.id() + "." + kind;
        World w = Bukkit.getWorld(z.world());
        if (w == null) return null;
        if (holoData.isSet(path + ".x")) {
            return new Location(w, holoData.getDouble(path + ".x"), holoData.getDouble(path + ".y"),
                    holoData.getDouble(path + ".z"));
        }
        Location c = z.center();
        if (c == null) return null;
        c.setY(z.maxY() + 1 + cfg().num("koth-display.hologram.offset-y", 2.0)
                + (kind.equals("info") ? cfg().num("koth-display.hologram.info-above", 3.0) : 0));
        return c;
    }

    /** /ge holo: moves a hologram to a place ({@code null} = back to the default over the zone). */
    public void move(Zones.Zone z, String kind, Location to) {
        String path = z.id() + "." + kind;
        if (to == null) {
            holoData.set(path, null);
        } else {
            holoData.set(path + ".x", to.getX());
            holoData.set(path + ".y", to.getY());
            holoData.set(path + ".z", to.getZ());
        }
        try {
            holoData.save(holoFile);
        } catch (IOException ex) {
            plugin.getLogger().warning("Cannot save koth-holograms.yml: " + ex.getMessage());
        }
        TextDisplay[] h = holos.remove(z.id());
        if (h != null) for (TextDisplay d : h) if (d != null) d.remove();
        holograms();
    }

    private void holograms() {
        Set<String> ids = new HashSet<>();
        for (Zones.Zone z : zones()) {
            ids.add(z.id());
            EventService.Running r = running(z.id());
            TextDisplay[] h = holos.computeIfAbsent(z.id(), k -> new TextDisplay[2]);
            boolean showRanking = r != null || gui().bool("koth-display.hologram.ranking-when-idle", true);
            h[0] = update(h[0], holoAt(z, "ranking"), showRanking ? rankingText(r) : null);
            h[1] = update(h[1], holoAt(z, "info"), r == null ? infoText(z) : null);
        }
        for (String id : List.copyOf(holos.keySet())) {
            if (ids.contains(id)) continue;
            for (TextDisplay d : holos.remove(id)) if (d != null) d.remove();
        }
    }

    /** Spawns / moves / fills one hologram; {@code text == null} hides it. Only in loaded chunks. */
    private TextDisplay update(TextDisplay d, Location at, String text) {
        if (text == null || at == null) {
            if (d != null) d.remove();
            return null;
        }
        if (!at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) {
            if (d != null) d.remove();
            return null;
        }
        if (d == null || !d.isValid()) {
            d = at.getWorld().spawn(at, TextDisplay.class, e -> {
                e.setPersistent(false);
                e.setBillboard(Display.Billboard.CENTER);
                e.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
                e.setShadowed(true);
            });
        }
        d.text(Text.color(text));
        return d;
    }

    private String rankingText(EventService.Running r) {
        List<UUID> top = r == null ? List.of() : r.top();
        List<String> out = new ArrayList<>();
        for (String line : gui().list("koth-display.hologram.ranking")) out.add(fillTop(line, top, r));
        return String.join("\n", out);
    }

    /** %top_<n>_name% / %top_<n>_time%; a row without a player uses koth-display.hologram.empty-rows.<n>. */
    private String fillTop(String line, List<UUID> top, EventService.Running r) {
        for (int n = 1; n <= 5; n++) {
            if (!line.contains("%top_" + n + "_")) continue;
            if (n > top.size()) return gui().str("koth-display.hologram.empty-rows." + n, "&7#" + n + " &f--- &7- &b--:--");
            UUID who = top.get(n - 1);
            return line.replace("%top_" + n + "_name%", name(who))
                    .replace("%top_" + n + "_time%", EventService.clock(r.held(who)));
        }
        return line;
    }

    private String infoText(Zones.Zone z) {
        long ms = plugin.events().untilNextZone(z.id());
        String next;
        String in;
        if (ms < 0) {
            next = gui().str("koth-display.empty.next", "Chưa lên lịch");
            in = "-";
        } else {
            ZonedDateTime at = Instant.ofEpochMilli(System.currentTimeMillis() + ms).atZone(plugin.events().zoneId());
            next = String.format("%02d:%02d", at.getHour(), at.getMinute());
            in = WeekClock.duration(ms);
        }
        return String.join("\n", Text.fill(gui().list("koth-display.hologram.info"), "name", z.name(),
                "next", next, "next_in", in));
    }

    // ------------------------------------------------------------------ hooks of EventService

    /** A KOTH started: title for everyone online. */
    public void started(EventService.Running r) {
        if (!cfg().bool("koth-display.start-title.enabled", true)) return;
        Title t = Title.title(Text.color(plugin.messages().text("koth-title", "name", r.zone().name())),
                Text.color(plugin.messages().text("koth-subtitle", "name", r.zone().name())),
                Title.Times.times(Duration.ofMillis(cfg().integer("koth-display.start-title.fade-in-ticks", 10) * 50L),
                        Duration.ofMillis(cfg().integer("koth-display.start-title.stay-ticks", 120) * 50L),
                        Duration.ofMillis(cfg().integer("koth-display.start-title.fade-out-ticks", 10) * 50L)));
        for (Player p : Bukkit.getOnlinePlayers()) p.showTitle(t);
    }

    /** Someone took the KOTH: message + sound to the players around it. */
    public void holderChanged(EventService.Running r, Player holder) {
        double radius = cfg().num("koth-display.announce-radius", 30);
        String sound = cfg().str("koth-display.capture-sound.sound", "entity.ender_dragon.growl");
        float vol = (float) cfg().num("koth-display.capture-sound.volume", 1.0);
        float pitch = (float) cfg().num("koth-display.capture-sound.pitch", 1.0);
        World w = Bukkit.getWorld(r.zone().world());
        if (w == null) return;
        for (Player p : w.getPlayers()) {
            if (distance(r.zone(), p.getLocation()) > radius) continue;
            plugin.messages().send(p, "event-capturing-player", "name", r.zone().name(), "player", holder.getName());
            if (!sound.isBlank()) p.playSound(p.getLocation(), sound.toLowerCase(Locale.ROOT), SoundCategory.MASTER, vol, pitch);
        }
    }

    /** A KOTH ended: koth-display.end-sound for everyone online. */
    public void endSound() {
        String sound = cfg().str("koth-display.end-sound.sound", "ui.toast.challenge_complete");
        if (sound.isBlank()) return;
        float vol = (float) cfg().num("koth-display.end-sound.volume", 1.0);
        float pitch = (float) cfg().num("koth-display.end-sound.pitch", 1.0);
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.playSound(p.getLocation(), sound.toLowerCase(Locale.ROOT), SoundCategory.MASTER, vol, pitch);
        }
    }

    /** A KOTH ended: nobody glows for it any more. */
    public void ended() {
        glow();
    }

    /** Plugin off / reload: holograms and glowing go. */
    public void clear() {
        for (TextDisplay[] h : holos.values()) for (TextDisplay d : h) if (d != null) d.remove();
        holos.clear();
        for (UUID u : glowing) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) p.setGlowing(false);
        }
        glowing.clear();
    }

    public void reload() {
        holoData = YamlConfiguration.loadConfiguration(holoFile);
        clear();
    }
}
