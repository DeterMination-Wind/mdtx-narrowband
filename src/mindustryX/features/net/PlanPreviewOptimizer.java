package mindustryX.features.net;

import arc.struct.*;
import arc.util.*;
import mindustry.entities.units.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.io.TypeIO.*;
import mindustry.net.*;

import java.util.*;

import static mindustry.Vars.*;

/**
 * Optimizes {@code clientPlanSnapshotSend} (L2b + L3c):
 * <ul>
 *   <li>Same-team multicast via {@code net.send(packet, tempConnections, false)} (serialized & compressed once).</li>
 *   <li>64-bit content hash dirty detection (including {@code plan.config}).</li>
 *   <li>Non-empty -> empty 3-cycle incrementing {@code groupId} reliable clear against UDP burst loss.</li>
 *   <li>Team switch handling: sends an immediate clear packet to old teammates and resets state for new team.</li>
 *   <li>Non-empty 3s low-frequency fallback refresh for newly joined / team-switched teammates.</li>
 * </ul>
 */
public class PlanPreviewOptimizer{
    private static final int CHUNK_SIZE = 75;
    private static final long FALLBACK_REFRESH_MS = 3000L;

    private final IntMap<PlanSyncState> playerStates = new IntMap<>();
    private final IntSeq stalePlayerIds = new IntSeq(false, 16);
    private final Seq<NetConnection> tempConnections = new Seq<>(false);
    private final ClientBuildPlans plansOut = new ClientBuildPlans();
    private int syncTicks = 0;

    private static final class PlanSyncState{
        @Nullable Team lastTeam = null;
        long lastHash64 = 0L;
        boolean wasEmpty = true;
        int clearRetriesLeft = 0;
        long lastSentMs = 0L;
    }

    public void syncPlanPreviews(){
        if(!headless){
            // Update local host player's plans so clients can see them.
            player.previewPlansCurrent.clear();
            control.input.getSyncedPlans(player.previewPlansCurrent);
            player.previewPlansCurrent.truncate(maxPlayerPreviewPlans);
        }

        syncTicks++;
        long now = Time.millis();

        for(Player p : Groups.player){
            PlanSyncState st = playerStates.get(p.id);
            if(st == null){
                st = new PlanSyncState();
                playerStates.put(p.id, st);
            }

            // P1-5: Handle team switch cleanly: clear old teammates and immediately resync to new team.
            Team curTeam = p.team();
            if(st.lastTeam != curTeam){
                if(st.lastTeam != null && (!st.wasEmpty || st.clearRetriesLeft > 0)){
                    collectTeammates(p, st.lastTeam, tempConnections);
                    if(!tempConnections.isEmpty()){
                        int clearId = ++p.lastPreviewPlanGroupServer;
                        sendMulticast(p, clearId, null, tempConnections);
                    }
                }
                st.lastTeam = curTeam;
                st.lastHash64 = 0L;
                st.lastSentMs = 0L;
                st.clearRetriesLeft = 0;
                st.wasEmpty = true;
            }

            // Collect eligible teammates (must be connected AND hasConnected).
            collectTeammates(p, curTeam, tempConnections);

            Seq<BuildPlan> plans = p.getPreviewPlans();

            if(plans.isEmpty()){
                if(!st.wasEmpty){
                    st.wasEmpty = true;
                    st.lastHash64 = 0L;
                    st.clearRetriesLeft = 3;
                }

                if(st.clearRetriesLeft > 0){
                    st.clearRetriesLeft--;
                    if(!tempConnections.isEmpty()){
                        int id = ++p.lastPreviewPlanGroupServer;
                        sendMulticast(p, id, null, tempConnections);
                    }
                }
            }else{
                long hash = hashPlans(plans);
                if(st.wasEmpty || hash != st.lastHash64 || Time.timeSinceMillis(st.lastSentMs) >= FALLBACK_REFRESH_MS){
                    st.wasEmpty = false;
                    st.lastHash64 = hash;
                    st.lastSentMs = now;
                    st.clearRetriesLeft = 0;

                    if(!tempConnections.isEmpty()){
                        int id = ++p.lastPreviewPlanGroupServer;
                        plansOut.clear();

                        BuildPlan[] items = plans.items;
                        int size = plans.size;
                        if(size < CHUNK_SIZE){
                            plansOut.set(plans);
                            sendMulticast(p, id, plansOut, tempConnections);
                        }else{
                            for(int i = 0; i < size; i += CHUNK_SIZE){
                                int len = Math.min(i + CHUNK_SIZE, size) - i;
                                plansOut.ensureCapacity(len);
                                System.arraycopy(items, i, plansOut.items, 0, len);
                                plansOut.size = len;
                                sendMulticast(p, id, plansOut, tempConnections);
                            }
                        }
                    }
                }
            }
        }

        // P2-2: Release BuildPlan references and periodically prune disconnected/kicked player entries.
        tempConnections.clear();
        plansOut.clear();

        if(syncTicks % 20 == 0 && playerStates.size > 0){
            pruneStalePlayers();
        }
    }

    private static void collectTeammates(Player owner, Team team, Seq<NetConnection> out){
        out.clear();
        if(team == null) return;
        for(Player other : team.data().players){
            if(other != owner && !other.isLocal() && other.con != null && other.con.hasConnected && other.con.isConnected()){
                out.add(other.con);
            }
        }
    }

    private void pruneStalePlayers(){
        stalePlayerIds.clear();
        var keys = playerStates.keys();
        while(keys.hasNext){
            int id = keys.next();
            if(Groups.player.getByID(id) == null){
                stalePlayerIds.add(id);
            }
        }
        for(int i = 0; i < stalePlayerIds.size; i++){
            playerStates.remove(stalePlayerIds.get(i));
        }
        stalePlayerIds.clear();
    }

    private void sendMulticast(Player owner, int groupId, @Nullable ClientBuildPlans plans, Seq<NetConnection> cons){
        ClientPlanSnapshotReceivedCallPacket packet = new ClientPlanSnapshotReceivedCallPacket();
        packet.player = owner;
        packet.groupId = groupId;
        packet.plans = plans;
        net.send(packet, cons, false);
    }

    private static long hashPlans(Seq<BuildPlan> plans){
        long h = 0xcbf29ce484222325L;
        int size = plans.size;
        h = SnapshotPacker.mix32(h, size);
        BuildPlan[] items = plans.items;
        for(int i = 0; i < size; i++){
            BuildPlan plan = items[i];
            if(plan == null) continue;
            h = SnapshotPacker.mix32(h, plan.x);
            h = SnapshotPacker.mix32(h, plan.y);
            h = SnapshotPacker.mix32(h, plan.rotation);
            h = SnapshotPacker.mix32(h, plan.breaking ? 1 : 0);
            h = SnapshotPacker.mix32(h, plan.block == null ? -1 : plan.block.id);
            h = SnapshotPacker.mix32(h, Objects.hashCode(plan.config));
        }
        return h;
    }

    public void onPlayerLeave(Player player){
        if(player != null){
            playerStates.remove(player.id);
        }
    }

    public void reset(){
        playerStates.clear();
        stalePlayerIds.clear();
        tempConnections.clear();
        plansOut.clear();
        syncTicks = 0;
    }
}
