package com.dex.genevents.event;

import com.dex.gencore.util.Text;
import net.kyori.adventure.title.Title;
import org.bukkit.entity.Player;

import java.time.Duration;

/**
 * Zone titles (owner 29/11/2026): Cứ Điểm / Phòng Kho Báu "Đang chiếm" / "TRANH CHẤP", KOTH holder. A live title is
 * sent again while the player stays in the zone (no fade-in, so it never flickers) and fades out soon after he leaves.
 * An empty text in gui.yml = that line is not shown; both empty = no title.
 */
final class Titles {

    private Titles() {
    }

    /** A title kept up while it is re-sent (every 10 - 20 ticks). */
    static void live(Player p, String title, String sub) {
        show(p, title, sub, Duration.ZERO, Duration.ofMillis(1600), Duration.ofMillis(250));
    }

    /** A one-off title (Chiếm thành công). */
    static void once(Player p, String title, String sub) {
        show(p, title, sub, Duration.ofMillis(250), Duration.ofMillis(3000), Duration.ofMillis(750));
    }

    private static void show(Player p, String title, String sub, Duration in, Duration stay, Duration out) {
        if ((title == null || title.isBlank()) && (sub == null || sub.isBlank())) return;
        p.showTitle(Title.title(Text.color(title == null ? "" : title), Text.color(sub == null ? "" : sub),
                Title.Times.times(in, stay, out)));
    }
}
