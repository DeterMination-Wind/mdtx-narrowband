package mindustryX.features.net;

import arc.util.*;
import mindustry.game.Teams.*;
import mindustry.world.modules.*;

import static mindustry.Vars.*;

/**
 * Optimizes {@code stateSnapshot} frequency (S4):
 * deduplicates unchanged snapshots during pause (2000ms default) and throttles
 * unchanged active snapshots (500ms default), while immediately flushing on any
 * wave/enemies/paused/gameOver/core-items change.
 */
public class StateSnapshotOptimizer{
    private boolean hasSentOnce = false;
    private long lastSentMs = 0L;
    private int lastWave = -1;
    private int lastEnemies = -1;
    private boolean lastPaused = false;
    private boolean lastGameOver = false;
    private long lastCoreItemsHash = 0L;

    public boolean shouldSendStateSnapshot(){
        if(!BandwidthConfig.isEnabled()){
            return true;
        }

        long coreHash = computeCoreItemsHash();
        boolean paused = state.isPaused();
        boolean changed = !hasSentOnce
            || state.wave != lastWave
            || state.enemies != lastEnemies
            || paused != lastPaused
            || state.gameOver != lastGameOver
            || coreHash != lastCoreItemsHash;

        long now = Time.millis();
        if(!changed){
            long elapsed = Time.timeSinceMillis(lastSentMs);
            int minInterval = paused
                ? BandwidthConfig.getStateSnapshotPausedMs()
                : BandwidthConfig.getStateSnapshotActiveMs();
            if(elapsed < minInterval){
                return false;
            }
        }

        hasSentOnce = true;
        lastSentMs = now;
        lastWave = state.wave;
        lastEnemies = state.enemies;
        lastPaused = paused;
        lastGameOver = state.gameOver;
        lastCoreItemsHash = coreHash;
        return true;
    }

    private long computeCoreItemsHash(){
        long h = 0xcbf29ce484222325L;
        int itemCount = content.items().size;
        for(TeamData data : state.teams.present){
            if(data.cores.size > 0){
                h = SnapshotPacker.mix32(h, data.team.id);
                ItemModule items = data.cores.first().items;
                for(int i = 0; i < itemCount; i++){
                    int amt = items.get(i);
                    if(amt > 0){
                        h = SnapshotPacker.mix32(h, i);
                        h = SnapshotPacker.mix32(h, amt);
                    }
                }
            }
        }
        return h;
    }

    public void reset(){
        hasSentOnce = false;
        lastSentMs = 0L;
        lastWave = -1;
        lastEnemies = -1;
        lastPaused = false;
        lastGameOver = false;
        lastCoreItemsHash = 0L;
    }
}
