package net.ccbluex.liquidbounce.cef.jcef;

import sun.misc.Signal;

public final class ShutdownSignals {

    private ShutdownSignals() {
    }

    public static void install() {
        for (String name : new String[]{"TERM", "INT"}) {
            try {
                Signal.handle(new Signal(name), signal -> Runtime.getRuntime().exit(128 + signal.getNumber()));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }
}
