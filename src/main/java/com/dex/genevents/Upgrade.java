package com.dex.genevents;

import com.dex.genevents.zone.Zones;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Jar-only updates of the server's files (owner 25/11/2026: "load jar là xong, khỏi sửa tay file").
 * <ul>
 * <li>config / gui / messages / schedules.yml still identical to a default an older jar wrote (never edited by hand,
 * listed by hash in {@code old-defaults.txt}) are replaced by the jar's new file; the old one is kept in
 * {@code backup/}. A file edited by hand is never touched (old-text still updates its untouched lines).</li>
 * <li>zones.yml (built in game, so never replaced): one-time changes of the 4 Cứ Điểm (upper-case bold names,
 * Bloodpeak / Ironwall 4% to 5%, Goldrush x2 to x1.15), only where the server still has the old value.</li>
 * </ul>
 */
final class Upgrade {

    static final List<String> FILES = List.of("config.yml", "gui.yml", "messages.yml", "schedules.yml");

    private Upgrade() {
    }

    /** Before the files are read. */
    static void files(GenEventsPlugin plugin) {
        Set<String> old = new HashSet<>();
        try (InputStream in = plugin.getResource("old-defaults.txt")) {
            if (in == null) return;
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#")) old.add(line);
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("old-defaults.txt: " + ex.getMessage());
            return;
        }
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        for (String name : FILES) {
            File f = new File(plugin.getDataFolder(), name);
            if (!f.exists()) continue;
            try (InputStream in = plugin.getResource(name)) {
                if (in == null) continue;
                String now = hash(Files.readString(f.toPath(), StandardCharsets.UTF_8));
                String jar = hash(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                if (now.equals(jar) || !old.contains(name + " " + now)) continue;
                File dir = new File(plugin.getDataFolder(), "backup");
                dir.mkdirs();
                File bak = new File(dir, name.replace(".yml", "") + "-" + stamp + ".yml");
                Files.copy(f.toPath(), bak.toPath(), StandardCopyOption.REPLACE_EXISTING);
                plugin.saveResource(name, true);
                plugin.getLogger().info(name + " was an old default: replaced by the new one (old copy: backup/"
                        + bak.getName() + ")");
            } catch (IOException ex) {
                plugin.getLogger().warning("Could not update " + name + ": " + ex.getMessage());
            }
        }
    }

    /** Text without \r and trailing spaces / blank lines, SHA-256 hex (the same as tools/old_defaults.py). */
    static String hash(String text) {
        StringBuilder sb = new StringBuilder();
        for (String line : text.replace("\r", "").split("\n", -1)) sb.append(line.stripTrailing()).append('\n');
        String norm = sb.toString().replaceAll("\n+$", "");
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(norm.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : d) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static final String ZONES_KEY = "upgrade:zones-outposts-2611";
    private static final Map<String, String> NAMES = Map.of(
            "&#FF4D4DBloodpeak", "&#FF4D4D&lBLOODPEAK",
            "&#8FB8D9Ironwall", "&#8FB8D9&lIRONWALL",
            "&#FFD24CGoldrush", "&#FFD24C&lGOLDRUSH",
            "&#7CFC9ALifespring", "&#7CFC9A&lLIFESPRING");

    /** Once (kv flag): zones.yml still holding the old names / buff values of the Cứ Điểm. After zones.load(). */
    static void zones(GenEventsPlugin plugin) {
        if ("1".equals(plugin.points().kv(ZONES_KEY))) return;
        for (Zones.Zone z : List.copyOf(plugin.zones().all())) {
            if (z.type() != Zones.Type.OUTPOST) continue;
            Zones.Zone n = z;
            String name = NAMES.get(z.name());
            if (name != null) n = n.withName(name);
            if ((z.buff() == Zones.Buff.DAMAGE_DEALT || z.buff() == Zones.Buff.DAMAGE_TAKEN) && z.buffValue() == 4.0) {
                n = n.withBuff(z.buff(), 5.0);
            } else if (z.buff() == Zones.Buff.GEN_MONEY && z.buffValue() == 2.0) {
                n = n.withBuff(z.buff(), 1.15);
            }
            if (!n.equals(z)) {
                plugin.zones().put(n);
                plugin.getLogger().info("zones.yml: Cứ Điểm " + z.id() + " updated (name " + n.name() + ", buff "
                        + n.buffValue() + ")");
            }
        }
        plugin.points().kv(ZONES_KEY, "1");
    }
}
