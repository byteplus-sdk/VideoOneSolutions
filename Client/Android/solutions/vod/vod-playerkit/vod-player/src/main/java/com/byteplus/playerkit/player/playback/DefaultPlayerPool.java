// Copyright (c) 2023 BytePlus Pte. Ltd.
// SPDX-License-Identifier: Apache-2.0


package com.byteplus.playerkit.player.playback;

import androidx.annotation.NonNull;

import com.byteplus.playerkit.player.Player;
import com.byteplus.playerkit.player.PlayerEvent;
import com.byteplus.playerkit.player.source.MediaSource;
import com.byteplus.playerkit.utils.L;
import com.byteplus.playerkit.utils.event.Dispatcher;
import com.byteplus.playerkit.utils.event.Event;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public class DefaultPlayerPool implements PlayerPool {

    private final Map<String, Player> mAcquiredPlayers = Collections.synchronizedMap(new LinkedHashMap<>());

    @NonNull
    @Override
    public Player acquire(@NonNull MediaSource source, Player.Factory factory) {
        Player player = get(source);
        if (player != null) {
            if (player.isError() || player.isReleased()) {
                recycle(player);
                player = null;
            }
        }
        if (player == null) {
            player = create(source, factory);
        }
        L.d(this, "acquire", MediaSource.dump(source), player);
        return player;
    }

    @NonNull
    private Player create(@NonNull MediaSource source, @NonNull Player.Factory factory) {
        Player player = factory.create(source);
        final String key = key(source);
        watchRelease(key, player);
        mAcquiredPlayers.put(key, player);
        return player;
    }

    // Register a privately prepared player without disturbing another playback owner.
    boolean adopt(@NonNull MediaSource source, @NonNull Player player) {
        final String key = key(source);
        if (mAcquiredPlayers.putIfAbsent(key, player) != null) return false;
        watchRelease(key, player);
        return true;
    }

    private void watchRelease(String key, Player player) {
        player.addPlayerListener(new Dispatcher.EventListener() {
            @Override
            public void onEvent(Event event) {
                if (event.code() == PlayerEvent.Action.RELEASE) {
                    Player p = event.owner(Player.class);
                    p.removePlayerListener(this);
                    mAcquiredPlayers.remove(key, p);
                }
            }
        });
    }

    @Override
    public Player get(@NonNull MediaSource source) {
        return mAcquiredPlayers.get(key(source));
    }

    @Override
    public void recycle(@NonNull Player player) {
        L.d(this, "recycle", MediaSource.dump(player.getDataSource()), player);
        synchronized (mAcquiredPlayers) {
            Map<String, Player> copy = new LinkedHashMap<>(mAcquiredPlayers);
            for (Map.Entry<String, Player> entry : copy.entrySet()) {
                if (entry.getValue() == player) {
                    mAcquiredPlayers.remove(entry.getKey());
                }
            }
        }
        player.release();
    }

    private String key(@NonNull MediaSource mediaSource) {
        return mediaSource.getMediaId();
    }
}
