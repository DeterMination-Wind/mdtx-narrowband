package mindustryX.netopt;

import arc.Events;
import arc.func.Cons;
import arc.func.Cons2;
import arc.struct.IntIntMap;
import arc.struct.IntSet;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Nullable;
import arc.util.Time;
import arc.util.io.Streams;
import mindustry.Vars;
import mindustry.game.EventType;
import mindustry.game.Team;
import mindustry.gen.BlockSnapshotCallPacket;
import mindustry.gen.Call;
import mindustry.gen.ClientPlanSnapshotReceivedCallPacket;
import mindustry.gen.EntitySnapshotCallPacket;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.gen.StateSnapshotCallPacket;
import mindustry.net.NetConnection;
import mindustryX.events.SendPacketEvent;
import mindustryX.nativeaccel.NativeAccel;
import mindustryX.nativeaccel.NativeCodec;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Zero-core-patch, hot-loadable / hot-reloadable (`sa reload`) network optimization plugin
 * for standard unmodified MindustryX servers.
 *
 * Modes:
 * - "full"     : Native LZ4-HC6 serializer + Plan/State/Block dedup + V2 collaborative protocol
 * - "lossless" : Native LZ4-HC6 serializer + lossless Plan/Block dedup (no State throttling, no V2)
 * - "v2only"   : Native LZ4-HC6 serializer + V2 collaborative protocol only
 * - "off"      : All optimizations bypassed (passthrough)
 */
public final class NetOptPlugin{
    public static final String VERSION = "1.1.0";
    public static final int PROTOCOL_VERSION = 1;
    public static final String HELLO_TYPE = "v2:hello";
    public static final String ACK_TYPE = "v2:ack";
    public static final String OFF_TYPE = "v2:off";
    public static final String SNAPSHOT_CHANNEL = "v";
    public static final String DEFAULT_CAPS = "delta,soa,quant,dr,batch";
    public static final long KEEPALIVE_INTERVAL_MS = 3000L;
    public static final int MAX_V2_UDP_WIRE_BYTES = 1280;

    private static volatile boolean enabled = false;
    private static volatile String currentMode = "full";
    private static volatile float drThresholdPx = 1.2f;
    private static volatile int baseSyncIntervalMs = 400;

    // Plugin-internal per-connection state (ZERO core patches to NetConnection!)
    private static final ObjectMap<NetConnection, ConnState> connStates = new ObjectMap<>(64);
    private static final NetOptSerializer serializer = new NetOptSerializer();

    // Exact listener references saved for leak-free disable() unregistration
    private static Cons<SendPacketEvent> sendPacketListener;
    private static Cons<EventType.PlayerLeave> playerLeaveListener;
    private static Cons<EventType.WorldLoadEvent> worldLoadListener;
    private static Cons<EventType.ResetEvent> resetListener;
    private static Cons<Object> triggerUpdateListener;
    private static Cons2<Player, String> v2HelloHandler;

    // Global dedup state for StateSnapshot / BlockSnapshot
    private static long lastStateSnapshotMs = 0L;
    private static int lastBlockSnapshotHash = Integer.MIN_VALUE;
    private static long lastBlockSnapshotMs = 0L;

    // Telemetry counters
    private static final AtomicLong suppressedVanillaEntitySnaps = new AtomicLong();
    private static final AtomicLong suppressedPlanSnaps = new AtomicLong();
    private static final AtomicLong suppressedStateSnaps = new AtomicLong();
    private static final AtomicLong suppressedBlockSnaps = new AtomicLong();
    private static final AtomicLong sentV2Frames = new AtomicLong();

    private NetOptPlugin(){
    }

    /** Per-connection plugin state (V2 + PlanPreview dedup + FoW tracking). */
    public static final class ConnState{
        public boolean v2Active = false;
        public long lastSyncMs = 0L;
        public long lastSentFrameMs = 0L;
        public int syncTick = 0;

        // FoW tracking (P0-1)
        public final IntSet fogVisibleUnitIds = new IntSet(128);
        public final IntIntMap fogHiddenRetries = new IntIntMap(64);
        public @Nullable Team lastTeam = null;
        public int fogSwitchHiddenRetries = 0;

        // Static fallback dirty hash (P1-3)
        public final IntIntMap staticFallbackHashes = new IntIntMap(64);
        public final V2DeadReckoning.ConnectionPredictor predictor = new V2DeadReckoning.ConnectionPredictor();

        // PlanPreview dedup state (per target player id -> last hash / empty repeats)
        public final IntIntMap lastPlanHash = new IntIntMap(16);
        public final IntIntMap emptyPlanRepeats = new IntIntMap(16);

        public void resetV2(){
            lastSyncMs = 0L;
            lastSentFrameMs = 0L;
            syncTick = 0;
            fogVisibleUnitIds.clear();
            fogHiddenRetries.clear();
            lastTeam = null;
            fogSwitchHiddenRetries = 0;
            staticFallbackHashes.clear();
            predictor.clear();
        }
    }

    // =========================================================================
    // Public Lifecycle API (called by netopt.kts)
    // =========================================================================

    public static synchronized void enable(){
        if(enabled) return;

        // 1. Load C++20 native liblz4 (unique temp path per ClassLoader; graceful fallback to pure Java)
        NativeAccel.init();

        // 2. Hot-swap ArcNetProvider serializer (saves originalSerializer for restore)
        serializer.install();

        // 3. Register exact-reference event listeners & v2:hello handler
        sendPacketListener = NetOptPlugin::onSendPacket;
        Events.on(SendPacketEvent.class, sendPacketListener);

        playerLeaveListener = e -> {
            if(e != null && e.player != null && e.player.con != null){
                connStates.remove(e.player.con);
            }
        };
        Events.on(EventType.PlayerLeave.class, playerLeaveListener);

        worldLoadListener = e -> resetAllStates();
        Events.on(EventType.WorldLoadEvent.class, worldLoadListener);

        resetListener = e -> resetAllStates();
        Events.on(EventType.ResetEvent.class, resetListener);

        triggerUpdateListener = o -> syncV2Connections();
        registerTriggerListener(EventType.Trigger.update, triggerUpdateListener);

        v2HelloHandler = NetOptPlugin::onV2Hello;
        if(Vars.netServer != null){
            Vars.netServer.addPacketHandler(HELLO_TYPE, v2HelloHandler);
        }

        enabled = true;
        Log.info("[MDTX-NetOpt] Enabled v@ (mode=@, native=@, serializerHooked=@)",
            VERSION, currentMode, NativeAccel.isAvailable(), serializer.isInstalled());
    }

    public static synchronized void disable(){
        if(!enabled) return;
        enabled = false;

        // 1. Notify all active V2 clients ("v2:off") + send 1 empty EntitySnapshotCallPacket so zero clients timeout/disconnect!
        try{
            for(ObjectMap.Entry<NetConnection, ConnState> entry : connStates.entries()){
                NetConnection con = entry.key;
                ConnState st = entry.value;
                if(st != null && st.v2Active && con != null && con.isConnected()){
                    try{
                        Call.clientPacketReliable(con, OFF_TYPE, "unload");
                        EntitySnapshotCallPacket keepalive = new EntitySnapshotCallPacket();
                        keepalive.amount = 0;
                        keepalive.data = Streams.emptyBytes;
                        con.send(keepalive, false);
                    }catch(Throwable ignored){
                    }
                    st.v2Active = false;
                }
            }
        }catch(Throwable ignored){
        }

        // 2. Unregister ALL event listeners & "v2:hello" handler (zero ClassLoader leak!)
        if(sendPacketListener != null){
            Events.remove(SendPacketEvent.class, sendPacketListener);
            sendPacketListener = null;
        }
        if(playerLeaveListener != null){
            Events.remove(EventType.PlayerLeave.class, playerLeaveListener);
            playerLeaveListener = null;
        }
        if(worldLoadListener != null){
            Events.remove(EventType.WorldLoadEvent.class, worldLoadListener);
            worldLoadListener = null;
        }
        if(resetListener != null){
            Events.remove(EventType.ResetEvent.class, resetListener);
            resetListener = null;
        }
        if(triggerUpdateListener != null){
            unregisterTriggerListener(EventType.Trigger.update, triggerUpdateListener);
            triggerUpdateListener = null;
        }
        if(v2HelloHandler != null && Vars.netServer != null){
            try{
                Vars.netServer.getPacketHandlers(HELLO_TYPE).remove(v2HelloHandler);
            }catch(Throwable ignored){
            }
            v2HelloHandler = null;
        }

        // 3. Atomically restore original ArcNetProvider PacketSerializer
        serializer.restore();

        // 4. Clear all plugin state maps & clean up extracted native temp file
        connStates.clear();
        V2DeadReckoning.resetClientState();
        NativeCodec.clearThreadLocal();
        NativeAccel.unload();

        lastStateSnapshotMs = 0L;
        lastBlockSnapshotHash = Integer.MIN_VALUE;
        lastBlockSnapshotMs = 0L;

        Log.info("[MDTX-NetOpt] Disabled cleanly (serializer restored, all listeners & temp native lib cleaned).");
    }

    public static synchronized void setMode(String mode){
        if(mode == null) return;
        String m = mode.trim().toLowerCase(Locale.ROOT);
        if(!m.equals("full") && !m.equals("lossless") && !m.equals("v2only") && !m.equals("off")){
            throw new IllegalArgumentException("Unknown mode '" + mode + "'. Valid: full | lossless | v2only | off");
        }
        String prev = currentMode;
        currentMode = m;
        // If switching out of a V2-enabled mode, gracefully return active V2 clients to vanilla sync
        if(("full".equals(prev) || "v2only".equals(prev)) && !("full".equals(m) || "v2only".equals(m))){
            for(ObjectMap.Entry<NetConnection, ConnState> entry : connStates.entries()){
                NetConnection con = entry.key;
                ConnState st = entry.value;
                if(st != null && st.v2Active){
                    st.v2Active = false;
                    st.resetV2();
                    if(con != null && con.isConnected()){
                        try{
                            Call.clientPacketReliable(con, OFF_TYPE, "mode=" + m);
                        }catch(Throwable ignored){
                        }
                    }
                }
            }
        }
        Log.info("[MDTX-NetOpt] Mode switched: @ -> @", prev, m);
    }

    public static String status(){
        int v2Clients = 0;
        for(ConnState st : connStates.values()){
            if(st != null && st.v2Active) v2Clients++;
        }
        return String.format(
            "MDTX-NetOpt v%s | enabled=%s | mode=%s | native=%s | serializerHooked=%s | v2Clients=%d | " +
            "v2Frames=%d | lz4HC=%d | rawFallback=%d | javaFallback=%d | " +
            "saved(entity=%d, plan=%d, state=%d, block=%d)",
            VERSION, enabled, currentMode, NativeAccel.isAvailable(), serializer.isInstalled(), v2Clients,
            sentV2Frames.get(), serializer.nativeCompressedPackets.get(),
            serializer.fallbackUncompressedPackets.get(), serializer.javaFallbackPackets.get(),
            suppressedVanillaEntitySnaps.get(), suppressedPlanSnaps.get(),
            suppressedStateSnaps.get(), suppressedBlockSnaps.get()
        );
    }

    public static NetOptSerializer getSerializer(){
        return serializer;
    }

    public static boolean isEnabled(){
        return enabled;
    }

    public static String getMode(){
        return currentMode;
    }

    public static int trackedConnectionCount(){
        return connStates.size;
    }

    // =========================================================================
    // Packet Interception & V2 Sync Loop
    // =========================================================================

    private static boolean isV2ModeActive(){
        return enabled && ("full".equals(currentMode) || "v2only".equals(currentMode));
    }

    private static boolean isVanillaOptActive(){
        return enabled && ("full".equals(currentMode) || "lossless".equals(currentMode));
    }

    private static ConnState getOrCreateState(NetConnection con){
        ConnState st = connStates.get(con);
        if(st == null){
            st = new ConnState();
            connStates.put(con, st);
        }
        return st;
    }

    private static void resetAllStates(){
        for(ConnState st : connStates.values()){
            if(st != null){
                st.resetV2();
                st.lastPlanHash.clear();
                st.emptyPlanRepeats.clear();
            }
        }
        lastStateSnapshotMs = 0L;
        lastBlockSnapshotHash = Integer.MIN_VALUE;
        lastBlockSnapshotMs = 0L;
    }

    private static void onV2Hello(Player player, String payload){
        if(!isV2ModeActive() || player == null || player.con == null || !player.con.isConnected() || payload == null) return;
        if(!payload.contains("ver=1") && !payload.contains("\"ver\":1")) return;

        ConnState st = getOrCreateState(player.con);
        st.resetV2();
        st.v2Active = true;
        st.lastSentFrameMs = Time.millis();
        st.lastTeam = player.team();

        Call.clientPacketReliable(player.con, ACK_TYPE, "ver=" + PROTOCOL_VERSION + ",mode=d1,caps=" + DEFAULT_CAPS);
        Log.debug("[MDTX-NetOpt] V2 activated for @ (@)", player.plainName(), player.con.address);
    }

    private static void onSendPacket(SendPacketEvent event){
        if(!enabled || "off".equals(currentMode) || event == null || event.isCancelled || event.packet == null) return;
        Object pkt = event.packet;

        // 1. Suppress duplicate vanilla EntitySnapshotCallPacket for V2-active connections
        if(pkt instanceof EntitySnapshotCallPacket && event.con != null && isV2ModeActive()){
            ConnState st = connStates.get(event.con);
            if(st != null && st.v2Active){
                event.isCancelled = true;
                suppressedVanillaEntitySnaps.incrementAndGet();
                return;
            }
        }

        if(!isVanillaOptActive()) return;

        // 2. PlanPreview dedup (empty/duplicate plans suppressed after 3 empty clear cycles)
        if(pkt instanceof ClientPlanSnapshotReceivedCallPacket planPkt && event.con != null){
            ConnState st = getOrCreateState(event.con);
            int key = planPkt.player != null ? planPkt.player.id() : -1;
            int hash = (planPkt.plans == null || planPkt.plans.isEmpty()) ? 0 : planPkt.plans.hashCode();
            if(hash == 0){
                int rep = st.emptyPlanRepeats.get(key, 0);
                if(rep >= 3){
                    event.isCancelled = true;
                    suppressedPlanSnaps.incrementAndGet();
                    return;
                }
                st.emptyPlanRepeats.put(key, rep + 1);
                st.lastPlanHash.put(key, 0);
            }else{
                st.emptyPlanRepeats.put(key, 0);
                int prev = st.lastPlanHash.get(key, Integer.MIN_VALUE);
                if(prev == hash){
                    event.isCancelled = true;
                    suppressedPlanSnaps.incrementAndGet();
                    return;
                }
                st.lastPlanHash.put(key, hash);
            }
            return;
        }

        // 3. StateSnapshot adaptive dedup (full mode: 2000ms paused / 500ms running)
        if(pkt instanceof StateSnapshotCallPacket && "full".equals(currentMode) && event.con == null){
            long now = Time.millis();
            long minInterval = (Vars.state != null && Vars.state.isPaused()) ? 2000L : 500L;
            if(lastStateSnapshotMs > 0L && (now - lastStateSnapshotMs) < minInterval){
                event.isCancelled = true;
                suppressedStateSnaps.incrementAndGet();
                return;
            }
            lastStateSnapshotMs = now;
            return;
        }

        // 4. BlockSnapshot dirty-hash filter (4s safety refresh)
        if(pkt instanceof BlockSnapshotCallPacket blkPkt && event.con == null){
            long now = Time.millis();
            int h = blkPkt.data != null ? Arrays.hashCode(blkPkt.data) : 0;
            if(h == lastBlockSnapshotHash && (now - lastBlockSnapshotMs) < 4000L){
                event.isCancelled = true;
                suppressedBlockSnaps.incrementAndGet();
                return;
            }
            lastBlockSnapshotHash = h;
            lastBlockSnapshotMs = now;
        }
    }

    private static void syncV2Connections(){
        if(!isV2ModeActive() || Groups.player == null || connStates.isEmpty()) return;

        long now = Time.millis();
        for(Player player : Groups.player){
            if(player == null || player.isLocal() || player.con == null
                || !player.con.hasConnected || !player.con.isConnected()) continue;

            ConnState st = connStates.get(player.con);
            if(st == null || !st.v2Active) continue;

            if(now - st.lastSyncMs < baseSyncIntervalMs) continue;
            st.lastSyncMs = now;
            st.syncTick++;

            try{
                boolean needKeepalive = (now - st.lastSentFrameMs) >= KEEPALIVE_INTERVAL_MS;
                List<byte[]> frames = V2EntityCodec.encodeSnapshotsForConnection(
                    player, st, now, drThresholdPx, needKeepalive, false, MAX_V2_UDP_WIRE_BYTES);
                if(frames != null && !frames.isEmpty()){
                    st.lastSentFrameMs = now;
                    for(int i = 0; i < frames.size(); i++){
                        Call.clientBinaryPacketUnreliable(player.con, SNAPSHOT_CHANNEL, frames.get(i));
                        sentV2Frames.incrementAndGet();
                    }
                }
            }catch(Throwable t){
                Log.err("[MDTX-NetOpt] V2 sync error for " + player.con.address + ", falling back to vanilla.", t);
                st.v2Active = false;
                st.resetV2();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void registerTriggerListener(Object trigger, Cons<Object> listener){
        try{
            Field f = Events.class.getDeclaredField("events");
            f.setAccessible(true);
            ObjectMap<Object, Seq<Cons<?>>> map = (ObjectMap<Object, Seq<Cons<?>>>)f.get(null);
            map.get(trigger, () -> new Seq<>(Cons.class)).add(listener);
        }catch(Throwable t){
            Log.warn("[MDTX-NetOpt] Could not register Trigger.update listener: @", t.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static void unregisterTriggerListener(Object trigger, Cons<Object> listener){
        try{
            Field f = Events.class.getDeclaredField("events");
            f.setAccessible(true);
            ObjectMap<Object, Seq<Cons<?>>> map = (ObjectMap<Object, Seq<Cons<?>>>)f.get(null);
            Seq<Cons<?>> seq = map.get(trigger);
            if(seq != null) seq.remove(listener, true);
        }catch(Throwable ignored){
        }
    }
}
