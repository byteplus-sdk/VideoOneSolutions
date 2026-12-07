// Copyright (c) 2023 BytePlus Pte. Ltd.
// SPDX-License-Identifier: Apache-2.0

package com.byteplus.vod.minidrama.utils;

import com.byteplus.playerkit.player.Player;
import com.byteplus.playerkit.player.PlayerEvent;
import com.byteplus.playerkit.player.config.ABRQualityConfig;
import com.byteplus.playerkit.player.source.MediaSource;
import com.byteplus.playerkit.player.source.Quality;
import com.byteplus.playerkit.player.utils.ProgressRecorder;
import com.byteplus.playerkit.player.volcengine.VolcConfig;
import com.byteplus.playerkit.player.volcengine.VolcQualityConfig;
import com.byteplus.playerkit.utils.event.Dispatcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Main-thread ownership of one offscreen player for a VID or VideoModel episode.
 * Only use with the demo's track/quality initialization. Apps with their own selection
 * must supply a selection key and only prepare when that selection can also be applied offscreen.
 */
public final class PreparedEpisode {
    private Player mPlayer;
    private List<Object> mRequest;
    private final Dispatcher.EventListener mListener = event -> {
        if (event.owner(Player.class) != mPlayer || mPlayer == null) return;
        if (event.code() == PlayerEvent.State.ERROR) {
            close();
        } else if (event.code() == PlayerEvent.State.PREPARED) {
            L.i(this, "episodePrepare", "prepared=" + mPlayer.getDataSource().getMediaId());
        } else if (event.code() == PlayerEvent.Info.VIDEO_RENDERING_START_BEFORE_START) {
            L.i(this, "episodePrepare", "frameReady=" + mPlayer.getDataSource().getMediaId());
        }
    };

    public boolean prepare(MediaSource source, String selectionKey) {
        List<Object> request = request(source, selectionKey);
        if (usable() && Objects.equals(mRequest, request)) return true;
        close();
        if (request == null || Player.Factory.Default.get() == null) return false;
        mRequest = request;
        try {
            mPlayer = Player.Factory.Default.get().create(source);
            mPlayer.putExtra(Player.EXTRA_SUPPRESS_PROGRESS_RECORDING, true);
            mPlayer.addPlayerListener(mListener);
            mPlayer.setStartWhenPrepared(false);
            L.i(this, "episodePrepare", "prepare=" + source.getMediaId()
                    + " player=" + System.identityHashCode(mPlayer));
            mPlayer.prepare(source);
        } catch (IllegalStateException error) {
            close();
        }
        return mPlayer != null;
    }

    public boolean matches(MediaSource source, String selectionKey) {
        return usable() && mRequest.equals(request(source, selectionKey));
    }

    private boolean usable() {
        return mPlayer != null && (mPlayer.isPreparing() || mPlayer.isPrepared());
    }

    public static boolean samePlaybackRequest(MediaSource first, MediaSource second) {
        if (first == second) return true;
        List<Object> oldRequest = request(first, null);
        return oldRequest != null && oldRequest.equals(request(second, null));
    }

    /** Transfers the instance once. A source mismatch leaves it with this owner. */
    public Player take(MediaSource source, String selectionKey) {
        if (!matches(source, selectionKey)) return null;
        Player player = mPlayer;
        mPlayer = null;
        mRequest = null;
        player.removePlayerListener(mListener);
        L.i(this, "episodePrepare", "handoff=" + source.getMediaId()
                + " player=" + System.identityHashCode(player));
        return player;
    }

    public void close() {
        Player player = mPlayer;
        mPlayer = null;
        mRequest = null;
        if (player != null) {
            player.removePlayerListener(mListener);
            player.release();
        }
    }

    private static List<Object> request(MediaSource source, String selectionKey) {
        if (source == null || (source.getSourceType() != MediaSource.SOURCE_TYPE_ID
                && source.getSourceType() != MediaSource.SOURCE_TYPE_MODEL)) return null;
        VolcConfig config = VolcConfig.get(source);
        VolcQualityConfig quality = config.qualityConfig;
        ABRQualityConfig abr = quality == null ? null : quality.abrQualityConfig;
        return Arrays.asList(source.getMediaId(), source.getSourceType(), source.getPlayAuthToken(),
                source.getModelJson(), source.getSubtitleAuthToken(), copyHeaders(source.getHeaders()),
                source.getSyncProgressId(), Math.max(0L, ProgressRecorder.getProgress(source.getSyncProgressId())),
                selectionKey, config.codecStrategyType, config.playerDecoderType, config.sourceEncodeType,
                config.enableSubtitle,
                config.subtitleLanguageIds == null ? null : new ArrayList<>(config.subtitleLanguageIds),
                quality == null ? null : quality.qualityMode,
                quality == null ? null : quality.enableSupperResolutionDowngrade,
                quality == null ? null : qualityKey(quality.userSelectedQuality),
                abr == null ? null : Arrays.asList(abr.screenWidth, abr.screenHeight,
                        abr.displayWidth, abr.displayHeight, qualityKey(abr.defaultQuality),
                        qualityKey(abr.wifiMaxQuality), qualityKey(abr.mobileMaxQuality)));
    }

    private static List<Integer> qualityKey(Quality quality) {
        return quality == null ? null : Arrays.asList(quality.getQualityRes(),
                quality.getQualityDynamicRange(), quality.getQualityFps());
    }

    private static Map<String, String> copyHeaders(Map<String, String> headers) {
        return headers == null ? null : new LinkedHashMap<>(headers);
    }
}
