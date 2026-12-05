package mindustryX.features.net;

import mindustryX.features.net.v2.V2Protocol;

import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import mindustry.ai.types.*;
import mindustry.entities.abilities.*;
import mindustry.entities.units.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.net.*;
import mindustry.world.blocks.payloads.*;

import java.io.*;

import static mindustry.Vars.*;

/**
 * Optimizes {@code entitySnapshot} and FoW {@code hiddenSnapshot} (L2a + L3a + S1 + S2):
 * <ul>
 *   <li>L2 single-frame shared entity byte pool (each entity serialized at most once per cycle).</li>
 *   <li>L3 64-bit FNV-1a dirty detection + trailing confirmation & long-silence double-frame wakeup
 *       ({@code forcedFollowupFrames} + per-connection {@code pendingSettleIds}) + {@link Fire}/{@link Puddle}
 *       100% exemption + round-robin fallback + 3-second empty heartbeat {@code EntitySnapshotCallPacket((short)0, Streams.emptyBytes)}.</li>
 *   <li>S1 unit micro-jitter deadband filtering (disabled when shooting or player-controlled;
 *       immediate bypass on discrete field changes including payloads, critical HP transitions, or controller/team switches).</li>
 *   <li>S2 3-tier AOI frequency scaling (Tier 0: viewport + margin 1x; Tier 1: 2x viewport 1/2x;
 *       Tier 2: far 1/5x; {@code viewWidth <= 0} always Tier 0; own player/unit always Tier 0;
 *       never uses {@code hiddenSnapshot} to delete units outside FoW).</li>
 *   <li>Cold-start full sync on {@code connectConfirm} (including {@code /sync}) and team switch,
 *       plus FoW team-switch 3-cycle hidden snapshot flush.</li>
 *   <li>FoW {@code hiddenSnapshot} edge-triggered + 3-cycle redundant resend + max 280 IDs per packet chunking.</li>
 * </ul>
 */
public class EntitySyncOptimizer{
    private static final long HEARTBEAT_INTERVAL_MS = 3000L;
    private static final float DEADBAND_VEL = 0.05f;
    private static final float DEADBAND_ELEV = 0.02f;
    private static final float DEADBAND_HP_RATIO = 0.005f;

    /** L2 shared serialization slab per cycle. */
    private final ReusableByteOutStream slab = new ReusableByteOutStream(65536);
    private final DataOutputStream slabData = new DataOutputStream(slab);
    private final Writes slabWrites = new Writes(slabData);

    /** Current frame entries (sequential list + O(1) id lookup). */
    private final Seq<EntityFrameEntry> frameList = new Seq<>(false, 256);
    private final IntMap<EntityFrameEntry> frameEntries = new IntMap<>();
    private final Seq<EntityFrameEntry> entryPool = new Seq<>(false, 256);

    /** Cross-cycle entity dirty/deadband cache. */
    private final IntMap<EntityCachedState> entityCache = new IntMap<>();
    private final IntSeq staleIds = new IntSeq(false, 64);

    /** Per-team FoW visibility state (used only when state.rules.fog == true). */
    private final IntMap<TeamFogState> teamFogStates = new IntMap<>();

    /** Reusable collections for sending. */
    private final SnapshotPacker packer = new SnapshotPacker();
    private final Seq<NetConnection> normalCons = new Seq<>(false);
    private final Seq<NetConnection> fullSyncCons = new Seq<>(false);
    private final Seq<NetConnection> teamCons = new Seq<>(false);
    private final Seq<NetConnection> heartbeatCons = new Seq<>(false);
    private final Seq<Player> teamPlayers = new Seq<>(false);
    private final IntSeq hiddenPending = new IntSeq(false, 280);

    private int cycleCounter = 0;

    private static final class EntityFrameEntry{
        Syncc entity;
        int id;
        int offset;
        int length;
        long hash64;
        boolean isDirty;
        boolean forceImmediate;
        boolean posOrRotChanged;
        boolean isFollowupFrame;
        boolean isFireOrPuddle;
        boolean isPlayer;
        boolean hasPos;
        float x, y;
    }

    private static final class EntityCachedState{
        long lastHash64;
        byte forcedFollowupFrames;
        int lastSentCycle;

        // S1 unit deadband snapshot
        boolean hasUnitSnapshot;
        float x, y, rotation, health, maxHealth, shield, vx, vy, elevation;
        long discreteHash64;
        boolean wasShooting;
    }

    public static final class ConnSyncState{
        public boolean needsFullEntitySync = true;
        public @Nullable Team lastSyncedTeam = null;
        public long lastEntitySnapshotSentMs = Time.millis();
        public final IntIntMap entityLastSentCycle = new IntIntMap();
        /** P1-1 / R2-P1-1: Per-connection entities requiring a one-shot settle frame when movement stops. */
        public final IntSet pendingSettleIds = new IntSet();
        /** R2-P1-1: Per-connection entities requiring a one-shot long-silence wakeup second frame. */
        public final IntSet pendingWakeupIds = new IntSet();
        /** P1-2: Remaining cycles to flush all currently FoW-hidden entity IDs to this connection after a team switch. */
        public int fogSwitchHiddenRetries = 0;
    }

    private static final class TeamFogState{
        final IntSet visibleUnitIds = new IntSet();
        final IntIntMap hiddenRetryCounts = new IntIntMap();
        /** P0-1: Hidden -> Visible edge retries (2 consecutive cycles) so newly revealed idle units appear immediately. */
        final IntIntMap newlyVisibleRetries = new IntIntMap();
    }

    public static ConnSyncState getConnState(NetConnection con){
        if(con.bwSyncState instanceof ConnSyncState state){
            return state;
        }
        ConnSyncState state = new ConnSyncState();
        con.bwSyncState = state;
        return state;
    }

    /**
     * Marks a connection as requiring a full visible entity snapshot on the next sync cycle.
     * Must be called in {@code NetServer.connectConfirm} BEFORE the {@code hasConnected} early return
     * so both fresh joins and {@code /sync} trigger cold-start full sync.
     */
    public void markNeedsFullSync(@Nullable NetConnection con){
        if(con == null) return;
        ConnSyncState st = getConnState(con);
        st.needsFullEntitySync = true;
        st.lastEntitySnapshotSentMs = Time.millis();
        st.entityLastSentCycle.clear();
        st.pendingSettleIds.clear();
        st.pendingWakeupIds.clear();
    }

    public void syncEntities() throws IOException{
        cycleCounter++;
        int cycle = cycleCounter;

        // Phase 1: Serialize every entity in Groups.sync at most once into the L2 shared slab
        // and evaluate dirty / deadband / trailing-frame / round-robin status.
        recycleFrameEntries();
        slab.reset();

        boolean deadbandEnabled = BandwidthConfig.isEntityDeadbandEnabled();
        float epsPos = BandwidthConfig.getEntityDeadbandPos();
        float epsRot = BandwidthConfig.getEntityDeadbandRot();
        int roundRobinDivisor = BandwidthConfig.getEntityRoundRobinDivisor();

        for(Syncc entity : Groups.sync){
            int offset = slab.size();
            slabData.writeInt(entity.id());
            slabData.writeByte(entity.classId() & 0xFF);
            entity.beforeWrite();
            entity.writeSync(slabWrites);
            slabData.flush();
            int length = slab.size() - offset;

            long hash64 = SnapshotPacker.fnv1a64(slab.getBytes(), offset, length);

            EntityFrameEntry entry = obtainEntry();
            entry.entity = entity;
            entry.id = entity.id();
            entry.offset = offset;
            entry.length = length;
            entry.hash64 = hash64;
            entry.posOrRotChanged = false;
            entry.isFollowupFrame = false;
            entry.isFireOrPuddle = (entity instanceof Fire || entity instanceof Puddle);
            entry.isPlayer = (entity instanceof Player);
            if(entity instanceof Posc pos){
                entry.hasPos = true;
                entry.x = pos.x();
                entry.y = pos.y();
            }else{
                entry.hasPos = false;
                entry.x = 0f;
                entry.y = 0f;
            }

            evaluateDirtyState(entry, entity, cycle, deadbandEnabled, epsPos, epsRot, roundRobinDivisor);

            frameList.add(entry);
            frameEntries.put(entry.id, entry);
        }

        // Phase 2: Periodically clean up dead/removed entities from entityCache to prevent memory leaks.
        if(cycle % 10 == 0 && entityCache.size > 0){
            pruneDeadEntitiesFromCache();
        }

        // Phase 3: Dispatch snapshots according to FoW and AOI mode.
        int maxUdpPayload = BandwidthConfig.getSnapshotMaxUdpPayload();
        int maxUncompressed = BandwidthConfig.getSnapshotMaxUncompressedSize();
        boolean dynamicMtu = BandwidthConfig.isSnapshotDynamicMtuCheck();
        boolean fog = state.rules.fog;
        boolean aoiEnabled = BandwidthConfig.isEntityAoiEnabled();

        if(!fog && !aoiEnabled){
            dispatchBroadcastMode(maxUdpPayload, maxUncompressed, dynamicMtu);
        }else{
            dispatchPerPlayerOrFogMode(cycle, fog, aoiEnabled, maxUdpPayload, maxUncompressed, dynamicMtu);
        }

        // Phase 4: 3-second empty heartbeat keepalive to prevent 20-second client timeout.
        sendEmptyHeartbeats();

        // Release entity references from current frame list until next cycle.
        recycleFrameEntries();
    }

    private void evaluateDirtyState(
        EntityFrameEntry entry,
        Syncc entity,
        int cycle,
        boolean deadbandEnabled,
        float epsPos,
        float epsRot,
        int roundRobinDivisor
    ){
        int id = entry.id;
        long hash64 = entry.hash64;
        EntityCachedState cached = entityCache.get(id);

        if(entry.isFireOrPuddle){
            // Hard Constraint 4.3: Fire and Puddle are 100% exempt from dirty/deadband filtering.
            entry.isDirty = true;
            entry.forceImmediate = true;
            if(cached == null){
                cached = new EntityCachedState();
                entityCache.put(id, cached);
            }
            cached.lastHash64 = hash64;
            cached.lastSentCycle = cycle;
            cached.forcedFollowupFrames = 0;
            return;
        }

        if(cached == null){
            // Brand new entity: immediate Tier 0 send + trailing frame.
            cached = new EntityCachedState();
            entityCache.put(id, cached);
            entry.isDirty = true;
            entry.forceImmediate = true;
            entry.posOrRotChanged = true;
            cached.lastHash64 = hash64;
            cached.lastSentCycle = cycle;
            cached.forcedFollowupFrames = 1;
            if(entity instanceof Unit u){
                captureUnitSnapshot(cached, u, computeUnitDiscreteHash(u));
            }
            return;
        }

        boolean isDirty = false;
        boolean forceImmediate = false;
        boolean posOrRotChanged = false;
        long discreteHash = 0L;

        if(entity instanceof Unit u && deadbandEnabled){
            discreteHash = computeUnitDiscreteHash(u);
            boolean shootingNow = u.isShooting();
            boolean shootingToggled = (shootingNow != cached.wasShooting);
            boolean discreteChanged = !cached.hasUnitSnapshot || (discreteHash != cached.discreteHash64);
            boolean criticalHp = u.dead
                || u.health <= 0f
                || (cached.hasUnitSnapshot && cached.health >= cached.maxHealth && u.health < u.maxHealth)
                || (cached.hasUnitSnapshot && u.health >= u.maxHealth && cached.health < cached.maxHealth)
                || (u.health < u.maxHealth * 0.1f && (!cached.hasUnitSnapshot || u.health != cached.health));

            if(discreteChanged || shootingToggled || criticalHp){
                isDirty = true;
                forceImmediate = true;
                posOrRotChanged = true;
            }else if(shootingNow || u.isPlayer()){
                // Disable deadband completely while shooting or player-controlled.
                if(hash64 != cached.lastHash64){
                    isDirty = true;
                    forceImmediate = true;
                    posOrRotChanged = !cached.hasUnitSnapshot
                        || u.x != cached.x
                        || u.y != cached.y
                        || u.rotation != cached.rotation;
                }
            }else if(hash64 != cached.lastHash64){
                // Apply S1 micro-jitter deadband thresholds.
                float hpEps = Math.max(0.1f, u.maxHealth * DEADBAND_HP_RATIO);
                boolean posChanged = Math.abs(u.x - cached.x) >= epsPos || Math.abs(u.y - cached.y) >= epsPos;
                boolean rotChanged = Angles.angleDist(u.rotation, cached.rotation) >= epsRot;
                boolean hpChanged = Math.abs(u.health - cached.health) >= hpEps
                    || Math.abs(u.shield - cached.shield) >= hpEps;
                boolean velChanged = Math.abs(u.vel.x - cached.vx) >= DEADBAND_VEL
                    || Math.abs(u.vel.y - cached.vy) >= DEADBAND_VEL;
                boolean elevChanged = Math.abs(u.elevation - cached.elevation) >= DEADBAND_ELEV;

                if(posChanged || rotChanged || hpChanged || velChanged || elevChanged){
                    isDirty = true;
                    posOrRotChanged = posChanged || rotChanged;
                }
            }
        }else{
            // Non-unit (Player, WorldLabel, etc.) or deadband disabled: exact hash comparison.
            if(hash64 != cached.lastHash64){
                isDirty = true;
                posOrRotChanged = true;
                if(entry.isPlayer){
                    forceImmediate = true;
                }
            }
        }

        // Trailing confirmation frame & long-silence double-frame wakeup state machine (Hard Constraint 4.2).
        if(isDirty){
            boolean longSilenceWakeup = (cycle - cached.lastSentCycle) > 2;
            if(longSilenceWakeup || posOrRotChanged){
                cached.forcedFollowupFrames = 1;
            }
            cached.lastHash64 = hash64;
            cached.lastSentCycle = cycle;
            if(entity instanceof Unit u){
                captureUnitSnapshot(cached, u, deadbandEnabled ? discreteHash : computeUnitDiscreteHash(u));
            }
        }else if(cached.forcedFollowupFrames > 0){
            isDirty = true;
            entry.isFollowupFrame = true;
            cached.forcedFollowupFrames--;
            cached.lastSentCycle = cycle;
            cached.lastHash64 = hash64;
            if(entity instanceof Unit u){
                captureUnitSnapshot(cached, u, deadbandEnabled ? discreteHash : computeUnitDiscreteHash(u));
            }
        }else if(Math.floorMod(id + cycle, roundRobinDivisor) == 0){
            // Periodic ~2.5%-3% round-robin fallback refresh against UDP packet loss.
            isDirty = true;
            cached.lastSentCycle = cycle;
            cached.lastHash64 = hash64;
            if(entity instanceof Unit u){
                captureUnitSnapshot(cached, u, deadbandEnabled ? discreteHash : computeUnitDiscreteHash(u));
            }
        }

        entry.isDirty = isDirty;
        entry.forceImmediate = forceImmediate;
        entry.posOrRotChanged = posOrRotChanged;
    }

    /** Mode A: Non-FoW and AOI disabled — single broadcast compression for all synced clients. */
    private void dispatchBroadcastMode(int maxUdpPayload, int maxUncompressed, boolean dynamicMtu){
        normalCons.clear();
        fullSyncCons.clear();

        for(Player p : Groups.player){
            if(p.isLocal() || p.con == null || !p.con.hasConnected || !p.con.isConnected() || V2Protocol.isV2Active(p.con)) continue;
            ConnSyncState st = getConnState(p.con);
            if(st.lastSyncedTeam != p.team()){
                st.lastSyncedTeam = p.team();
                st.needsFullEntitySync = true;
            }
            if(st.needsFullEntitySync){
                fullSyncCons.add(p.con);
            }else{
                normalCons.add(p.con);
            }
        }

        byte[] slabBytes = slab.getBytes();
        long now = Time.millis();

        // 1. Multicast dirty entities to all normal connected clients (compressed once).
        if(!normalCons.isEmpty()){
            final boolean[] anySent = {false};
            packer.begin(maxUdpPayload, maxUncompressed, 0, dynamicMtu, (amount, data) -> {
                anySent[0] = true;
                sendEntityPacket(normalCons, amount, data);
            });
            for(int i = 0, n = frameList.size; i < n; i++){
                EntityFrameEntry e = frameList.get(i);
                if(e.isDirty){
                    packer.append(slabBytes, e.offset, e.length);
                }
            }
            packer.flush();
            if(anySent[0]){
                for(int i = 0; i < normalCons.size; i++){
                    getConnState(normalCons.get(i)).lastEntitySnapshotSentMs = now;
                }
            }
        }

        // 2. Cold-start full sync for newly joined / /sync / team-switched clients.
        if(!fullSyncCons.isEmpty()){
            final boolean[] anySent = {false};
            packer.begin(maxUdpPayload, maxUncompressed, 0, dynamicMtu, (amount, data) -> {
                anySent[0] = true;
                sendEntityPacket(fullSyncCons, amount, data);
            });
            for(int i = 0, n = frameList.size; i < n; i++){
                EntityFrameEntry e = frameList.get(i);
                packer.append(slabBytes, e.offset, e.length);
            }
            packer.flush();
            for(int i = 0; i < fullSyncCons.size; i++){
                ConnSyncState st = getConnState(fullSyncCons.get(i));
                st.needsFullEntitySync = false;
                if(anySent[0]){
                    st.lastEntitySnapshotSentMs = now;
                }
            }
        }

        normalCons.clear();
        fullSyncCons.clear();
    }

    /** Mode B: FoW enabled and/or S2 3-tier AOI enabled. */
    private void dispatchPerPlayerOrFogMode(
        int cycle,
        boolean fog,
        boolean aoiEnabled,
        int maxUdpPayload,
        int maxUncompressed,
        boolean dynamicMtu
    ){
        byte[] slabBytes = slab.getBytes();
        float marginWorld = BandwidthConfig.getEntityAoiMarginTiles() * tilesize;
        int midDivisor = BandwidthConfig.getEntityAoiMidDivisor();
        int farDivisor = BandwidthConfig.getEntityAoiFarDivisor();
        int maxHiddenIds = BandwidthConfig.getHiddenSnapshotMaxIds();
        long now = Time.millis();

        // Step 1: If FoW is enabled, update per-team fog state & send chunked edge-triggered hiddenSnapshot.
        if(fog){
            for(Team team : Team.all){
                teamPlayers.selectFrom(team.data().players, p -> !p.isLocal() && p.con != null && p.con.hasConnected && p.con.isConnected() && !V2Protocol.isV2Active(p.con));
                if(teamPlayers.isEmpty()) continue;

                teamCons.clear();
                for(int i = 0; i < teamPlayers.size; i++){
                    teamCons.add(teamPlayers.get(i).con);
                }

                updateAndSendTeamFogHidden(team, teamCons, maxHiddenIds);
            }
            teamPlayers.clear();
            teamCons.clear();
        }

        // Step 2: Per-player AOI / FoW filtered snapshot assembly from the shared L2 slab.
        for(Player p : Groups.player){
            if(p.isLocal() || p.con == null || !p.con.hasConnected || !p.con.isConnected() || V2Protocol.isV2Active(p.con)) continue;

            NetConnection con = p.con;
            ConnSyncState st = getConnState(con);

            if(st.lastSyncedTeam != p.team()){
                // P1-2: In FoW mode, flush currently hidden entities for the new team over 3 cycles to clear old-team ghosts.
                if(fog && st.lastSyncedTeam != null){
                    st.fogSwitchHiddenRetries = 3;
                }
                st.lastSyncedTeam = p.team();
                st.needsFullEntitySync = true;
                st.entityLastSentCycle.clear();
                st.pendingSettleIds.clear();
                st.pendingWakeupIds.clear();
            }

            // Periodically prune dead entity IDs from per-connection AOI / settle / wakeup tracking structures.
            if(cycle % 50 == 0){
                if(aoiEnabled && st.entityLastSentCycle.size > 0){
                    pruneDeadIdsFromIntIntMap(st.entityLastSentCycle);
                }
                if(st.pendingSettleIds.size > 0){
                    pruneDeadIdsFromIntSet(st.pendingSettleIds);
                }
                if(st.pendingWakeupIds.size > 0){
                    pruneDeadIdsFromIntSet(st.pendingWakeupIds);
                }
            }

            boolean fullSync = st.needsFullEntitySync;
            boolean hasValidView = con.viewWidth > 0f && con.viewHeight > 0f;
            float viewX = con.viewX;
            float viewY = con.viewY;
            float halfW = con.viewWidth * 0.5f;
            float halfH = con.viewHeight * 0.5f;
            float fullW = con.viewWidth;
            float fullH = con.viewHeight;
            Team playerTeam = p.team();
            TeamFogState teamFog = fog ? teamFogStates.get(playerTeam.id) : null;
            int ownPlayerId = p.id;
            int ownUnitId = (p.unit() != null) ? p.unit().id : -1;

            // P1-2: Send chunked hidden IDs for the new team to this single connection after FoW team switch.
            if(fog && st.fogSwitchHiddenRetries > 0){
                st.fogSwitchHiddenRetries--;
                sendConnectionFogSwitchHidden(con, playerTeam, maxHiddenIds);
            }

            final boolean[] anySent = {false};
            packer.begin(maxUdpPayload, maxUncompressed, 0, dynamicMtu, (amount, data) -> {
                anySent[0] = true;
                Call.entitySnapshot(con, amount, data);
            });

            for(int i = 0, n = frameList.size; i < n; i++){
                EntityFrameEntry e = frameList.get(i);

                if(fog && e.entity.isSyncHidden(playerTeam)){
                    st.pendingSettleIds.remove(e.id);
                    st.pendingWakeupIds.remove(e.id);
                    continue;
                }

                if(fullSync){
                    packer.append(slabBytes, e.offset, e.length);
                    if(aoiEnabled){
                        st.entityLastSentCycle.put(e.id, cycle);
                    }
                    st.pendingSettleIds.remove(e.id);
                    st.pendingWakeupIds.remove(e.id);
                    continue;
                }

                boolean pendingSettle = st.pendingSettleIds.contains(e.id);
                boolean pendingWakeup = st.pendingWakeupIds.contains(e.id);
                // P0-1: Newly revealed entities on Hidden -> Visible edge must be sent immediately even when idle.
                boolean newlyRevealed = fog && teamFog != null && teamFog.newlyVisibleRetries.containsKey(e.id);
                // R2-P1-1: Only allow pendingSettle to bypass AOI when the entity has stopped moving (!posOrRotChanged).
                boolean triggerSettle = pendingSettle && !e.posOrRotChanged;

                if(!e.isDirty && !triggerSettle && !pendingWakeup && !newlyRevealed){
                    continue;
                }

                int lastSent = st.entityLastSentCycle.get(e.id, -999999);
                int currentDivisor = 1;
                if(aoiEnabled && hasValidView && e.hasPos){
                    float dx = Math.abs(e.x - viewX);
                    float dy = Math.abs(e.y - viewY);
                    if(dx > halfW + marginWorld || dy > halfH + marginWorld){
                        currentDivisor = (dx <= fullW + marginWorld && dy <= fullH + marginWorld) ? midDivisor : farDivisor;
                    }
                }

                boolean bypassAoi = !aoiEnabled
                    || !hasValidView
                    || !e.hasPos
                    || e.forceImmediate
                    || e.isFireOrPuddle
                    || e.isPlayer
                    || e.id == ownPlayerId
                    || e.id == ownUnitId
                    || triggerSettle
                    || pendingWakeup
                    || newlyRevealed
                    || (e.isFollowupFrame && lastSent == cycle - 1);

                if(!bypassAoi && currentDivisor > 1 && (cycle - lastSent) < currentDivisor){
                    continue;
                }

                packer.append(slabBytes, e.offset, e.length);
                if(aoiEnabled){
                    st.entityLastSentCycle.put(e.id, cycle);
                }

                // R2-P1-1: Track stop-settle and one-shot long-silence wakeup independently without self-feedback.
                if(aoiEnabled && !e.isFireOrPuddle){
                    if(e.posOrRotChanged){
                        st.pendingSettleIds.add(e.id);
                    }else{
                        st.pendingSettleIds.remove(e.id);
                    }

                    if(pendingWakeup){
                        st.pendingWakeupIds.remove(e.id);
                    }else if(e.isDirty && (cycle - lastSent) > Math.max(2, currentDivisor)){
                        st.pendingWakeupIds.add(e.id);
                    }
                }else{
                    if(pendingSettle) st.pendingSettleIds.remove(e.id);
                    if(pendingWakeup) st.pendingWakeupIds.remove(e.id);
                }
            }

            packer.flush();

            st.needsFullEntitySync = false;
            if(anySent[0]){
                st.lastEntitySnapshotSentMs = now;
            }
        }

        // P0-1: Decrement newlyVisibleRetries across all teams once all players have been served this cycle.
        if(fog && teamFogStates.size > 0){
            decrementNewlyVisibleRetries();
        }
    }

    private void decrementNewlyVisibleRetries(){
        for(TeamFogState fogState : teamFogStates.values()){
            if(fogState.newlyVisibleRetries.size == 0) continue;
            staleIds.clear();
            var entries = fogState.newlyVisibleRetries.entries();
            while(entries.hasNext){
                var entry = entries.next();
                if(!frameEntries.containsKey(entry.key) || entry.value <= 1){
                    staleIds.add(entry.key);
                }else{
                    entry.value = entry.value - 1;
                }
            }
            for(int i = 0; i < staleIds.size; i++){
                fogState.newlyVisibleRetries.remove(staleIds.get(i), 0);
            }
            staleIds.clear();
        }
    }

    private void sendConnectionFogSwitchHidden(NetConnection con, Team team, int maxHiddenIds){
        hiddenPending.clear();
        for(int i = 0, n = frameList.size; i < n; i++){
            EntityFrameEntry e = frameList.get(i);
            if(e.entity.isSyncHidden(team)){
                hiddenPending.add(e.id);
            }
        }
        if(hiddenPending.isEmpty()) return;

        int total = hiddenPending.size;
        for(int i = 0; i < total; i += maxHiddenIds){
            int len = Math.min(maxHiddenIds, total - i);
            IntSeq chunk = new IntSeq(len);
            chunk.addAll(hiddenPending.items, i, len);

            HiddenSnapshotCallPacket packet = new HiddenSnapshotCallPacket();
            packet.ids = chunk;
            con.send(packet, false);
        }
        hiddenPending.clear();
    }

    private void updateAndSendTeamFogHidden(Team team, Seq<NetConnection> cons, int maxHiddenIds){
        TeamFogState fogState = teamFogStates.get(team.id);
        if(fogState == null){
            fogState = new TeamFogState();
            teamFogStates.put(team.id, fogState);
        }

        // Edge detection across all synced entities.
        for(int i = 0, n = frameList.size; i < n; i++){
            EntityFrameEntry e = frameList.get(i);
            if(!e.entity.isSyncHidden(team)){
                if(fogState.visibleUnitIds.add(e.id)){
                    // P0-1: Hidden -> Visible edge transition: force-send for 2 consecutive cycles.
                    fogState.newlyVisibleRetries.put(e.id, 2);
                }
                fogState.hiddenRetryCounts.remove(e.id, 0);
            }else if(fogState.visibleUnitIds.remove(e.id)){
                // Visible -> hidden edge transition: send for 3 consecutive cycles against UDP loss.
                fogState.newlyVisibleRetries.remove(e.id, 0);
                fogState.hiddenRetryCounts.put(e.id, 3);
            }
        }

        // Remove dead/despawned entities from visibleUnitIds, newlyVisibleRetries, and hiddenRetryCounts.
        if(fogState.visibleUnitIds.size > 0){
            pruneDeadIdsFromIntSet(fogState.visibleUnitIds);
        }
        if(fogState.newlyVisibleRetries.size > 0){
            pruneDeadIdsFromIntIntMap(fogState.newlyVisibleRetries);
        }

        if(fogState.hiddenRetryCounts.size == 0) return;

        // Gather all pending hidden IDs, decrement retry counter, and prune dead/exhausted IDs.
        hiddenPending.clear();
        staleIds.clear();
        var entries = fogState.hiddenRetryCounts.entries();
        while(entries.hasNext){
            var entry = entries.next();
            int id = entry.key;
            int remaining = entry.value;
            if(!frameEntries.containsKey(id) || remaining <= 0){
                staleIds.add(id);
            }else{
                hiddenPending.add(id);
                if(remaining == 1){
                    staleIds.add(id);
                }else{
                    entry.value = remaining - 1;
                }
            }
        }
        for(int i = 0; i < staleIds.size; i++){
            fogState.hiddenRetryCounts.remove(staleIds.get(i), 0);
        }
        staleIds.clear();

        if(hiddenPending.isEmpty()) return;

        // Send in MTU-safe chunks (<= 280 IDs = 1124B uncompressed).
        int total = hiddenPending.size;
        for(int i = 0; i < total; i += maxHiddenIds){
            int len = Math.min(maxHiddenIds, total - i);
            IntSeq chunk = new IntSeq(len);
            chunk.addAll(hiddenPending.items, i, len);

            HiddenSnapshotCallPacket packet = new HiddenSnapshotCallPacket();
            packet.ids = chunk;
            net.send(packet, cons, false);
        }
        hiddenPending.clear();
    }

    private void sendEmptyHeartbeats(){
        heartbeatCons.clear();
        for(Player p : Groups.player){
            if(p.isLocal() || p.con == null || !p.con.hasConnected || !p.con.isConnected() || V2Protocol.isV2Active(p.con)) continue;
            ConnSyncState st = getConnState(p.con);
            if(Time.timeSinceMillis(st.lastEntitySnapshotSentMs) >= HEARTBEAT_INTERVAL_MS){
                heartbeatCons.add(p.con);
            }
        }

        if(!heartbeatCons.isEmpty()){
            sendEntityPacket(heartbeatCons, (short)0, Streams.emptyBytes);
            long now = Time.millis();
            for(int i = 0; i < heartbeatCons.size; i++){
                getConnState(heartbeatCons.get(i)).lastEntitySnapshotSentMs = now;
            }
            heartbeatCons.clear();
        }
    }

    private static void sendEntityPacket(Seq<NetConnection> cons, short amount, byte[] data){
        EntitySnapshotCallPacket packet = new EntitySnapshotCallPacket();
        packet.amount = amount;
        packet.data = data;
        net.send(packet, cons, false);
    }

    private static void captureUnitSnapshot(EntityCachedState cached, Unit u, long discreteHash){
        cached.hasUnitSnapshot = true;
        cached.x = u.x;
        cached.y = u.y;
        cached.rotation = u.rotation;
        cached.health = u.health;
        cached.maxHealth = u.maxHealth;
        cached.shield = u.shield;
        cached.vx = u.vel.x;
        cached.vy = u.vel.y;
        cached.elevation = u.elevation;
        cached.discreteHash64 = discreteHash;
        cached.wasShooting = u.isShooting();
    }

    private static long computeUnitDiscreteHash(Unit u){
        long h = 0xcbf29ce484222325L;
        h = SnapshotPacker.mix32(h, u.type == null ? -1 : u.type.id);
        h = SnapshotPacker.mix32(h, u.team == null ? -1 : u.team.id);
        int flags = (u.isShooting() ? 1 : 0)
            | (u.dead ? 2 : 0)
            | (u.spawnedByCore() ? 4 : 0)
            | (u.updateBuilding() ? 8 : 0);
        h = SnapshotPacker.mix32(h, flags);
        h = SnapshotPacker.mix32(h, u.mineTile() == null ? -1 : u.mineTile().pos());

        if(u.stack != null){
            h = SnapshotPacker.mix32(h, u.stack.item == null ? -1 : u.stack.item.id);
            h = SnapshotPacker.mix32(h, u.stack.amount);
        }

        // Statuses (effect IDs; avoids continuous timer tick defeating deadband).
        Seq<StatusEntry> statuses = u.statuses();
        if(statuses != null){
            h = SnapshotPacker.mix32(h, statuses.size);
            for(int i = 0; i < statuses.size; i++){
                StatusEntry se = statuses.get(i);
                if(se != null && se.effect != null){
                    h = SnapshotPacker.mix32(h, se.effect.id);
                }
            }
        }

        // Build plans queue.
        Queue<BuildPlan> plans = u.plans();
        if(plans != null){
            h = SnapshotPacker.mix32(h, plans.size);
            for(int i = 0; i < plans.size; i++){
                BuildPlan bp = plans.get(i);
                if(bp != null){
                    h = SnapshotPacker.mix32(h, bp.x);
                    h = SnapshotPacker.mix32(h, bp.y);
                    h = SnapshotPacker.mix32(h, bp.rotation);
                    h = SnapshotPacker.mix32(h, bp.breaking ? 1 : 0);
                    h = SnapshotPacker.mix32(h, bp.block == null ? -1 : bp.block.id);
                }
            }
        }

        // Controller identity and internal state (Player, LogicAI, CommandAI).
        UnitController controller = u.controller();
        h = SnapshotPacker.mix32(h, System.identityHashCode(controller));
        if(controller instanceof Player p){
            h = SnapshotPacker.mix32(h, p.id);
        }else if(controller instanceof LogicAI logic){
            h = SnapshotPacker.mix32(h, logic.controller == null ? -1 : logic.controller.pos());
        }else if(controller instanceof CommandAI cmd){
            h = SnapshotPacker.mix32(h, cmd.command == null ? -1 : cmd.command.id);
            if(cmd.targetPos != null){
                h = SnapshotPacker.mix32(h, 1);
                h = SnapshotPacker.mix32(h, Float.floatToRawIntBits(cmd.targetPos.x));
                h = SnapshotPacker.mix32(h, Float.floatToRawIntBits(cmd.targetPos.y));
            }else{
                h = SnapshotPacker.mix32(h, 0);
            }
            if(cmd.attackTarget instanceof Building b){
                h = SnapshotPacker.mix32(h, 1);
                h = SnapshotPacker.mix32(h, b.pos());
            }else if(cmd.attackTarget instanceof Unit targetUnit){
                h = SnapshotPacker.mix32(h, 2);
                h = SnapshotPacker.mix32(h, targetUnit.id);
            }else{
                h = SnapshotPacker.mix32(h, 0);
            }
            if(cmd.commandQueue != null){
                h = SnapshotPacker.mix32(h, cmd.commandQueue.size);
                for(int i = 0; i < cmd.commandQueue.size; i++){
                    Position pos = cmd.commandQueue.get(i);
                    if(pos instanceof Building b){
                        h = SnapshotPacker.mix32(h, 1);
                        h = SnapshotPacker.mix32(h, b.pos());
                    }else if(pos instanceof Unit qu){
                        h = SnapshotPacker.mix32(h, 2);
                        h = SnapshotPacker.mix32(h, qu.id);
                    }else if(pos instanceof Vec2 v){
                        h = SnapshotPacker.mix32(h, 3);
                        h = SnapshotPacker.mix32(h, Float.floatToRawIntBits(v.x));
                        h = SnapshotPacker.mix32(h, Float.floatToRawIntBits(v.y));
                    }else if(pos != null){
                        h = SnapshotPacker.mix32(h, 4);
                        h = SnapshotPacker.mix32(h, Float.floatToRawIntBits(pos.getX()));
                        h = SnapshotPacker.mix32(h, Float.floatToRawIntBits(pos.getY()));
                    }
                }
            }
            for(var stance : content.unitStances()){
                if(cmd.hasStance(stance)){
                    h = SnapshotPacker.mix32(h, stance.id);
                }
            }
        }

        // Abilities array.
        Ability[] abilities = u.abilities();
        if(abilities != null){
            h = SnapshotPacker.mix32(h, abilities.length);
            for(Ability a : abilities){
                if(a != null){
                    h = SnapshotPacker.mix32(h, Float.floatToRawIntBits(a.data));
                }
            }
        }

        // P2-1: Payloads carried by Payloadc units.
        if(u instanceof Payloadc pc){
            Seq<Payload> payloads = pc.payloads();
            if(payloads != null){
                h = SnapshotPacker.mix32(h, payloads.size);
                for(int i = 0; i < payloads.size; i++){
                    Payload payload = payloads.get(i);
                    if(payload != null){
                        var content = payload.content();
                        if(content != null){
                            h = SnapshotPacker.mix32(h, content.getContentType().ordinal());
                            h = SnapshotPacker.mix32(h, content.id);
                        }
                        h = SnapshotPacker.mix32(h, System.identityHashCode(payload));
                    }
                }
            }
        }

        h = SnapshotPacker.mix64(h, Double.doubleToRawLongBits(u.flag()));
        return h;
    }

    private EntityFrameEntry obtainEntry(){
        return entryPool.isEmpty() ? new EntityFrameEntry() : entryPool.pop();
    }

    private void recycleFrameEntries(){
        for(int i = 0, n = frameList.size; i < n; i++){
            EntityFrameEntry e = frameList.get(i);
            e.entity = null;
            entryPool.add(e);
        }
        frameList.clear();
        frameEntries.clear();
    }

    private void pruneDeadEntitiesFromCache(){
        staleIds.clear();
        var keys = entityCache.keys();
        while(keys.hasNext){
            int id = keys.next();
            if(!frameEntries.containsKey(id)){
                staleIds.add(id);
            }
        }
        for(int i = 0; i < staleIds.size; i++){
            entityCache.remove(staleIds.get(i));
        }
        staleIds.clear();
    }

    private void pruneDeadIdsFromIntIntMap(IntIntMap map){
        staleIds.clear();
        var keys = map.keys();
        while(keys.hasNext){
            int id = keys.next();
            if(!frameEntries.containsKey(id)){
                staleIds.add(id);
            }
        }
        for(int i = 0; i < staleIds.size; i++){
            map.remove(staleIds.get(i), 0);
        }
        staleIds.clear();
    }

    private void pruneDeadIdsFromIntSet(IntSet set){
        staleIds.clear();
        var iter = set.iterator();
        while(iter.hasNext){
            int id = iter.next();
            if(!frameEntries.containsKey(id)){
                staleIds.add(id);
            }
        }
        for(int i = 0; i < staleIds.size; i++){
            set.remove(staleIds.get(i));
        }
        staleIds.clear();
    }

    public void onPlayerLeave(@Nullable Player player){
        if(player != null && player.con != null){
            player.con.bwSyncState = null;
        }
    }

    public void reset(){
        recycleFrameEntries();
        entityCache.clear();
        teamFogStates.clear();
        staleIds.clear();
        normalCons.clear();
        fullSyncCons.clear();
        teamCons.clear();
        heartbeatCons.clear();
        teamPlayers.clear();
        hiddenPending.clear();
        slab.reset();
        cycleCounter = 0;

        for(NetConnection con : net.getConnections()){
            if(con.bwSyncState instanceof ConnSyncState st){
                st.needsFullEntitySync = true;
                st.lastSyncedTeam = null;
                st.lastEntitySnapshotSentMs = Time.millis();
                st.entityLastSentCycle.clear();
                st.pendingSettleIds.clear();
                st.pendingWakeupIds.clear();
                st.fogSwitchHiddenRetries = 0;
            }
        }
    }
}
