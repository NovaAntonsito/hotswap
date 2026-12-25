package dev.novaantonsito.hotswap.agent;

import java.lang.instrument.Instrumentation;

/** Keeps what Java hands to an agent. Lives in the system class loader, outside the game. */
public final class Agent {
    public static volatile Instrumentation instrumentation;

    private Agent() {}

    public static void agentmain(String args, Instrumentation given) { instrumentation = given; }
}
