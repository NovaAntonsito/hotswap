package mixed;

import java.util.function.ToIntFunction;
import mixed.mixin.LivingAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Inventory;

/** What the mixins did, as the mod itself sees it. */
public class Report {
    static volatile String mark;
    static volatile int ticks, anonymous;
    public final String name;
    public int times;

    public Report(String name) { this.name = name; }

    public void count() { times++; }

    public static void tick(String mark, int ticks) {
        Report.mark = mark;
        Report.ticks = ticks;
    }

    public static void anonymous(int ticks) { anonymous = ticks; }

    /** On the render thread, some ticks after {@link Mixed#send}. */
    public static String read() {
        Inventory inventory = Minecraft.getInstance().player.getInventory();
        Object object = inventory;
        if (!(object instanceof Backpack backpack)) return "not a Backpack";
        backpack.mixed$add("x");
        ToIntFunction<Backpack> count = Backpack::mixed$count;
        LivingAccess living = (LivingAccess) Minecraft.getInstance().player;
        living.mixed$setLastHurt(4.5F);
        return mark + (ticks > 3 ? " ticks" : " still") + (anonymous > 3 ? " anonymous" : " none") + " " + backpack.mixed$name() + ":" + (count.applyAsInt(backpack) > 1)
                + " " + living.mixed$getLastHurt() + ":" + living.mixed$jump() + " " + Mixed.answer + " " + Mixed.reloaded;
    }
}
