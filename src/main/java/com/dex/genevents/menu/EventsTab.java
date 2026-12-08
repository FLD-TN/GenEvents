package com.dex.genevents.menu;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.feature.ItemSpec;
import com.dex.gencore.gui.Gui;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.season.WeekClock;
import com.dex.gencore.util.Heads;
import com.dex.gencore.util.Numbers;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import com.dex.genevents.event.EventService;
import com.dex.genevents.zone.Zones;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * {@code events} (Pika "Games &amp; Events"): every item of {@code gui.yml games.items} at its slot - outposts
 * (state, capture progress, owner, time held, location, reward), KoTH / Stronghold / Warzone / Treasure (status,
 * next start, loot; left click warps, right click previews the loot), bosses (health, next spawn of their
 * schedule, drops, location; click previews the loot bag) and plain information items.
 */
public final class EventsTab implements MenuTab {

    private final GenEventsPlugin plugin;

    public EventsTab(GenEventsPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg gui() {
        return plugin.gui();
    }

    @Override
    public String id() {
        return "events";
    }

    @Override
    public ItemStack icon(Player viewer) {
        return Icons.of(gui(), "tabs.events", Material.NETHERITE_SWORD, "koth", next(plugin.events().untilNextOf(Zones.Type.KOTH)),
                "stronghold", next(plugin.events().untilNextOf(Zones.Type.STRONGHOLD)));
    }

    @Override
    public String title(Player viewer) {
        return gui().str("tabs.events.title", "Sự kiện");
    }

    /** "Diễn ra sau: 2 giờ 5 phút 30 giây" (games.countdown), or the not-scheduled text. */
    private String next(long ms) {
        return next(ms, "games.countdown", "&fDiễn ra sau: &e%time%");
    }

    /** Countdown text of {@code path} (%time%), or the not-scheduled text. */
    private String next(long ms, String path, String def) {
        if (ms < 0) return gui().str("games.not-scheduled", "&7Chưa có lịch");
        return Text.fill(gui().str(path, def), "time", hms(ms));
    }

    /** X ngày X giờ X phút X giây, leading zero units left out. */
    static String hms(long ms) {
        long s = Math.max(0, (ms + 999) / 1000);
        long d = s / 86400;
        long h = (s % 86400) / 3600;
        long m = (s % 3600) / 60;
        long sec = s % 60;
        StringBuilder b = new StringBuilder();
        if (d > 0) b.append(d).append(" ngày ");
        if (d > 0 || h > 0) b.append(h).append(" giờ ");
        if (d > 0 || h > 0 || m > 0) b.append(m).append(" phút ");
        return b.append(sec).append(" giây").toString();
    }

    // ------------------------------------------------------------------ live countdown

    /** viewers with this tab open: redrawn every second so the countdowns tick */
    private final java.util.Map<UUID, Pane> live = new java.util.HashMap<>();
    private org.bukkit.scheduler.BukkitTask liveTask;

    private void live(Player viewer, Pane pane) {
        live.put(viewer.getUniqueId(), pane);
        if (liveTask == null) liveTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickLive, 20L, 20L);
    }

    private void tickLive() {
        for (var it = live.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Player p = Bukkit.getPlayer(e.getKey());
            boolean open = p != null && p.getOpenInventory().getTopInventory().getHolder(false)
                    instanceof com.dex.gencore.menu.MenuFrame f && id().equals(f.currentTabId());
            if (!open) {
                it.remove();
                continue;
            }
            e.getValue().redraw();
        }
        if (live.isEmpty() && liveTask != null) {
            liveTask.cancel();
            liveTask = null;
        }
    }

    @Override
    public void left(Player viewer) {
        live.remove(viewer.getUniqueId());
    }

    private static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format("%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    @Override
    public void render(Player viewer, int page, Pane pane) {
        live(viewer, pane);
        Cfg items = gui().section("games.items");
        if (items == null) return;
        for (String key : items.keys()) {
            Cfg c = items.section(key);
            if (c == null || !c.has("slot")) continue;
            String type = c.str("type", "info").toLowerCase(Locale.ROOT);
            // chat games moved to the ChatGames-Premium plugin (owner 22/11/2026): an old item of a server file is skipped
            if (type.equals("chatgames")) continue;
            List<String> lore = switch (type) {
                case "outpost" -> outpost(c);
                case "koth", "stronghold", "warzone", "treasure" -> timed(c, type);
                case "boss" -> boss(c);
                case "schedule" -> schedule(c);
                case "competition" -> competition(c);
                default -> c.list("lore");
            };
            ItemStack base = c.has("texture") && !c.str("texture", "").isBlank()
                    ? Heads.head(c.str("texture", ""), ItemSpec.material(c.str("material", "PLAYER_HEAD"), Material.PLAYER_HEAD))
                    : new ItemStack(ItemSpec.material(c.str("material", "PAPER"), Material.PAPER));
            ItemStack icon = Icons.withLore(base, c.str("name", key), lore);
            pane.slot(c.integer("slot", 0), icon, click -> click(viewer, c, type, click));
        }
    }

    private void click(Player p, Cfg c, String type, ClickType click) {
        boolean preview = type.equals("boss") || click == ClickType.RIGHT;
        // the rewards of a GenVoucher (Hòm KOTH, Hòm Bang Hội Chiến): its own preview with the chances
        String voucher = c.str("voucher", "");
        if (preview && !voucher.isBlank() && Bukkit.getPluginManager().isPluginEnabled("GenVoucher")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "genvoucher preview " + voucher + " " + p.getName());
            return;
        }
        if (preview && (c.section("loot-preview") != null || c.section("preview") != null)) {
            new Preview(p, c).open();
            return;
        }
        String warp = c.str("warp", "");
        if (click == ClickType.LEFT && !warp.isBlank()) {
            p.closeInventory();
            Bukkit.dispatchCommand(p, warp);
        }
    }

    // ------------------------------------------------------------------ lore of each type

    private List<String> outpost(Cfg c) {
        Zones.Zone z = plugin.zones().get(c.str("zone", ""));
        if (z == null) return Text.fill(gui().list("games.missing-zone"), "zone", c.str("zone", ""));
        com.dex.genevents.event.Outposts op = plugin.outposts();
        UUID owner = op.owner(z.id());
        List<UUID> contenders = op.contenders(z.id());
        String state = !op.open() ? "closed" : switch (op.phase(z.id())) {
            case CAPPED, PROTECTED -> "capped";
            case CAPTURING -> "capturing";
            case CAPPING -> "capping";
            case CONTESTED -> "contested";
            case NEUTRAL -> "neutral";
        };
        long at = op.capturedAt(z.id());
        Location l = z.center();
        String nobody = gui().str("games.nobody", "&cChưa có ai");
        List<String> names = new java.util.ArrayList<>();
        for (UUID cl : contenders) names.add(plugin.clanName(cl));
        String nextWindow = !plugin.events().outpostWindowsUsed() || op.open()
                ? gui().str("games.running-now", "&aĐang diễn ra") : next(plugin.events().untilOutpostWindow());
        Object[] ph = {"next", nextWindow, "state", gui().str("games.states." + state, state),
                "progress", com.dex.genevents.event.Outposts.pct(op.percent(z.id())),
                "capper", names.isEmpty() ? nobody : String.join("&7, ", names.subList(0, Math.min(3, names.size()))),
                "owner", op.ownerName(z.id()),
                "held", owner == null || at <= 0 ? "-" : clock(System.currentTimeMillis() - at),
                "x", l == null ? "?" : l.getBlockX(), "z", l == null ? "?" : l.getBlockZ(), "warp", c.str("warp-text", "")};
        List<String> out = new java.util.ArrayList<>();
        for (String line : Text.fill(gui().list("games.outpost-lore"), ph)) {
            // %reward% = every reward line of the outpost (outpost-display.rewards, as on its hologram)
            if (line.contains("%reward%")) {
                for (String r : op.rewards(z)) out.add(line.replace("%reward%", r));
            } else {
                out.add(line);
            }
        }
        return out;
    }

    private List<String> timed(Cfg c, String type) {
        Zones.Zone z = plugin.zones().get(c.str("zone", ""));
        if (z == null) return Text.fill(gui().list("games.missing-zone"), "zone", c.str("zone", ""));
        EventService.Running r = plugin.events().running().get(z.id());
        Location l = z.center();
        UUID lead = r == null ? null : r.leader();
        org.bukkit.entity.Player h = r == null || r.holder() == null ? null : org.bukkit.Bukkit.getPlayer(r.holder());
        String nobody = gui().str("games.nobody", "&cChưa có ai");
        Object[] ph = {"status", gui().str(r == null ? "games.inactive" : "games.active", r == null ? "&cChưa diễn ra" : "&aĐang diễn ra"),
                "capture", lead == null ? "-" : EventService.clock(r.held(lead)),
                "leader", lead == null ? nobody : plugin.events().nameOf(r, lead),
                "contested", h == null ? nobody : h.getName(),
                "percent", 0,
                "x", l == null ? "?" : l.getBlockX(), "z", l == null ? "?" : l.getBlockZ(),
                "next", r != null ? gui().str("games.running-now", "&aĐang diễn ra") : next(plugin.events().untilNextZone(z.id())),
                "left", r == null ? "-" : WeekClock.duration(Math.max(0, r.endsAt() - System.currentTimeMillis()))};
        List<String> lore = new ArrayList<>(c.list("description"));
        lore.addAll(Text.fill(gui().list("games." + type + "-lore"), ph));
        lore.addAll(loot(c));
        // %treasure_value% = Treasure Gem's sell value this week (GenCore special-drops value-by-week)
        String gem = "";
        try {
            gem = com.dex.gencore.util.Numbers.money(com.dex.gencore.api.GenMenuApi.specialDropValue("treasure"));
        } catch (Throwable older) {
            // GenCore without special drop values
        }
        for (String d : c.list("drops")) lore.add(Text.fill(d, "treasure_value", gem));
        lore.addAll(Text.fill(gui().list("games." + type + "-click"), "name", Text.plain(c.str("name", ""))));
        return lore;
    }

    private List<String> loot(Cfg c) {
        List<String> out = new ArrayList<>();
        if (c.list("loot").isEmpty()) return out;
        // the item's own loot-top / loot-line (colour of its event), else the shared ones
        out.addAll(c.list("loot-top").isEmpty() ? gui().list("games.loot-top") : c.list("loot-top"));
        String fmt = c.str("loot-line", gui().str("games.loot-line", "&#FFD24C&l◦&#FFD24C &f%line%"));
        for (String line : c.list("loot")) out.add(Text.fill(fmt, "line", line));
        out.add("");
        return out;
    }

    private List<String> boss(Cfg c) {
        String hp = c.str("health-placeholder", "");
        String health = "0";
        if (!hp.isBlank() && Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                health = me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(null, hp);
            } catch (Throwable ignored) {
                // PlaceholderAPI gone
            }
        }
        long max = com.dex.genevents.PapiHook.maxHealth(c);
        Object[] ph = {"health", health, "max", Numbers.grouped(max),
                "next", next(plugin.events().untilNextSchedule(c.str("schedule", "")), "games.countdown-boss",
                        "&fXuất hiện sau: &e%time%"),
                "location", c.str("location", "-")};
        List<String> lore = new ArrayList<>(Text.fill(gui().list("games.boss-top"), ph));
        for (String d : c.list("drops")) lore.add(Text.fill(gui().str("games.drop-line", "&#FFD24C&l◦&#FFD24C %line%"), "line", d));
        lore.addAll(Text.fill(gui().list("games.boss-bottom"), ph));
        return lore;
    }

    /**
     * A COMMANDS schedule shown as an event (Giải Câu Cá): {@code schedule} id, running = its running-minutes after
     * the commands ran. Lore: description, games.competition-lore (%status% %next% %left%), loot, competition-click.
     */
    private List<String> competition(Cfg c) {
        String id = c.str("schedule", "");
        long left = plugin.events().commandsLeft(id);
        boolean on = left > 0;
        Object[] ph = {"status", gui().str(on ? "games.active" : "games.inactive", on ? "&aĐang diễn ra" : "&cChưa diễn ra"),
                "next", on ? gui().str("games.running-now", "&aĐang diễn ra") : next(plugin.events().untilNextSchedule(id)),
                "left", on ? WeekClock.duration(left) : "-"};
        List<String> lore = new ArrayList<>(c.list("description"));
        lore.addAll(Text.fill(gui().list("games.competition-lore"), ph));
        lore.addAll(loot(c));
        lore.addAll(Text.fill(gui().list("games.competition-click"), "name", Text.plain(c.str("name", ""))));
        return lore;
    }

    private List<String> schedule(Cfg c) {
        List<String> lore = new ArrayList<>(c.list("lore"));
        for (Zones.Type t : new Zones.Type[]{Zones.Type.KOTH, Zones.Type.STRONGHOLD, Zones.Type.WARZONE, Zones.Type.TREASURE}) {
            lore.add(Text.fill(gui().str("games.schedule-line", "&#FFD24C&l◦&#FFD24C &f%type%: &e%next%"),
                    "type", gui().str("games.types." + t.name().toLowerCase(Locale.ROOT), t.name()),
                    "next", next(plugin.events().untilNextOf(t))));
        }
        return lore;
    }

    // ------------------------------------------------------------------ loot preview

    /** {@code preview} of an item: the possible loot, read only; the arrow goes back to the menu. */
    private final class Preview extends Gui {
        private final Cfg item;

        Preview(Player viewer, Cfg item) {
            super(viewer);
            this.item = item;
        }

        @Override
        protected int rows() {
            return com.dex.gencore.gui.Layout.menu(gui(), "games.preview").rows(6);
        }

        @Override
        protected String title() {
            return Text.fill(gui().str("games.preview-title", "Quà %name%"), "name", Text.plain(item.str("name", "")));
        }

        @Override
        protected void draw() {
            // loot-preview (06/12/2026) wins over the older preview list of a server file
            Cfg p = item.section("loot-preview");
            if (p == null) p = item.section("preview");
            var l = com.dex.gencore.gui.Layout.menu(gui(), "games.preview");
            int[] cells = l.all('O');
            int i = 0;
            if (p != null) {
                for (String id : p.keys()) {
                    if (i >= cells.length) break;
                    Cfg e = p.section(id);
                    ItemStack it = ItemSpec.make(e);
                    if (it == null) continue;
                    // voucher: <id> = left click shows that GenVoucher's rewards with their chances (Túi Đồ Boss)
                    String voucher = e == null ? "" : e.str("voucher", "");
                    Gui.Handler h = voucher.isBlank() || !Bukkit.getPluginManager().isPluginEnabled("GenVoucher") ? null
                            : click -> {
                                if (click != ClickType.LEFT) return;
                                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "genvoucher preview " + voucher + " " + viewer.getName());
                            };
                    set(cells[i++], it, h);
                }
            }
            set(l.slot('B'), Icons.of(gui(), "games.preview-back", Material.ARROW), click -> GenMenuApi.openTab(viewer, "events"));
        }
    }
}
