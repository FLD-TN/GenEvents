package com.dex.genevents;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.config.Messages;
import com.dex.gencore.util.Text;
import com.dex.genclans.api.Clan;
import com.dex.genclans.api.ClanService;
import com.dex.genevents.event.EventService;
import com.dex.genevents.event.MapGens;
import com.dex.genevents.menu.EventsTab;
import com.dex.genevents.menu.PayoutsTab;
import com.dex.genevents.menu.TeamTopTab;
import com.dex.genevents.points.Payouts;
import com.dex.genevents.points.Points;
import com.dex.genevents.zone.Zones;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/** GenPvP events: KOTH, Stronghold, Outposts, Warzone, Treasure, map generators, Weekly Top points and payouts. */
public final class GenEventsPlugin extends JavaPlugin {

    /** data/{@code name}: written by the plugin, not edited by hand; a file of the old flat layout is moved there. */
    public java.io.File dataFile(String name) {
        java.io.File data = new java.io.File(getDataFolder(), "data");
        java.io.File now = new java.io.File(data, name);
        if (!now.exists()) {
            for (String s : new String[]{"", "-wal", "-shm", "-journal"}) {
                java.io.File old = new java.io.File(getDataFolder(), name + s);
                if (!old.isFile()) continue;
                try {
                    java.nio.file.Files.createDirectories(data.toPath());
                    java.nio.file.Files.move(old.toPath(), new java.io.File(data, name + s).toPath());
                } catch (java.io.IOException ex) {
                    getLogger().warning("Cannot move " + name + s + " to data/: " + ex.getMessage());
                }
            }
            if (!data.exists() && !data.mkdirs()) getLogger().warning("Cannot create the data folder");
        }
        return now;
    }


    private volatile Cfg cfg;
    private volatile Cfg gui;
    private volatile Messages messages;
    private Zones zones;
    private Points points;
    private Payouts payouts;
    private EventService events;
    private MapGens mapGens;
    private com.dex.genevents.event.KothDisplay kothDisplay;
    private com.dex.genevents.event.Outposts outposts;
    private GenMenuApi.DamageBonus outpostBonus;
    private ClanService clans;
    private Object papi;

    @Override
    public void onEnable() {
        var rsp = Bukkit.getServicesManager().getRegistration(ClanService.class);
        if (rsp == null) {
            getLogger().severe("GenClans is not running, GenEvents is disabled");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        clans = rsp.getProvider();
        // fresh install: the server's 4 Cứ Điểm (names, boxes, WorldGuard regions, buffs) come with the jar
        if (!new File(getDataFolder(), "zones.yml").exists() && getResource("zones.yml") != null) {
            saveResource("zones.yml", false);
        }
        zones = new Zones(new File(getDataFolder(), "zones.yml"), getLogger());
        points = new Points(getLogger());
        try {
            points.open(dataFile("genevents.db"));
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "Could not open genevents.db, GenEvents is disabled", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        payouts = new Payouts(this);
        events = new EventService(this);
        mapGens = new MapGens(this);
        getServer().getPluginManager().registerEvents(mapGens, this);
        kothDisplay = new com.dex.genevents.event.KothDisplay(this);
        outposts = new com.dex.genevents.event.Outposts(this);
        if (getServer().getPluginManager().isPluginEnabled("WorldGuard")) hookWorldGuard();
        reload();
        getServer().getPluginManager().registerEvents(outposts, this);
        getServer().getScheduler().runTaskTimer(this, outposts::tick, 1L, 1L);
        // Tổng điểm mùa mirrored into GenClans every 5 seconds (only changed clans)
        Bukkit.getScheduler().runTaskTimer(this, this::syncRenown, 100L, 100L);

        EventListener listener = new EventListener(this);
        getServer().getPluginManager().registerEvents(listener, this);
        getServer().getPluginManager().registerEvents(events.treasureGate(), this);
        com.dex.genevents.event.EnvoyHook.register(this);
        outpostBonus = listener.outpostBonus;
        GenMenuApi.addDamageBonus(outpostBonus);
        PluginCommand c = getCommand("genevents");
        if (c != null) {
            GeCommand cmd = new GeCommand(this);
            c.setExecutor(cmd);
            c.setTabCompleter(cmd);
        }
        getServer().getScheduler().runTaskTimer(this, () -> {
            events.tick();
            mapGens.tick();
        }, 20L, 20L);
        // KOTH / Bang Hội Chiến: an empty zone is taken within 4 ticks, not on the next second
        getServer().getScheduler().runTaskTimer(this, events::claimTick, 4L, 4L);

        // GenCombat: stepping into an event zone ends new player protection (owner 30/11/2026)
        GenMenuApi.setEventZones(l -> {
            for (Zones.Zone z : zones.all()) {
                if (z.type() == Zones.Type.WARZONE) continue;
                if (z.type() == Zones.Type.OUTPOST ? z.inArea(l) : z.contains(l)) return z.name();
            }
            return null;
        });
        GenMenuApi.registerTab(cfg.str("menu.group", "combat"), new EventsTab(this));
        GenMenuApi.registerTab(cfg.str("menu.team-group", "team"), new TeamTopTab(this));
        GenMenuApi.registerTab(cfg.str("menu.team-group", "team"), new PayoutsTab(this));
        // Team Overview of GenClans: points + place of the Weekly Top
        GenMenuApi.teamStanding(clan -> {
            int period = payouts.period(GenMenuApi.week());
            List<com.dex.genevents.points.Points.Entry> top = points.top(period, false, 100000);
            long place = 0;
            for (int i = 0; i < top.size(); i++) if (top.get(i).clan().equals(clan)) place = i + 1;
            return new long[]{points.of(period, clan), place};
        });
        GenMenuApi.addIncomeBoost(p -> events.buff(p.getUniqueId(), Zones.Buff.GEN_MONEY));
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                PapiHook hook = new PapiHook(this);
                if (hook.register()) papi = hook;
            } catch (Throwable t) {
                getLogger().log(Level.WARNING, "Could not register PlaceholderAPI expansion", t);
            }
        }
        getLogger().info("GenEvents " + getPluginMeta().getVersion() + " enabled: " + zones.all().size() + " zone(s), "
                + events.schedules().size() + " schedule(s)");
    }

    @Override
    public void onDisable() {
        try {
            GenMenuApi.setEventZones(null);
        } catch (Throwable ignored) {
            // GenCore gone first
        }
        if (mapGens != null) mapGens.clearHolos();
        try {
            for (String id : List.of("events", "team-top", "team-payouts")) GenMenuApi.unregisterTab(id);
            if (outpostBonus != null) GenMenuApi.removeDamageBonus(outpostBonus);
            GenMenuApi.teamStanding((java.util.function.Function<UUID, long[]>) null);
        } catch (Throwable ignored) {
            // GenCore already gone
        }
        if (kothDisplay != null) kothDisplay.clear();
        if (outposts != null) {
            outposts.clear();
            outposts.saveClaims();
        }
        if (events != null) events.stopAll();
        if (papi != null) {
            try {
                ((PapiHook) papi).stopCache();
                ((PapiHook) papi).unregister();
            } catch (Throwable ignored) {
                // PlaceholderAPI already gone
            }
        }
        if (points != null) points.close();
    }

    public void reload() {
        // old untouched default files -> the jar's new ones (owner 25/11/2026: a jar swap is enough)
        Upgrade.files(this);
        cfg = Cfg.load(this, "config.yml");
        gui = Cfg.load(this, "gui.yml");
        messages = new Messages(Cfg.load(this, "messages.yml"));
        zones.load();
        Upgrade.zones(this);
        events.loadSchedules(Cfg.load(this, "schedules.yml"));
        mapGens.load(cfg);
        if (kothDisplay != null) kothDisplay.reload();
        if (outposts != null) {
            // zones may have changed: owners / claims read again (claims saved first)
            outposts.saveClaims();
            outposts.load();
            outposts.reload();
        }
        warnRegions();
    }

    /** Separate method: WorldGuard classes are only loaded when WorldGuard is installed. */
    private void hookWorldGuard() {
        try {
            Zones.regions(new com.dex.genevents.zone.WorldGuardRegions());
            worldGuard = true;
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "Could not hook into WorldGuard: outpost regions are not used", t);
        }
    }

    private boolean worldGuard;

    public boolean worldGuard() {
        return worldGuard;
    }

    /** Outposts whose region / area is set but missing (or WorldGuard is off). */
    private void warnRegions() {
        for (Zones.Zone z : zones.of(Zones.Type.OUTPOST)) {
            for (String r : new String[]{z.region(), z.area()}) {
                if (r.isEmpty()) continue;
                if (!worldGuard) {
                    getLogger().warning("Outpost " + z.id() + " uses WorldGuard region " + r + " but WorldGuard is off");
                } else if (Bukkit.getWorld(z.world()) != null && !com.dex.genevents.zone.WorldGuardRegions.exists(z.world(), r)) {
                    getLogger().warning("Outpost " + z.id() + ": WorldGuard region " + r + " not found in " + z.world());
                }
            }
        }
    }

    public com.dex.genevents.event.Outposts outposts() {
        return outposts;
    }

    public com.dex.genclans.api.ClanService clanService() {
        return clans;
    }

    public com.dex.genevents.event.KothDisplay kothDisplay() {
        return kothDisplay;
    }

    // ------------------------------------------------------------------ clans

    /**
     * Writes every clan's Tổng điểm mùa ({@link Points#seasonTotals()}) into GenClans, where /clan info, list, top and
     * the overview show and rank it. Every few seconds (only changed clans are written), after a payout and a wipe.
     * Older GenClans without the call: skipped.
     */
    private boolean syncWarned;

    public void syncRenown() {
        var rsp = Bukkit.getServicesManager().getRegistration(com.dex.genclans.api.ClanPoints.class);
        if (rsp == null || clans == null) return;
        Map<UUID, Long> renown = points.seasonTotals();
        try {
            for (Clan c : clans.clans()) {
                long v = renown.getOrDefault(c.uuid(), 0L);
                if (c.points() != v) rsp.getProvider().setClan(c.uuid(), v, "payout");
            }
        } catch (Throwable t) {
            if (!syncWarned) getLogger().warning("Could not write season points to GenClans (update GenClans): " + t);
            syncWarned = true;
        }
    }

    public UUID clanOf(UUID player) {
        return clans.clanOf(player).map(Clan::uuid).orElse(null);
    }

    public boolean isClan(UUID id) {
        return clans.clan(id).isPresent();
    }

    public String clanDescription(UUID clan) {
        return clans.clan(clan).map(Clan::description).filter(d -> !d.isBlank())
                .orElse(gui.str("team-top.no-description", "Bang hội chưa có mô tả"));
    }



    public java.util.Optional<Clan> clan(UUID id) {
        return id == null ? java.util.Optional.empty() : clans.clan(id).map(c -> (Clan) c);
    }

    public String clanName(UUID clan) {
        return clans.clan(clan).map(Clan::nameAmpersand).orElse("&7?");
    }

    public Collection<UUID> members(UUID clan) {
        return clans.clan(clan).<Collection<UUID>>map(Clan::members).orElse(List.of());
    }

    /** Adds Weekly Top points to a clan in the current payout period (times the week multiplier). */
    public long addPoints(UUID clan, long amount, String reason) {
        return addPoints(clan, amount, reason, null);
    }

    /** {@code actor}: the player who earned them (level, boss, /ge points player), written in the clan history. */
    public long addPoints(UUID clan, long amount, String reason, UUID actor) {
        if (clan == null || !isClan(clan)) return 0;
        int week = GenMenuApi.week();
        double mult = cfg.num("payout.week-multiplier." + week, 1);
        long pts = Math.round(amount * mult);
        // daily cap per clan for one source (points.daily-cap.<first word of reason>), owner 15/12/2026: level 400, then 200
        String source = reason == null ? "" : reason.trim().split(" ", 2)[0].toLowerCase(java.util.Locale.ROOT);
        long cap = cfg.integer("points.daily-cap." + source, source.equals("level") ? 200 : 0);
        if (cap > 0 && pts > 0) {
            String day = java.time.LocalDate.now(events.zoneId()).toString();
            String key = "daycap:" + day + ":" + source + ":" + clan;
            long got = parseLong(points.kv(key));
            pts = Math.min(pts, Math.max(0, cap - got));
            if (pts <= 0) return points.of(payouts.period(week), clan);
            points.kv(key, String.valueOf(got + pts));
        }
        long total = points.add(payouts.period(week), clan, pts, reason);
        // GenClans history (Lịch sử > Điểm bang, owner 26/11/2026)
        try {
            clans.logPoints(clan, actor, pts, pointsReason(reason));
        } catch (NoSuchMethodError | AbstractMethodError older) {
            // GenClans older than the history API
        }
        return total;
    }

    private static long parseLong(String s) {
        if (s == null) return 0;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /**
     * Reason shown in the clan history: gui.yml points-log.&lt;first word&gt; with %name% = the zone's name and
     * %rest% = the words after it ("koth koth1" = KOTH + zone, "level" = Lên level...).
     */
    public String pointsReason(String reason) {
        String r = reason == null ? "" : reason.trim();
        String[] parts = r.split(" ", 2);
        String key = parts[0].toLowerCase(java.util.Locale.ROOT);
        String rest = parts.length > 1 ? parts[1] : "";
        Zones.Zone z = rest.isEmpty() ? null : zones.get(rest);
        String def = switch (key) {
            case "koth" -> "Thắng %name%";
            case "stronghold" -> "Thắng %name%";
            case "warzone" -> "Thắng %name%";
            case "outpost" -> "Giữ Cứ Điểm %name%";
            case "kill" -> "Hạ gục";
            case "level" -> "Lên level";
            case "boss" -> "Hạ boss %rest%";
            case "admin", "command" -> "Quản trị viên %rest%";
            default -> r;
        };
        String text = gui == null ? def : gui.str("points-log." + key, def);
        return Text.fill(text, "name", z == null ? rest : z.name() + "&r", "rest", rest).trim();
    }

    /** Runs {@code <path>.commands} for the members of a winning clan ({@code %player%}, {@code %clan%}). */
    public void reward(String path, UUID clan, String eventName) {
        for (String c : cfg.list(path + ".clan-commands")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "clan", Text.plain(clanName(clan)),
                    "event", Text.plain(eventName)));
        }
        List<String> member = cfg.list(path + ".member-commands");
        if (member.isEmpty()) return;
        boolean onlineOnly = cfg.bool("rewards.online-only", true);
        for (UUID m : members(clan)) {
            var op = Bukkit.getOfflinePlayer(m);
            if (op.getName() == null || (onlineOnly && !op.isOnline())) continue;
            for (String c : member) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "player", op.getName(),
                        "clan", Text.plain(clanName(clan)), "event", Text.plain(eventName)));
            }
        }
    }

    // ------------------------------------------------------------------ accessors

    public Cfg cfg() {
        return cfg;
    }

    public Cfg gui() {
        return gui;
    }

    public Messages messages() {
        return messages;
    }

    public Zones zones() {
        return zones;
    }

    public Points points() {
        return points;
    }

    public Payouts payouts() {
        return payouts;
    }

    public EventService events() {
        return events;
    }

    public MapGens mapGens() {
        return mapGens;
    }
}
