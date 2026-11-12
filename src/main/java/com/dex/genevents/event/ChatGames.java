package com.dex.genevents.event;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Text;
import com.dex.genevents.GenEventsPlugin;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Chat games ({@code config.yml chat-games}): every few minutes a game in chat - guess the number, unscramble a
 * word, solve a sum or type a word. The first correct answer wins the reward. The next game's type is picked in
 * advance so the menu can show it.
 */
public final class ChatGames implements Listener {

    private final GenEventsPlugin plugin;
    private String nextType;
    private long nextAt;
    private volatile String answer;
    private String activeType;
    private long endsAt;

    public ChatGames(GenEventsPlugin plugin) {
        this.plugin = plugin;
        schedule();
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    private void schedule() {
        List<String> types = cfg().list("chat-games.types");
        if (types.isEmpty()) types = List.of("guess-number", "unscramble", "math", "type");
        nextType = types.get(ThreadLocalRandom.current().nextInt(types.size()));
        nextAt = System.currentTimeMillis() + Math.max(1, cfg().integer("chat-games.interval-minutes", 10)) * 60_000L;
    }

    public boolean enabled() {
        return cfg().bool("chat-games.enabled", true);
    }

    public String nextType() {
        return nextType;
    }

    public long untilNext() {
        return Math.max(0, nextAt - System.currentTimeMillis());
    }

    public boolean running() {
        return answer != null;
    }

    /** Every second. */
    public void tick() {
        if (!enabled()) return;
        long now = System.currentTimeMillis();
        if (answer != null && now >= endsAt) {
            plugin.messages().broadcast("chatgame-timeout", "answer", answer);
            answer = null;
            schedule();
            return;
        }
        if (answer == null && now >= nextAt && Bukkit.getOnlinePlayers().size() >= cfg().integer("chat-games.min-players", 2)) {
            start(nextType);
        } else if (answer == null && now >= nextAt) {
            schedule();
        }
    }

    private void start(String type) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        String question;
        switch (type) {
            case "guess-number" -> {
                int max = Math.max(2, cfg().integer("chat-games.guess-max", 100));
                answer = String.valueOf(r.nextInt(1, max + 1));
                question = String.valueOf(max);
            }
            case "math" -> {
                int a = r.nextInt(2, 60);
                int b = r.nextInt(2, 60);
                int op = r.nextInt(3);
                answer = String.valueOf(op == 0 ? a + b : op == 1 ? a - b : a * (b % 12 + 1));
                question = op == 0 ? a + " + " + b : op == 1 ? a + " - " + b : a + " x " + (b % 12 + 1);
            }
            case "unscramble" -> {
                String w = word();
                answer = w;
                List<Character> chars = new ArrayList<>();
                for (char c : w.toCharArray()) chars.add(c);
                String s;
                do {
                    Collections.shuffle(chars);
                    StringBuilder sb = new StringBuilder();
                    for (char c : chars) sb.append(c);
                    s = sb.toString();
                } while (s.equals(w) && w.length() > 1);
                question = s;
            }
            default -> {
                answer = word();
                question = answer;
            }
        }
        activeType = type;
        endsAt = System.currentTimeMillis() + Math.max(10, cfg().integer("chat-games.answer-seconds", 60)) * 1000L;
        plugin.messages().broadcast("chatgame-" + type, "question", question,
                "reward", cfg().str("chat-games.reward-text", "$1.000.000"),
                "seconds", cfg().integer("chat-games.answer-seconds", 60));
    }

    private String word() {
        List<String> words = cfg().list("chat-games.words");
        if (words.isEmpty()) words = List.of("generator", "turret", "outpost", "stronghold", "diamond");
        return words.get(ThreadLocalRandom.current().nextInt(words.size())).toLowerCase(Locale.ROOT);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        String a = answer;
        if (a == null) return;
        String msg = PlainTextComponentSerializer.plainText().serialize(event.message()).trim().toLowerCase(Locale.ROOT);
        if (!msg.equals(a)) return;
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> win(p, a));
    }

    private void win(Player p, String a) {
        if (!a.equals(answer)) return;
        answer = null;
        long secs = Math.max(0, (System.currentTimeMillis() - (endsAt - cfg().integer("chat-games.answer-seconds", 60) * 1000L)) / 1000);
        plugin.messages().broadcast("chatgame-won", "player", p.getName(), "answer", a, "seconds", secs,
                "reward", cfg().str("chat-games.reward-text", "$1.000.000"));
        for (String c : cfg().list("chat-games.reward-commands")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), Text.fill(c, "player", p.getName()));
        }
        schedule();
    }

    public String activeType() {
        return activeType;
    }
}
