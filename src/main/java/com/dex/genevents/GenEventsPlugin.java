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
import java.util.UUID;
import java.util.logging.Level;

/** GenPvP events: KOTH, Stronghold, Outposts, Warzone, Treasure, map generators, Weekly Top points and payouts. */
public final class GenEventsPlugin extends JavaPlugin {

    private com.dex.genevents.duel.Duels duels;
    private com.dex.genevents.event.ChatGames chatGames;
    private volatile Cfg cfg;
    private volatile Cfg gui;
    private volatile Messages messages;
    private Zones zones;
    private Points points;
    private Payouts payouts;
    private EventService events;
    private MapGens mapGens;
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
        zones = new Zones(new File(getDataFolder(), "zones.yml"), getLogger());
        points = new Points(getLogger());
        try {
            points.open(new File(getDataFolder(), "genevents.db"));
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "Could not open genevents.db, GenEvents is disabled", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        payouts = new Payouts(this);
        events = new EventService(this);
        mapGens = new MapGens(this);
        reload();
        events.loadOutposts();

        getServer().getPluginManager().registerEvents(new EventListener(this), this);
        chatGames = new com.dex.genevents.event.ChatGames(this);
        getServer().getPluginManager().registerEvents(chatGames, this);
        duels = new com.dex.genevents.duel.Duels(this);
        getServer().getPluginManager().registerEvents(duels, this);
        PluginCommand dc = getCommand("duel");
        if (dc != null) {
            dc.setExecutor(duels);
            dc.setTabCompleter(duels);
        }
        PluginCommand c = getCommand("genevents");
        if (c != null) {
            GeCommand cmd = new GeCommand(this);
            c.setExecutor(cmd);
            c.setTabCompleter(cmd);
        }
        getServer().getScheduler().runTaskTimer(this, () -> {
            events.tick();
            mapGens.tick();
            duels.tick();
            chatGames.tick();
        }, 20L, 20L);

        GenMenuApi.registerTab(cfg.str("menu.group", "combat"), new EventsTab(this));
        GenMenuApi.registerTab(cfg.str("menu.group", "combat"), duels.tab());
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
            for (String id : List.of("events", "duels", "team-top", "team-payouts")) GenMenuApi.unregisterTab(id);
            GenMenuApi.teamStanding((java.util.function.Function<UUID, long[]>) null);
        } catch (Throwable ignored) {
            // GenCore already gone
        }
        if (duels != null) duels.stopAll();
        if (events != null) events.stopAll();
        if (papi != null) {
            try {
                ((PapiHook) papi).unregister();
            } catch (Throwable ignored) {
                // PlaceholderAPI already gone
            }
        }
        if (points != null) points.close();
    }

    public void reload() {
        cfg = Cfg.load(this, "config.yml");
        gui = Cfg.load(this, "gui.yml");
        messages = new Messages(Cfg.load(this, "messages.yml"));
        zones.load();
        events.loadSchedules(Cfg.load(this, "schedules.yml"));
        mapGens.load(cfg);
    }

    // ------------------------------------------------------------------ clans

    public UUID clanOf(UUID player) {
        return clans.clanOf(player).map(Clan::uuid).orElse(null);
    }

    public boolean isClan(UUID id) {
        return clans.clan(id).isPresent();
    }

    public String clanDescription(UUID clan) {
        return clans.clan(clan).map(Clan::description).filter(d -> !d.isBlank())
                .orElse(gui.str("team-top.no-description", "The default Team description! :)"));
    }

    public com.dex.genevents.event.ChatGames chatGames() {
        return chatGames;
    }

    public com.dex.genevents.duel.Duels duels() {
        return duels;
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
        if (clan == null || !isClan(clan)) return 0;
        int week = GenMenuApi.week();
        double mult = cfg.num("payout.week-multiplier." + week, 1);
        long pts = Math.round(amount * mult);
        return points.add(payouts.period(week), clan, pts, reason);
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
