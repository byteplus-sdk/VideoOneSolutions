// Copyright (c) 2026 BytePlus Pte. Ltd.
// SPDX-License-Identifier: Apache-2.0

package com.byteplus.vod.minidrama.utils;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.byteplus.playerkit.player.playback.VideoView;
import com.byteplus.playerkit.player.source.MediaSource;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * One instance per authorized deep-link target. The route and its playback page share it.
 * All public methods run on the main thread. This sample does not own the player's lifecycle.
 */
public final class DeeplinkPlayback {
    public interface ModelRequest {
        /** Start the business model request. Return a non-blocking, best-effort cancellation. */
        Runnable start(Result result);
    }

    public interface Result {
        /** Supply the model source only while it is valid for this target and authorization. */
        void onModel(Supplier<MediaSource> authorizedModel);

        /** The provider must report failures and cancellations, including cancellations it owns. */
        void onUnavailable();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable deadline = this::cancelPrefetch;
    private final String vid;
    private final long maxWaitMs;

    private boolean requested;
    private boolean pending;
    private boolean finished;
    private Runnable cancelRequest;
    private Supplier<MediaSource> model;
    private VideoView view;
    private Supplier<MediaSource> vidFallback;
    private Runnable unavailable;

    public DeeplinkPlayback(String vid, long maxWaitMs) {
        this.vid = Objects.requireNonNull(vid);
        if (vid.isEmpty() || maxWaitMs < 0) {
            throw new IllegalArgumentException("Expected a target VID and a non-negative wait");
        }
        this.maxWaitMs = maxWaitMs;
    }

    /** Call from the route, once the target and permission to fetch its model are known. */
    public void prefetch(ModelRequest request) {
        requireMainThread();
        if (requested || finished || view != null) {
            return;
        }
        requested = true;
        pending = true;
        Result result = new Result() {
            @Override
            public void onModel(Supplier<MediaSource> authorizedModel) {
                main.post(() -> resolve(authorizedModel));
            }

            @Override
            public void onUnavailable() {
                main.post(() -> resolve(null));
            }
        };
        try {
            cancelRequest = Objects.requireNonNull(request).start(result);
        } catch (RuntimeException startFailure) {
            // A synchronous request setup failure must not leave the page waiting.
            resolve(null);
        }
    }

    /**
     * Call when this page can start the target, using a view with a controller and no active playback.
     * The fallback supplies an ID source with currently valid PlayAuth, or null to decline playback.
     */
    public void playWhenReady(VideoView videoView, Supplier<MediaSource> authorizedVid,
                              Runnable onUnavailable) {
        requireMainThread();
        if (finished || view != null) {
            return;
        }
        view = Objects.requireNonNull(videoView);
        vidFallback = Objects.requireNonNull(authorizedVid);
        unavailable = Objects.requireNonNull(onUnavailable);
        if (!pending) {
            playOnce();
        } else if (maxWaitMs == 0) {
            cancelPrefetch();
        } else {
            main.postDelayed(deadline, maxWaitMs);
        }
    }

    /** Call if the page still wants this target but its model request is being discarded. */
    public void cancelPrefetch() {
        requireMainThread();
        if (!pending) {
            return;
        }
        // End the wait before cancelling transport: it may report a late result.
        pending = false;
        try {
            cancelTransport();
        } finally {
            playOnce();
        }
    }

    /** Call on exit, target change or authorization change. This must not start fallback playback. */
    public void close() {
        requireMainThread();
        finish();
        cancelTransport();
    }

    private void resolve(Supplier<MediaSource> authorizedModel) {
        if (!pending) {
            return;
        }
        pending = false;
        cancelRequest = null;
        model = authorizedModel;
        playOnce();
    }

    private void playOnce() {
        if (finished || view == null) {
            return;
        }
        VideoView targetView = view;
        Supplier<MediaSource> modelForTarget = model;
        Supplier<MediaSource> fallbackForTarget = vidFallback;
        Runnable reportUnavailable = unavailable;
        // Claim once before calling application or player code.
        finish();

        MediaSource source = modelForTarget == null ? null : modelForTarget.get();
        if (!matches(source, MediaSource.SOURCE_TYPE_MODEL) || TextUtils.isEmpty(source.getModelJson())) {
            source = fallbackForTarget.get();
            if (!matches(source, MediaSource.SOURCE_TYPE_ID) || TextUtils.isEmpty(source.getPlayAuthToken())) {
                reportUnavailable.run();
                return;
            }
        }
        targetView.bindDataSource(source);
        targetView.startPlayback();
    }

    private boolean matches(MediaSource source, int type) {
        return source != null && source.getSourceType() == type && vid.equals(source.getMediaId());
    }

    private void finish() {
        finished = true;
        pending = false;
        main.removeCallbacks(deadline);
        view = null;
        model = null;
        vidFallback = null;
        unavailable = null;
    }

    private void cancelTransport() {
        Runnable cancel = cancelRequest;
        cancelRequest = null;
        if (cancel != null) {
            cancel.run();
        }
    }

    private static void requireMainThread() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw new IllegalStateException("Call on the main thread");
        }
    }
}
