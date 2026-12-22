// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Tracks each peer's holds and emits edges for the shared 1P keyboard. */
public final class LanInputBridge {
    public enum Command {
        STEER_LEFT, STEER_RIGHT, ACCEL, BRAKE, FIRE, NITRO, DRIFT, RESCUE,
        PAUSE, BACK, DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT, DPAD_OK, LOOK_BACK;

        private static final Map<String, Command> NAMES = new HashMap<>();
        static {
            for (Command command : values()) {
                NAMES.put(command.name().toLowerCase(java.util.Locale.ROOT), command);
            }
            NAMES.put("menu", PAUSE);
        }

        static Command fromWire(String name) { return NAMES.get(name); }
    }

    public interface ConnectionListener {
        void onConnectionsChanged(int count);
    }

    public interface Listener extends ConnectionListener {
        void onInput(Command command, boolean down);
        @Override default void onConnectionsChanged(int count) {}
    }

    private final Listener listener;
    private final Set<ConnectionListener> connectionListeners = new LinkedHashSet<>();
    private final Map<Object, EnumSet<Command>> peers = new HashMap<>();
    private final int[] holds = new int[Command.values().length];
    private boolean closed;

    public LanInputBridge(Listener listener) {
        this.listener = listener;
        connectionListeners.add(listener);
    }

    // Callbacks are serialized with connection changes. UI observers must post to the main thread.
    synchronized void addConnectionListener(ConnectionListener observer) {
        if (!closed && connectionListeners.add(observer)) observer.onConnectionsChanged(peers.size());
    }

    synchronized void removeConnectionListener(ConnectionListener observer) {
        connectionListeners.remove(observer);
    }

    private void broadcastConnectionCount() {
        int count = peers.size();
        for (ConnectionListener observer : new ArrayList<>(connectionListeners)) {
            observer.onConnectionsChanged(count);
        }
    }

    synchronized boolean connect(Object peer) {
        if (closed) return false;
        peers.put(peer, EnumSet.noneOf(Command.class));
        broadcastConnectionCount();
        return true;
    }

    synchronized void input(Object peer, Command command, boolean down) {
        EnumSet<Command> keys = peers.get(peer);
        if (keys == null) return;
        int index = command.ordinal();
        if (down && keys.add(command) && ++holds[index] == 1) {
            listener.onInput(command, true);
        } else if (!down && keys.remove(command) && --holds[index] == 0) {
            listener.onInput(command, false);
        }
    }

    synchronized void release(Object peer) {
        EnumSet<Command> keys = peers.get(peer);
        if (keys == null) return;
        for (Command command : keys.clone()) input(peer, command, false);
    }

    synchronized void disconnect(Object peer) {
        if (!peers.containsKey(peer)) return;
        release(peer);
        peers.remove(peer);
        broadcastConnectionCount();
    }

    synchronized int connectionCount() { return peers.size(); }

    synchronized void close() {
        closed = true;
        for (Object peer : peers.keySet()) release(peer);
        if (!peers.isEmpty()) {
            peers.clear();
            broadcastConnectionCount();
        }
        connectionListeners.clear();
    }
}
