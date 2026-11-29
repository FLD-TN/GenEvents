package com.dex.genevents.event;

import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.PapiHook;
import com.dex.genevents.zone.Zones;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * The big text in the Phòng kho báu lobby (owner 26/11/2026, Pika "Treasure Zone ... Closes in 14m 47s"): spawned by
 * the plugin because its last line counts down ("Đóng sau" while the rooms are open, "Mở sau" while closed).
 * Where and how: config.yml {@code treasure.lobby-hologram}; text: gui.yml {@code treasure-lobby}. Not saved in the
 * world (spawned again when missing).
 */
public final class TreasureLobby {

    private final GenEventsPlugin plugin;
    private TextDisplay display;
    private String shown;

    public TreasureLobby(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    /** Every second. */
    public void tick() {
        var c = plugin.cfg();
        if (!c.bool("treasure.lobby-hologram.enabled", true)) {
            remove();
            return;
        }
        World w = Bukkit.getWorld(c.str("treasure.lobby-hologram.world", "Treasure"));
        if (w == null) {
            remove();
            return;
        }
        Location at = new Location(w, c.num("treasure.lobby-hologram.x", 6.5), c.num("treasure.lobby-hologram.y", 68.17),
                c.num("treasure.lobby-hologram.z", -0.5), (float) c.num("treasure.lobby-hologram.yaw", 91.2f), 0);
        if (!w.isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) return;
        if (display == null || !display.isValid()) {
            float scale = (float) c.num("treasure.lobby-hologram.scale", 2.0);
            display = w.spawn(at, TextDisplay.class, d -> {
                d.setPersistent(false);
                d.setBillboard(Display.Billboard.FIXED);
                d.setShadowed(true);
                d.setDefaultBackground(false);
                d.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
                d.setLineWidth(1000);
                d.setViewRange((float) c.num("treasure.lobby-hologram.view-range", 1.6));
                d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(scale, scale, scale),
                        new Quaternionf()));
            });
            shown = null;
        }
        String text = String.join("\n", lines());
        if (!text.equals(shown)) {
            display.text(Text.color(text));
            shown = text;
        }
    }

    private List<String> lines() {
        var r = plugin.events().runningTreasure();
        long ms = r != null ? Math.max(0, r.endsAt() - System.currentTimeMillis()) : plugin.events().untilNextOf(Zones.Type.TREASURE);
        String time = ms < 0 ? "-" : clock(ms);
        String state = r != null
                ? plugin.gui().str("treasure-lobby.open", "&fĐóng sau: &#D6564D%time%")
                : plugin.gui().str("treasure-lobby.closed", "&fMở sau: &e%time%");
        List<String> out = new ArrayList<>();
        for (String line : plugin.gui().list("treasure-lobby.lines")) {
            out.add(Text.fill(line, "seconds", plugin.cfg().integer("treasure.reward-seconds", 30), "state",
                    Text.fill(state, "time", time), "value", shortMoney(gemValue())));
        }
        return out;
    }

    /** Lobby countdown with seconds (owner 26/11/2026): "2h05m", "14m47s", "45s". */
    static String clock(long ms) {
        long secs = (ms + 999) / 1000;
        long h = secs / 3600, m = (secs % 3600) / 60, sec = secs % 60;
        if (h > 0) return h + "h" + String.format("%02d", m) + "m";
        if (m > 0) return m + "m" + String.format("%02d", sec) + "s";
        return sec + "s";
    }

    /** The Treasure Gem's sell value this week (GenCore special-drops.treasure). */
    private double gemValue() {
        try {
            return com.dex.gencore.api.GenMenuApi.specialDropValue(plugin.cfg().str("treasure.gem", "treasure"));
        } catch (Throwable older) {
            return 10_000_000;
        }
    }

    /** $10M, $100M, $1B */
    public static String shortMoney(double v) {
        String[] u = {"", "K", "M", "B", "T"};
        int i = 0;
        while (v >= 1000 && i < u.length - 1) {
            v /= 1000;
            i++;
        }
        String n = v == Math.floor(v) ? String.valueOf((long) v) : String.format(java.util.Locale.ROOT, "%.1f", v).replace('.', ',');
        return n + u[i];
    }

    public void remove() {
        if (display != null && display.isValid()) display.remove();
        display = null;
        shown = null;
    }
}
