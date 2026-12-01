package com.dex.genevents;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.util.Text;
import com.dex.genevents.zone.Zones;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * {@code /ge}: zones (pos1, pos2, zone create / delete / list / name / buff), events (start, stop), points
 * (add to a player's clan or to a clan by key - MythicMobs boss deaths, GenLevel level-ups), payouts, reload.
 */
public final class GeCommand implements TabExecutor {

    private static final List<String> SUBS = List.of("pos1", "pos2", "zone", "holo", "start", "stop", "points", "payout",
            "mapgen", "reload", "wipe");

    private final GenEventsPlugin plugin;
    private final Map<UUID, Location[]> selection = new HashMap<>();

    public GeCommand(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    private void say(CommandSender s, String t) {
        s.sendMessage(Text.color(t));
    }

    @Override
    public boolean onCommand(CommandSender s, Command command, String label, String[] a) {
        if (!s.hasPermission("genevents.admin")) {
            say(s, "&#FF6B6B✘ Bạn không có quyền");
            return true;
        }
        String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "pos1", "pos2" -> {
                if (!(s instanceof Player p)) return true;
                Location[] sel = selection.computeIfAbsent(p.getUniqueId(), k -> new Location[2]);
                sel[sub.equals("pos1") ? 0 : 1] = p.getLocation().getBlock().getLocation();
                say(s, "&#7CFC9A✔ Đã đặt " + sub + " &f" + p.getLocation().getBlockX() + " "
                        + p.getLocation().getBlockY() + " " + p.getLocation().getBlockZ());
            }
            case "zone" -> zone(s, a);
            case "mapgen" -> mapgen(s, a);
            case "holo" -> holo(s, a);
            case "start" -> {
                if (a.length > 1 && outpostArg(a[1])) {
                    int minutes = a.length > 2 ? parse(a[2], 0) : plugin.events().outpostWindowMinutes();
                    if (minutes <= 0) minutes = plugin.events().outpostWindowMinutes();
                    if (plugin.events().outpostWindowLeft() > 0) {
                        say(s, "&#FF6B6B✘ Khung giờ Cứ Điểm đang mở rồi (/ge stop outpost để đóng)");
                        return true;
                    }
                    plugin.events().startOutpostWindow(minutes);
                    say(s, "&#7CFC9A✔ Đã mở khung giờ cả 4 Cứ Điểm trong " + minutes + " phút");
                    return true;
                }
                Zones.Zone z = a.length > 1 ? plugin.zones().get(a[1]) : null;
                if (z == null) {
                    say(s, "&#FF6B6B✘ /ge start <zone> [phút]");
                    return true;
                }
                int minutes = a.length > 2 ? parse(a[2], 15) : plugin.cfg().integer("default-minutes", 15);
                say(s, plugin.events().start(z, minutes) ? "&#7CFC9A✔ Đã bắt đầu " + z.name()
                        : "&#FF6B6B✘ Đang chạy rồi (hoặc là outpost)");
            }
            case "stop" -> {
                if (a.length < 2) {
                    say(s, "&#FF6B6B✘ /ge stop <zone>");
                    return true;
                }
                if (outpostArg(a[1])) {
                    say(s, plugin.events().stopOutpostWindow() ? "&#7CFC9A✔ Đã đóng khung giờ cả 4 Cứ Điểm (chốt kết quả như hết giờ)"
                            : "&#FF6B6B✘ Khung giờ Cứ Điểm đang không mở");
                    return true;
                }
                plugin.events().stop(a[1], null);
                say(s, "&#7CFC9A✔ Đã dừng " + a[1]);
            }
            case "points" -> points(s, a);
            case "payout" -> {
                if (a.length > 1 && a[1].equalsIgnoreCase("test")) {
                    int p = a.length > 2 ? parse(a[2], 0) : plugin.payouts().period(GenMenuApi.week());
                    plugin.payouts().test(p);
                    return true;
                }
                int period = a.length > 1 ? parse(a[1], 0) : plugin.payouts().period(GenMenuApi.week());
                boolean force = a.length > 2 && a[2].equalsIgnoreCase("force");
                say(s, plugin.payouts().pay(period, force) ? "&#7CFC9A✔ Đã trả thưởng đợt " + period
                        : "&#FF6B6B✘ Đợt " + period + " đã trả rồi (trả lại: /ge payout " + period + " force)");
            }
            case "reload" -> {
                plugin.reload();
                say(s, "&#7CFC9A✔ Đã nạp lại GenEvents");
            }
            case "wipe" -> {
                if (a.length < 2 || !a[1].equalsIgnoreCase("confirm")) {
                    say(s, "&#FFD166(!) Xoá toàn bộ điểm và chủ outpost (mùa mới): /ge wipe confirm");
                } else {
                    plugin.points().wipe();
                    plugin.events().resetOutposts();
                    plugin.syncRenown();
                    say(s, "&#7CFC9A✔ Đã xoá điểm mùa");
                }
            }
            default -> help(s);
        }
        return true;
    }

    private void help(CommandSender s) {
        say(s, "&#FFD166GenEvents");
        say(s, "&e/ge pos1 &7| &epos2 &7- chọn 2 góc vùng (đứng tại chỗ)");
        say(s, "&e/ge zone create <id> <KOTH|STRONGHOLD|OUTPOST|WARZONE|TREASURE> &7- tạo vùng từ pos1/pos2");
        say(s, "&e/ge zone name <id> <tên có màu> &7| &ebuff <id> <DAMAGE_DEALT|DAMAGE_TAKEN|GEN_MONEY|GAPPLE> <giá trị>");
        say(s, "&e/ge zone region <vùng> <region|none> &7- vùng theo region WorldGuard (thay pos1/pos2)");
        say(s, "&e/ge zone area <outpost> <region|none> &7- khu outpost (scoreboard, đẩy người không có bang)");
        say(s, "&e/ge zone delete <id> &7| &elist");
        say(s, "&e/ge holo <ranking|info> <movehere|reset> <vùng KOTH> &7- dời holo bảng xếp hạng / trận kế tiếp");
        say(s, "&e/ge holo outpost <movehere|reset> <outpost> &7- dời holo của outpost");
        say(s, "&e/ge start <zone> [phút] &7| &estop <zone>");
        say(s, "&e/ge start outpost [phút] &7| &estop outpost &7- mở / đóng khung giờ cả 4 Cứ Điểm");
        say(s, "&e/ge mapgen add <loại máy> [giây] [số món] [tối đa] &7- máy rơi đồ trên map tại block đang nhìn");
        say(s, "&e/ge mapgen list &7| &eremove <id> &7| &etp <id>");
        say(s, "&e/ge points <người> <số> [lý do] &7- cộng điểm cho bang của người đó (boss, level...)");
        say(s, "&e/ge points clan <mã bang> <số> [lý do]");
        say(s, "&e/ge payout [đợt] &7| &epayout test [đợt] &7(thử, không trao) &7| &ereload &7| &ewipe confirm");
    }

    /** /ge holo <ranking|info> <movehere|reset> <zone>: the KOTH holograms. */
    private void holo(CommandSender s, String[] a) {
        if (a.length < 4) {
            say(s, "&#FF6B6B✘ /ge holo <ranking|info> <movehere|reset> <vùng KOTH>");
            return;
        }
        String kind = a[1].toLowerCase(Locale.ROOT);
        Zones.Zone z = plugin.zones().get(a[3]);
        if (kind.equals("outpost")) {
            if (z == null || z.type() != Zones.Type.OUTPOST) {
                say(s, "&#FF6B6B✘ /ge holo outpost <movehere|reset> <outpost>");
                return;
            }
            if (a[2].equalsIgnoreCase("reset")) {
                plugin.outposts().move(z, null);
                say(s, "&#7CFC9A✔ Holo về chỗ mặc định trên bệ");
            } else if (s instanceof Player p) {
                plugin.outposts().move(z, p.getLocation().add(0, 1.5, 0));
                say(s, "&#7CFC9A✔ Đã dời holo tới chỗ bạn đứng");
            } else {
                say(s, "&#FF6B6B✘ movehere chỉ dùng trong game");
            }
            return;
        }
        if (!kind.equals("ranking") && !kind.equals("info") || z == null || z.type() != Zones.Type.KOTH) {
            say(s, "&#FF6B6B✘ /ge holo <ranking|info> <movehere|reset> <vùng KOTH>");
            return;
        }
        if (a[2].equalsIgnoreCase("reset")) {
            plugin.kothDisplay().move(z, kind, null);
            say(s, "&#7CFC9A✔ Holo về chỗ mặc định trên vùng");
            return;
        }
        if (!(s instanceof Player p)) {
            say(s, "&#FF6B6B✘ movehere chỉ dùng trong game");
            return;
        }
        plugin.kothDisplay().move(z, kind, p.getLocation().add(0, 1.5, 0));
        say(s, "&#7CFC9A✔ Đã dời holo tới chỗ bạn đứng");
    }

    private void zone(CommandSender s, String[] a) {
        String act = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
        switch (act) {
            case "create" -> {
                if (!(s instanceof Player p) || a.length < 4) {
                    say(s, "&#FF6B6B✘ /ge zone create <id> <loại> (trong game, sau pos1/pos2)");
                    return;
                }
                Location[] sel = selection.get(p.getUniqueId());
                if (sel == null || sel[0] == null || sel[1] == null || sel[0].getWorld() != sel[1].getWorld()) {
                    say(s, "&#FF6B6B✘ Chưa chọn đủ pos1 / pos2 cùng world");
                    return;
                }
                Zones.Type type;
                try {
                    type = Zones.Type.valueOf(a[3].toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    say(s, "&#FF6B6B✘ Loại: KOTH, STRONGHOLD, OUTPOST, WARZONE, TREASURE");
                    return;
                }
                plugin.zones().create(a[2], type, sel[0], sel[1]);
                say(s, "&#7CFC9A✔ Đã tạo vùng &f" + a[2] + " &7(" + type + ")");
            }
            case "delete" -> say(s, a.length > 2 && plugin.zones().remove(a[2]) ? "&#7CFC9A✔ Đã xoá"
                    : "&#FF6B6B✘ Không có vùng đó");
            case "name" -> {
                Zones.Zone z = a.length > 3 ? plugin.zones().get(a[2]) : null;
                if (z == null) {
                    say(s, "&#FF6B6B✘ /ge zone name <id> <tên>");
                    return;
                }
                String name = String.join(" ", java.util.Arrays.copyOfRange(a, 3, a.length));
                plugin.zones().put(z.withName(name));
                say(s, "&#7CFC9A✔ Đã đổi tên");
            }
            case "buff" -> {
                Zones.Zone z = a.length > 4 ? plugin.zones().get(a[2]) : null;
                if (z == null) {
                    say(s, "&#FF6B6B✘ /ge zone buff <id> <loại> <giá trị>");
                    return;
                }
                try {
                    Zones.Buff b = Zones.Buff.valueOf(a[3].toUpperCase(Locale.ROOT));
                    plugin.zones().put(z.withBuff(b, Double.parseDouble(a[4])));
                    say(s, "&#7CFC9A✔ Đã đặt buff");
                } catch (IllegalArgumentException ex) {
                    say(s, "&#FF6B6B✘ Buff: DAMAGE_DEALT, DAMAGE_TAKEN, GEN_MONEY, GAPPLE + số");
                }
            }
            case "region", "area" -> {
                Zones.Zone z = a.length > 3 ? plugin.zones().get(a[2]) : null;
                // region: every zone type (treasure rooms, KOTH...); area: outposts only
                if (z == null || (act.equals("area") && z.type() != Zones.Type.OUTPOST)) {
                    say(s, "&#FF6B6B✘ /ge zone " + act + (act.equals("area") ? " <outpost>" : " <vùng>") + " <region WorldGuard|none>");
                    return;
                }
                String r = a[3].equalsIgnoreCase("none") ? "" : a[3];
                if (!r.isEmpty() && !plugin.worldGuard()) {
                    say(s, "&#FF6B6B✘ WorldGuard chưa bật");
                    return;
                }
                if (!r.isEmpty() && !com.dex.genevents.zone.WorldGuardRegions.exists(z.world(), r)) {
                    say(s, "&#FF6B6B✘ Không có region " + r + " trong world " + z.world());
                    return;
                }
                plugin.zones().put(act.equals("region") ? z.withRegion(r) : z.withArea(r));
                say(s, "&#7CFC9A✔ " + (act.equals("region") ? (z.type() == Zones.Type.OUTPOST ? "Bệ chiếm" : "Vùng") : "Khu outpost") + " của " + z.id() + ": &f"
                        + (r.isEmpty() ? (act.equals("region") ? "vùng pos1/pos2" : "bằng bệ chiếm") : r));
            }
            default -> {
                for (Zones.Zone z : plugin.zones().all()) {
                    say(s, "&7- &f" + z.id() + " &7" + z.type() + " " + z.name() + " &7(" + z.world() + " "
                            + z.minX() + "," + z.minY() + "," + z.minZ() + " > " + z.maxX() + "," + z.maxY() + ","
                            + z.maxZ() + ")" + (z.type() == Zones.Type.OUTPOST ? " " + z.buff() + " " + z.buffValue()
                            + (z.region().isEmpty() ? "" : " region=" + z.region()) + (z.area().isEmpty() ? "" : " area=" + z.area()) : ""));
                }
            }
        }
    }

    /**
     * {@code /ge mapgen}: generators on the map that belong to nobody (MapGens, saved in mapgens.yml). add: drops on top
     * of the block looked at (within 6 blocks), else at the feet.
     */
    private void mapgen(CommandSender s, String[] a) {
        String act = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
        switch (act) {
            case "add" -> {
                if (!(s instanceof Player p)) {
                    say(s, "&#FF6B6B✘ Chỉ dùng trong game");
                    return;
                }
                if (a.length < 3) {
                    say(s, "&#FF6B6B✘ /ge mapgen add <loại máy> [giây] [số món] [tối đa]");
                    return;
                }
                String gen = a[2].toLowerCase(Locale.ROOT);
                if (!com.dex.gencore.api.GenMenuApi.generators().contains(gen)) {
                    say(s, "&#FF6B6B✘ Không có loại máy &f" + a[2] + "&#FF6B6B. Bấm Tab để xem danh sách");
                    return;
                }
                int interval = a.length > 3 ? parse(a[3], 8) : 8;
                int amount = a.length > 4 ? parse(a[4], 4) : 4;
                int max = a.length > 5 ? parse(a[5], 64) : 64;
                org.bukkit.block.Block target = p.getTargetBlockExact(6);
                Location at = target != null
                        ? target.getLocation().add(0.5, 1.1, 0.5)
                        : p.getLocation().getBlock().getLocation().add(0.5, 0.1, 0.5);
                var g = plugin.mapGens().add(at, gen, interval, amount, max);
                say(s, "&#7CFC9A✔ Đã thêm máy &f" + g.id() + " &7(" + gen + ", " + g.interval() + " giây x" + g.amount()
                        + ", tối đa " + g.maxItems() + " món) &7tại &f" + at.getBlockX() + " " + at.getBlockY() + " " + at.getBlockZ());
            }
            case "remove", "delete" -> {
                if (a.length < 3) {
                    say(s, "&#FF6B6B✘ /ge mapgen remove <id>");
                    return;
                }
                say(s, plugin.mapGens().remove(a[2]) ? "&#7CFC9A✔ Đã xoá máy &f" + a[2]
                        : "&#FF6B6B✘ Không có máy &f" + a[2] + " &#FF6B6B(máy viết trong config.yml thì xoá trong config.yml)");
            }
            case "tp" -> {
                if (!(s instanceof Player p) || a.length < 3) {
                    say(s, "&#FF6B6B✘ /ge mapgen tp <id>");
                    return;
                }
                for (var g : plugin.mapGens().all()) {
                    if (!g.id().equals(a[2])) continue;
                    org.bukkit.World w = org.bukkit.Bukkit.getWorld(g.world());
                    if (w == null) {
                        say(s, "&#FF6B6B✘ World &f" + g.world() + " &#FF6B6Bchưa được load");
                        return;
                    }
                    p.teleport(new Location(w, g.x(), g.y() + 0.5, g.z(), p.getLocation().getYaw(), p.getLocation().getPitch()));
                    return;
                }
                say(s, "&#FF6B6B✘ Không có máy &f" + a[2]);
            }
            default -> {
                var all = plugin.mapGens().all();
                if (all.isEmpty()) {
                    say(s, "&7Chưa có máy nào trên map. /ge mapgen add <loại máy>");
                    return;
                }
                say(s, "&#FFD166Máy trên map (" + all.size() + "):");
                for (var g : all) {
                    say(s, "&7- &f" + g.id() + " &7" + g.generator() + " | " + g.interval() + " giây x" + g.amount()
                            + " | tối đa " + g.maxItems() + " | " + g.world() + " " + (int) Math.floor(g.x()) + " "
                            + (int) Math.floor(g.y()) + " " + (int) Math.floor(g.z()) + (g.fromCommand() ? "" : " &8(config.yml)"));
                }
            }
        }
    }

    private void points(CommandSender s, String[] a) {
        if (a.length >= 4 && a[1].equalsIgnoreCase("clan")) {
            var clan = Bukkit.getServicesManager().load(com.dex.genclans.api.ClanService.class).clanByKey(a[2]);
            if (clan.isEmpty()) {
                say(s, "&#FF6B6B✘ Không có clan đó");
                return;
            }
            long total = plugin.addPoints(clan.get().uuid(), parse(a[3], 0), a.length > 4 ? a[4] : "admin");
            say(s, "&#7CFC9A✔ Điểm của clan giờ là &f" + total);
            return;
        }
        if (a.length < 3) {
            say(s, "&#FF6B6B✘ /ge points <người> <số> [lý do]");
            return;
        }
        var op = Bukkit.getOfflinePlayerIfCached(a[1]);
        UUID clan = op == null ? null : plugin.clanOf(op.getUniqueId());
        if (clan == null) {
            say(s, "&#FF6B6B✘ Người chơi không có clan");
            return;
        }
        long total = plugin.addPoints(clan, parse(a[2], 0), a.length > 3 ? String.join(" ", java.util.Arrays.copyOfRange(a, 3, a.length)) : "command",
                op.getUniqueId());
        say(s, "&#7CFC9A✔ Điểm của clan giờ là &f" + total);
    }

    private static int parse(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command command, String alias, String[] a) {
        if (!s.hasPermission("genevents.admin")) return List.of();
        List<String> out = new ArrayList<>();
        if (a.length == 1) out.addAll(SUBS);
        else if (a.length == 2 && a[0].equalsIgnoreCase("zone")) out.addAll(List.of("create", "delete", "list", "name", "buff", "region", "area"));
        else if (a.length == 2 && a[0].equalsIgnoreCase("mapgen")) out.addAll(List.of("add", "list", "remove", "tp"));
        else if (a.length == 3 && a[0].equalsIgnoreCase("mapgen") && a[1].equalsIgnoreCase("add")) {
            out.addAll(com.dex.gencore.api.GenMenuApi.generators());
        } else if (a.length == 3 && a[0].equalsIgnoreCase("mapgen")
                && (a[1].equalsIgnoreCase("remove") || a[1].equalsIgnoreCase("tp"))) {
            for (var g : plugin.mapGens().all()) out.add(g.id());
        }
        else if (a.length == 2 && a[0].equalsIgnoreCase("holo")) out.addAll(List.of("ranking", "info", "outpost"));
        else if (a.length == 3 && a[0].equalsIgnoreCase("holo")) out.addAll(List.of("movehere", "reset"));
        else if (a.length == 4 && a[0].equalsIgnoreCase("holo")) {
            for (Zones.Zone z : plugin.zones().all()) out.add(z.id());
        }
        else if (a.length == 2 && (a[0].equalsIgnoreCase("start") || a[0].equalsIgnoreCase("stop"))) {
            out.add("outpost");
            for (Zones.Zone z : plugin.zones().all()) if (z.type() != Zones.Type.OUTPOST) out.add(z.id());
        } else if (a.length == 3 && a[0].equalsIgnoreCase("zone") && !a[1].equalsIgnoreCase("create")) {
            for (Zones.Zone z : plugin.zones().all()) out.add(z.id());
        } else if (a.length == 4 && a[0].equalsIgnoreCase("zone") && a[1].equalsIgnoreCase("create")) {
            for (Zones.Type t : Zones.Type.values()) out.add(t.name());
        } else if (a.length == 4 && a[0].equalsIgnoreCase("zone") && a[1].equalsIgnoreCase("buff")) {
            for (Zones.Buff b : Zones.Buff.values()) out.add(b.name());
        }
        String last = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }

    /** "outpost" or the id of a Cứ Điểm: the shared window of all 4. */
    private boolean outpostArg(String arg) {
        if (arg.equalsIgnoreCase("outpost") || arg.equalsIgnoreCase("outposts")) return true;
        Zones.Zone z = plugin.zones().get(arg);
        return z != null && z.type() == Zones.Type.OUTPOST;
    }
}
