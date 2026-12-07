// Copyright (c) 2023 BytePlus Pte. Ltd.
// SPDX-License-Identifier: Apache-2.0

package com.byteplus.vod.minidrama.utils;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.byteplus.playerkit.player.Player;
import com.byteplus.playerkit.player.cache.CacheLoader;
import com.byteplus.playerkit.player.playback.PlayerPool;
import com.byteplus.playerkit.player.source.MediaSource;
import com.byteplus.playerkit.player.volcengine.VolcEngineStrategy;
import com.byteplus.playerkit.player.volcengine.VolcScene;
import com.byteplus.vod.minidrama.remote.model.drama.DramaFeed;
import com.byteplus.vod.minidrama.scene.settings.DramaSettings;
import com.byteplus.vod.scenekit.data.model.VideoItem;
import com.byteplus.vod.scenekit.data.model.ViewItem;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 详情和 Explore 各自持有一个实例：当前播放、下一集预渲染、再后五集预加载。
 * Each detail/Explore page owns its window: play current, prepare next, preload the following five.
 */
public final class MiniDramaVideoStrategy {
    public static final int PRELOAD_COUNT = 5;
    public static final long PRELOAD_BYTES = 500L * 1024L;
    private static final int NEXT_EPISODE_OFFSET = 1;
    private static final int PRELOAD_START_OFFSET = 2;
    private static final long RETRY_DELAY_MS = 1_000L;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Map<String, Preload> mPreloads = new LinkedHashMap<>();
    private final PreparedEpisode mPrepared = new PreparedEpisode();
    private boolean mEnabled;
    private VideoItem mPreRenderItem;

    private static final class Preload {
        final VideoItem item;
        MediaSource source;
        int attempts;
        Runnable retry;

        Preload(VideoItem item) {
            this.item = item;
        }
    }

    public void resume() {
        mEnabled = true;
        // 该页面统一调度，避免 SDK 全列表自动策略再提交同一批剧集。
        // 其他场景仍由原有 VolcEngineStrategy 管理。
        // This page owns scheduling instead of also submitting the full list to the SDK.
        // Other scenes retain their existing VolcEngineStrategy lifecycle.
        VolcEngineStrategy.setEnabled(VolcScene.SCENE_SHORT_VIDEO, false);
    }

    public void beforePlay(VideoItem current) {
        if (current != null) {
            DramaStartupWarmup.get().useNormalPlayback("playback");
            removePreload(current.getVid());
        }
    }

    public Player takePrepared(MediaSource source) {
        if (!mEnabled || mPreRenderItem == null || !TextUtils.equals(source.getMediaId(), mPreRenderItem.getVid())) {
            return null;
        }
        Player player = mPrepared.take(source, null);
        releasePreRender();
        return player;
    }

    public void update(List<ViewItem> pageItems, int position, Player currentPlayer) {
        if (!mEnabled) return;
        VideoItem current = position >= 0 && position < pageItems.size()
                ? VideoItemHelper.findVideoItem(pageItems.get(position)) : null;
        if (!playable(current)) {
            clearWindow();
            return;
        }
        List<VideoItem> episodes = VideoItemHelper.findVideoItems(pageItems);
        int currentIndex = episodes.indexOf(current);
        if (currentIndex < 0) {
            clearWindow();
            return;
        }
        VideoItem next = at(episodes, currentIndex + NEXT_EPISODE_OFFSET);
        Map<String, VideoItem> desired = new LinkedHashMap<>();
        for (int offset = PRELOAD_START_OFFSET; offset < PRELOAD_START_OFFSET + PRELOAD_COUNT; offset++) {
            VideoItem item = at(episodes, currentIndex + offset);
            // 不把锁定集过滤后重新编号，也不为了凑五个而越过这个窗口。
            // Preserve episode positions; skip locked entries without extending the five-item window.
            if (playable(item) && !TextUtils.equals(item.getVid(), current.getVid())
                    && (next == null || !TextUtils.equals(item.getVid(), next.getVid()))) {
                desired.putIfAbsent(item.getVid(), item);
            }
        }
        for (String id : new ArrayList<>(mPreloads.keySet())) {
            if (mPreloads.get(id).item != desired.get(id)) {
                removePreload(id);
            }
        }
        // 先取消下一集的数据任务，再 prepare，两个集合始终互斥。
        // Cancel the next episode's data task before prepare to keep both sets disjoint.
        // Surface 还未就绪时，保留当前集候选，不提前拿下一集覆盖它。
        // Keep the matching candidate while the current view is waiting for its Surface.
        if (currentPlayer != null || mPreRenderItem == null
                || !TextUtils.equals(mPreRenderItem.getVid(), current.getVid())) {
            prepareNext(!DramaSettings.isAdsEnabled() && playable(next)
                    && !TextUtils.equals(next.getVid(), current.getVid()) ? next : null);
        }
        if (CacheLoader.Default.get() != null) {
            for (VideoItem item : desired.values()) {
                if (mPreloads.containsKey(item.getVid())) continue;
                Preload task = new Preload(item);
                mPreloads.put(item.getVid(), task);
                submit(task);
            }
        }
        L.i(this, "detailWindow", "current=" + current.getVid()
                + " next=" + (mPreRenderItem == null ? "none" : mPreRenderItem.getVid())
                + " preloads=" + mPreloads.keySet() + " bytes=" + PRELOAD_BYTES);
    }

    private void submit(Preload preload) {
        CacheLoader loader = CacheLoader.Default.get();
        if (loader == null || !mEnabled || !playable(preload.item)) return;
        String vid = preload.item.getVid();
        if (mPreloads.get(vid) != preload) return;
        MediaSource source = VideoItem.toMediaSource(preload.item);
        source.putExtra(CacheLoader.Task.EXTRA_PRELOAD_SIZE_IN_BYTES, PRELOAD_BYTES);
        preload.source = source;
        final int attempt = ++preload.attempts;
        L.i(this, "detailWindow", "preload=" + vid + " bytes=" + PRELOAD_BYTES + " attempt=" + attempt);
        loader.preload(source, new CacheLoader.Task.Listener.Adapter() {
            @Override
            public void onError(CacheLoader.Task task, IOException error) {
                mHandler.post(() -> {
                    if (mPreloads.get(vid) != preload || preload.attempts != attempt
                            || preload.source == null) return;
                    preload.source = null;
                    L.w(MiniDramaVideoStrategy.this, "detailWindow", "preloadFailed=" + vid + " attempt=" + attempt);
                    if (attempt != 1) return;
                    preload.retry = () -> {
                        preload.retry = null;
                        submit(preload);
                    };
                    mHandler.postDelayed(preload.retry, RETRY_DELAY_MS);
                });
            }
        });
    }

    private void prepareNext(VideoItem next) {
        if (next == null) {
            releasePreRender();
            return;
        }
        MediaSource source = VideoItem.toMediaSource(next);
        if (PlayerPool.DEFAULT.get(source) != null) {
            releasePreRender();
            return;
        }
        mPreRenderItem = mPrepared.prepare(source, null) ? next : null;
    }

    private static VideoItem at(List<VideoItem> items, int index) {
        return index >= 0 && index < items.size() ? items.get(index) : null;
    }

    private static boolean playable(VideoItem item) {
        return item != null && item.getSourceType() != VideoItem.SOURCE_TYPE_EMPTY
                && item.playable() && !DramaFeed.isLocked(item) && !TextUtils.isEmpty(item.getVid());
    }

    private void removePreload(String id) {
        Preload preload = mPreloads.remove(id);
        if (preload == null) return;
        if (preload.retry != null) mHandler.removeCallbacks(preload.retry);
        CacheLoader loader = CacheLoader.Default.get();
        if (preload.source != null && loader != null) {
            loader.stopTask(preload.source);
            L.i(this, "detailWindow", "remove=" + id);
        }
    }

    private void releasePreRender() {
        mPreRenderItem = null;
        mPrepared.close();
    }

    private void clearWindow() {
        for (String id : new ArrayList<>(mPreloads.keySet())) removePreload(id);
        releasePreRender();
    }

    public void pause() {
        mEnabled = false;
        clearWindow();
    }
}
