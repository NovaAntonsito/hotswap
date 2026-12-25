package thread;

import net.minecraftforge.fml.common.Mod;

@Mod("thread")
public class Main {
    public Main() {
        Thread thread = new Thread(Main::work, "busy bee");
        thread.setDaemon(true);
        thread.start();
    }

    private static void work() {
        while (true) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                return;
            }
        }
    }
}
