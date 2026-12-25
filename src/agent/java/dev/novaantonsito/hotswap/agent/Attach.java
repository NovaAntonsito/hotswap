package dev.novaantonsito.hotswap.agent;

import com.sun.tools.attach.VirtualMachine;

/** A small process of its own: Java does not let the game attach an agent to itself. */
public final class Attach {
    private Attach() {}

    /** The process of the game and the jar with {@link Agent}. */
    public static void main(String[] args) throws Exception {
        VirtualMachine game = VirtualMachine.attach(args[0]);
        try {
            game.loadAgent(args[1]);
        } finally {
            game.detach();
        }
    }
}
