package com.dex.genevents.duel;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.util.Numbers;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 1v1 duels ({@code /duel <player> [wager]}, the Duels tab): both fight with their own gear in a free arena
 * ({@code duels.yml} of the plugin folder, set with {@code /duel admin}); nobody loses items. The wager is taken
 * from both when the fight starts, the winner gets both. Quitting loses; the time limit ends in a draw (refund).
 */
public final class Duels implements Listener, TabExecutor {

    public record Arena(String id, Location a, Location b) {
    }

    /** A request: from -> to, with a wager. */
    public record Request(UUID from, UUID to, double wager, long at) {
    }

    public static final class Fight {
        final Arena arena;
        final UUID a;
        final UUID b;
        final double wager;
        final Location backA;
        final Location backB;
        final long endsAt;
        boolean over;

        Fight(Arena arena, UUID a, UUID b, double wager, Location backA, Location backB, long endsAt) {
            this.arena = arena;
            this.a = a;
            this.b = b;
            this.wager = wager;
            this.backA = backA;
            this.backB = backB;
            this.endsAt = endsAt;
        }

        UUID other(UUID p) {
            return p.equals(a) ? b : a;
        }

        Location back(UUID p) {
            return p.equals(a) ? backA : backB;
        }
    }

    /** Metadata on players in a duel (until the tick after it ends): other plugins skip EXP, streaks, bounties. */
    public static final String META = "genpvp-duel";

    private final GenEventsPlugin plugin;
    private final File file;
    private final Map<String, Arena> arenas = new LinkedHashMap<>();
    /** key "from|to" */
    private final Map<String, Request> requests = new LinkedHashMap<>();
    private final Map<UUID, Fight> fighting = new HashMap<>();
    /** losers waiting to respawn -> where to go */
    private final Map<UUID, Location> respawnAt = new HashMap<>();

    public Duels(GenEventsPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "duels.yml");
        load();
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    // ------------------------------------------------------------------ arenas

    private void load() {
        arenas.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        var sec = y.getConfigurationSection("arenas");
        if (sec == null) return;
        for (String id : sec.getKeys(false)) {
            Location a = y.getLocation("arenas." + id + ".a");
            Location b = y.getLocation("arenas." + id + ".b");
            arenas.put(id, new Arena(id, a, b));
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Arena ar : arenas.values()) {
            if (ar.a() != null) y.set("arenas." + ar.id() + ".a", ar.a());
            if (ar.b() != null) y.set("arenas." + ar.id() + ".b", ar.b());
            if (ar.a() == null && ar.b() == null) y.createSection("arenas." + ar.id());
        }
        try {
            y.save(file);
        } catch (IOException ex) {
            plugin.getLogger().severe("Could not save duels.yml: " + ex.getMessage());
        }
    }

    private boolean ready(Arena a) {
        return a.a() != null && a.b() != null && a.a().getWorld() != null && a.b().getWorld() != null;
    }

    private boolean busy(Arena a) {
        for (Fight f : fighting.values()) if (f.arena.id().equals(a.id())) return true;
        return false;
    }

    private Arena freeArena() {
        List<Arena> free = new ArrayList<>();
        for (Arena a : arenas.values()) if (ready(a) && !busy(a)) free.add(a);
        return free.isEmpty() ? null : free.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(free.size()));
    }

    public int freeArenas() {
        int n = 0;
        for (Arena a : arenas.values()) if (ready(a) && !busy(a)) n++;
        return n;
    }

    public boolean inDuel(UUID p) {
        return fighting.containsKey(p);
    }

    // ------------------------------------------------------------------ requests

    private static double parseAmount(String s) {
        String t = s.trim().toLowerCase(Locale.ROOT);
        double mult = 1;
        if (t.endsWith("k")) mult = 1e3;
        else if (t.endsWith("m")) mult = 1e6;
        else if (t.endsWith("b")) mult = 1e9;
        if (mult > 1) t = t.substring(0, t.length() - 1).replace(",", ".");
        else t = t.replace(",", "").replace(".", "");
        return Double.parseDouble(t) * mult;
    }

    private void expire() {
        long ttl = cfg().integer("duels.request-seconds", 60) * 1000L;
        long now = System.currentTimeMillis();
        requests.values().removeIf(r -> now - r.at() > ttl);
    }

    public void request(Player from, Player to, double wager) {
        expire();
        if (from.equals(to)) {
            plugin.messages().send(from, "duel-self");
            return;
        }
        if (inDuel(from.getUniqueId()) || inDuel(to.getUniqueId())) {
            plugin.messages().send(from, "duel-busy");
            return;
        }
        if (wager < 0 || (wager > 0 && wager < cfg().num("duels.min-wager", 0))) {
            plugin.messages().send(from, "duel-bad-wager", "min", Numbers.money(cfg().num("duels.min-wager", 0)));
            return;
        }
        if (wager > 0 && GenMenuApi.money().balance(from) < wager) {
            plugin.messages().send(from, "duel-no-money", "amount", Numbers.money(wager));
            return;
        }
        requests.put(from.getUniqueId() + "|" + to.getUniqueId(),
                new Request(from.getUniqueId(), to.getUniqueId(), wager, System.currentTimeMillis()));
        String w = wager > 0 ? Numbers.money(wager) : plugin.gui().str("duels.no-wager", "no wager");
        plugin.messages().send(from, "duel-sent", "player", to.getName(), "wager", w);
        plugin.messages().send(to, "duel-received", "player", from.getName(), "wager", w,
                "seconds", cfg().integer("duels.request-seconds", 60));
    }

    public void accept(Player to, Player from) {
        expire();
        Request r = requests.remove(from.getUniqueId() + "|" + to.getUniqueId());
        if (r == null) {
            plugin.messages().send(to, "duel-no-request", "player", from.getName());
            return;
        }
        if (inDuel(from.getUniqueId()) || inDuel(to.getUniqueId())) {
            plugin.messages().send(to, "duel-busy");
            return;
        }
        Arena arena = freeArena();
        if (arena == null) {
            plugin.messages().send(to, "duel-no-arena");
            plugin.messages().send(from, "duel-no-arena");
            return;
        }
        if (r.wager() > 0) {
            if (GenMenuApi.money().balance(from) < r.wager() || GenMenuApi.money().balance(to) < r.wager()) {
                plugin.messages().send(to, "duel-no-money", "amount", Numbers.money(r.wager()));
                plugin.messages().send(from, "duel-no-money", "amount", Numbers.money(r.wager()));
                return;
            }
            GenMenuApi.money().take(from, r.wager());
            GenMenuApi.money().take(to, r.wager());
        }
        long ends = System.currentTimeMillis() + cfg().integer("duels.max-minutes", 5) * 60_000L;
        Fight f = new Fight(arena, from.getUniqueId(), to.getUniqueId(), r.wager(), from.getLocation().clone(),
                to.getLocation().clone(), ends);
        fighting.put(f.a, f);
        fighting.put(f.b, f);
        requests.keySet().removeIf(k -> k.contains(f.a.toString()) || k.contains(f.b.toString()));
        from.teleport(arena.a());
        to.teleport(arena.b());
        for (Player p : List.of(from, to)) {
            p.setMetadata(META, new org.bukkit.metadata.FixedMetadataValue(plugin, true));
            p.setHealth(p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH) == null ? 20
                    : p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue());
            p.setFoodLevel(20);
            p.setFireTicks(0);
            GenMenuApi.addStat(p.getUniqueId(), "duels-fought", 1);
        }
        plugin.messages().send(from, "duel-start", "player", to.getName());
        plugin.messages().send(to, "duel-start", "player", from.getName());
        if (r.wager() >= cfg().num("duels.broadcast-from", 1000000)) {
            plugin.messages().broadcast("duel-start-broadcast", "a", from.getName(), "b", to.getName(),
                    "wager", Numbers.money(r.wager()));
        }
    }

    public void deny(Player to, Player from) {
        if (requests.remove(from.getUniqueId() + "|" + to.getUniqueId()) == null) {
            plugin.messages().send(to, "duel-no-request", "player", from.getName());
            return;
        }
        plugin.messages().send(to, "duel-denied-you", "player", from.getName());
        plugin.messages().send(from, "duel-denied", "player", to.getName());
    }

    /** Ends a fight; {@code winner == null} = draw (wagers back). */
    private void end(Fight f, UUID winner) {
        if (f.over) return;
        f.over = true;
        fighting.remove(f.a);
        fighting.remove(f.b);
        Player pa = Bukkit.getPlayer(f.a);
        Player pb = Bukkit.getPlayer(f.b);
        // kept until the death event is over for every plugin
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (UUID u : List.of(f.a, f.b)) {
                Player p = Bukkit.getPlayer(u);
                if (p != null && !inDuel(u)) p.removeMetadata(META, plugin);
            }
        });
        if (winner == null) {
            if (f.wager > 0) {
                GenMenuApi.money().give(Bukkit.getOfflinePlayer(f.a), f.wager);
                GenMenuApi.money().give(Bukkit.getOfflinePlayer(f.b), f.wager);
            }
            for (Player p : new Player[]{pa, pb}) {
                if (p == null) continue;
                plugin.messages().send(p, "duel-draw");
                if (!p.isDead()) p.teleport(f.back(p.getUniqueId()));
            }
            return;
        }
        UUID loser = f.other(winner);
        if (f.wager > 0) GenMenuApi.money().give(Bukkit.getOfflinePlayer(winner), f.wager * 2);
        GenMenuApi.addStat(winner, "duels-won", 1);
        String wn = Bukkit.getOfflinePlayer(winner).getName();
        String ln = Bukkit.getOfflinePlayer(loser).getName();
        Object[] ph = {"winner", wn, "loser", ln, "wager", f.wager > 0 ? Numbers.money(f.wager * 2) : "-"};
        if (f.wager >= cfg().num("duels.broadcast-from", 1000000)) plugin.messages().broadcast("duel-won", ph);
        else {
            for (Player p : new Player[]{pa, pb}) if (p != null) plugin.messages().send(p, "duel-won", ph);
        }
        Player w = Bukkit.getPlayer(winner);
        if (w != null) {
            Location back = f.back(winner);
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (w.isOnline() && !inDuel(w.getUniqueId())) w.teleport(back);
            }, cfg().integer("duels.return-seconds", 3) * 20L);
        }
    }

    /** Every second: time limits. */
    public void tick() {
        long now = System.currentTimeMillis();
        for (Fight f : List.copyOf(new java.util.HashSet<>(fighting.values()))) if (now >= f.endsAt) end(f, null);
    }

    public void stopAll() {
        for (Fight f : List.copyOf(new java.util.HashSet<>(fighting.values()))) end(f, null);
    }

    // ------------------------------------------------------------------ listeners

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        Player p = event.getEntity();
        Fight f = fighting.get(p.getUniqueId());
        if (f == null) return;
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setKeepLevel(true);
        event.setDroppedExp(0);
        respawnAt.put(p.getUniqueId(), f.back(p.getUniqueId()));
        end(f, f.other(p.getUniqueId()));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent event) {
        Location l = respawnAt.remove(event.getPlayer().getUniqueId());
        if (l != null && l.getWorld() != null) event.setRespawnLocation(l);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID u = event.getPlayer().getUniqueId();
        requests.values().removeIf(r -> r.from().equals(u) || r.to().equals(u));
        Fight f = fighting.get(u);
        if (f == null) return;
        Player p = event.getPlayer();
        p.teleport(f.back(u));
        end(f, f.other(u));
    }

    /** Only the two duelists hit each other. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;
        Player attacker = event.getDamager() instanceof Player p ? p
                : event.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player s ? s : null;
        if (attacker == null) return;
        Fight fv = fighting.get(victim.getUniqueId());
        Fight fa = fighting.get(attacker.getUniqueId());
        if (fv == null && fa == null) return;
        if (fv != null && fv == fa) {
            // duelists may hit each other even in a protected arena / same clan
            event.setCancelled(false);
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (!inDuel(event.getPlayer().getUniqueId())) return;
        String cmd = event.getMessage().substring(1).split(" ")[0].toLowerCase(Locale.ROOT);
        if (cfg().list("duels.allowed-commands").contains(cmd)) return;
        event.setCancelled(true);
        plugin.messages().send(event.getPlayer(), "duel-no-commands");
    }

    // ------------------------------------------------------------------ /duel

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("admin")) return admin(sender, args);
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only");
            return true;
        }
        if (args.length == 0) {
            if (!GenMenuApi.openTab(p, "duels")) plugin.messages().send(p, "duel-usage");
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ((sub.equals("accept") || sub.equals("deny")) && args.length > 1) {
            Player from = Bukkit.getPlayerExact(args[1]);
            if (from == null) {
                plugin.messages().send(p, "duel-offline", "player", args[1]);
                return true;
            }
            if (sub.equals("accept")) accept(p, from);
            else deny(p, from);
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            plugin.messages().send(p, "duel-offline", "player", args[0]);
            return true;
        }
        double wager = 0;
        if (args.length > 1) {
            try {
                wager = parseAmount(args[1]);
            } catch (NumberFormatException ex) {
                plugin.messages().send(p, "duel-usage");
                return true;
            }
        }
        request(p, target, wager);
        return true;
    }

    private boolean admin(CommandSender s, String[] a) {
        if (!s.hasPermission("genevents.admin")) {
            plugin.messages().send(s, "no-permission");
            return true;
        }
        String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
        switch (sub) {
            case "create" -> {
                if (a.length < 3) break;
                arenas.putIfAbsent(a[2], new Arena(a[2], null, null));
                save();
                s.sendMessage(Text.color("&aArena " + a[2] + " created. /duel admin setspawn " + a[2] + " <1|2>"));
                return true;
            }
            case "setspawn" -> {
                if (a.length < 4 || !(s instanceof Player p)) break;
                Arena ar = arenas.get(a[2]);
                if (ar == null) {
                    s.sendMessage(Text.color("&cNo arena " + a[2]));
                    return true;
                }
                Location l = p.getLocation().clone();
                arenas.put(ar.id(), a[3].equals("2") ? new Arena(ar.id(), ar.a(), l) : new Arena(ar.id(), l, ar.b()));
                save();
                s.sendMessage(Text.color("&aSpawn " + (a[3].equals("2") ? 2 : 1) + " of " + ar.id() + " set"));
                return true;
            }
            case "remove" -> {
                if (a.length < 3) break;
                s.sendMessage(Text.color(arenas.remove(a[2]) != null ? "&aRemoved" : "&cNo arena " + a[2]));
                save();
                return true;
            }
            case "list" -> {
                for (Arena ar : arenas.values()) {
                    s.sendMessage(Text.color("&e" + ar.id() + " &7- " + (ready(ar) ? busy(ar) ? "&cbusy" : "&aready"
                            : "&cmissing spawn")));
                }
                if (arenas.isEmpty()) s.sendMessage(Text.color("&7No arena"));
                return true;
            }
            default -> {
            }
        }
        s.sendMessage(Text.color("&e/duel admin create <id> &7| &e/duel admin setspawn <id> <1|2> &7| &e/duel admin remove <id> &7| &e/duel admin list"));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.add("accept");
            out.add("deny");
            if (sender.hasPermission("genevents.admin")) out.add("admin");
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
        } else if (args.length == 2 && args[0].equalsIgnoreCase("admin")) {
            out.addAll(List.of("create", "setspawn", "remove", "list"));
        } else if (args.length == 2 && !args[0].equalsIgnoreCase("admin")) {
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
        } else if (args.length == 3 && args[0].equalsIgnoreCase("admin")) {
            out.addAll(arenas.keySet());
        }
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }

    // ------------------------------------------------------------------ tab

    public MenuTab tab() {
        return new MenuTab() {
            @Override
            public String id() {
                return "duels";
            }

            @Override
            public ItemStack icon(Player viewer) {
                return Icons.of(plugin.gui(), "tabs.duels", Material.IRON_SWORD, "arenas", freeArenas());
            }

            @Override
            public String title(Player viewer) {
                return plugin.gui().str("tabs.duels.title", "Duels");
            }

            private List<Player> others(Player viewer) {
                List<Player> out = new ArrayList<>(Bukkit.getOnlinePlayers());
                out.remove(viewer);
                out.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));
                return out;
            }

            @Override
            public int pages(Player viewer) {
                return Math.max(1, (others(viewer).size() + 27) / 28);
            }

            @Override
            public void render(Player viewer, int page, Pane pane) {
                expire();
                UUID me = viewer.getUniqueId();
                // incoming requests first (row 0), then players
                int slot = 0;
                for (Request r : List.copyOf(requests.values())) {
                    if (!r.to().equals(me) || slot >= 7) continue;
                    Player from = Bukkit.getPlayer(r.from());
                    if (from == null) continue;
                    String w = r.wager() > 0 ? Numbers.money(r.wager()) : plugin.gui().str("duels.no-wager", "no wager");
                    pane.content(slot++, head(from, plugin.gui().str("duels.request-name", "&a%player% wants to duel!"),
                            plugin.gui().list("duels.request-lore"), "wager", w), click -> {
                        if (click == ClickType.LEFT) {
                            viewer.closeInventory();
                            accept(viewer, from);
                        } else if (click == ClickType.RIGHT) {
                            deny(viewer, from);
                            pane.redraw();
                        }
                    });
                }
                List<Player> list = others(viewer);
                int i = 7;
                for (int k = page * 28; k < list.size() && i < CONTENT; k++) {
                    Player t = list.get(k);
                    boolean busy = inDuel(t.getUniqueId());
                    pane.content(i++, head(t, plugin.gui().str("duels.player-name", "&e%player%"),
                            plugin.gui().list(busy ? "duels.player-busy" : "duels.player-lore"),
                            "won", (long) GenMenuApi.stat(t.getUniqueId(), "duels-won"),
                            "fought", (long) GenMenuApi.stat(t.getUniqueId(), "duels-fought")), click -> {
                        if (busy || click != ClickType.LEFT) return;
                        request(viewer, t, 0);
                    });
                }
                double fought = GenMenuApi.stat(me, "duels-fought");
                double won = GenMenuApi.stat(me, "duels-won");
                pane.footer(0, Icons.of(plugin.gui(), "duels.info", Material.BOOK, "arenas", freeArenas(),
                        "total", arenas.size(), "won", (long) won, "fought", (long) fought,
                        "rate", fought <= 0 ? "0" : Numbers.format(Math.round(won / fought * 1000) / 10.0),
                        "min", Numbers.money(cfg().num("duels.min-wager", 0))), null);
            }
        };
    }

    private ItemStack head(Player p, String name, List<String> lore, Object... ph) {
        Object[] all = new Object[ph.length + 2];
        all[0] = "player";
        all[1] = p.getName();
        System.arraycopy(ph, 0, all, 2, ph.length);
        ItemStack head = Icons.of(Material.PLAYER_HEAD, Text.fill(name, all), Text.fill(lore, all));
        if (head.getItemMeta() instanceof SkullMeta sm) {
            com.dex.gencore.util.Heads.owner(sm, p.getUniqueId(), p.getName());
            head.setItemMeta(sm);
        }
        return head;
    }
}
