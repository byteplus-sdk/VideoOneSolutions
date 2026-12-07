// Copyright (c) 2023 BytePlus Pte. Ltd.
// SPDX-License-Identifier: Apache-2.0

package com.byteplus.vod.minidrama.utils;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** Share only in-flight requests with the same complete business key. Call on the main thread. */
public final class OpeningRequests<K, V> {
    private final Map<K, CompletableFuture<V>> mInFlight = new HashMap<>();

    public CompletionStage<V> get(K key, Supplier<CompletionStage<V>> startOnMain) {
        CompletableFuture<V> shared = mInFlight.get(key);
        if (shared != null) return shared.thenApply(value -> value);

        CompletableFuture<V> pending = new CompletableFuture<>();
        mInFlight.put(key, pending);
        try {
            // The repository must deliver completion on the main thread, including failures.
            startOnMain.get().whenComplete((value, error) -> {
                mInFlight.remove(key, pending);
                if (error == null) pending.complete(value);
                else pending.completeExceptionally(error);
            });
        } catch (RuntimeException error) {
            mInFlight.remove(key, pending);
            pending.completeExceptionally(error);
        }
        // Closing one opening must not cancel a request shared by another opening.
        return pending.thenApply(value -> value);
    }
}
