# Deep-link playback: use the target model or fall back once

This Android example uses the existing VideoOne `VideoView` and TTSDK 1.51.200.7. It does not register an Android intent filter or depend on an application's deep-link protocol. The app resolves the link, checks access, and provides the request for the target episode's VideoModel. Media preload can run separately; a preload completion flag does not mean a model request is still running.

[`DeeplinkPlayback`](src/main/java/com/byteplus/vod/minidrama/utils/DeeplinkPlayback.java) is scoped to **one open, one target VID, and one authorization context**. Pass the same object from the route to the playback page, for example via the route flow's ViewModel. Do not use a process singleton keyed only by VID.

```java
// Route: once the target is known and permitted, start its one model request.
// 300 ms is an example wait budget measured from playWhenReady, not an SDK default.
final DeeplinkPlayback open = new DeeplinkPlayback(targetVid, 300L);
open.prefetch(result -> {
    // The app provides this request and the methods on playInfoRepository.
    // Its model callback yields a VideoOne MediaSource; failures AND cancellations
    // call onUnavailable. Return a non-blocking cancel action.
    return playInfoRepository.fetchTargetModel(
            targetVid, result::onModel, result::onUnavailable);
});

// Playback page: use a VideoView bound to a PlaybackController and with no active playback.
// If reusing a view from another open, stop that playback first.
open.playWhenReady(videoView,
        () -> {
            // Returns null when access is denied or the token has expired.
            String playAuth = access.validPlayAuthOrNull(targetVid);
            return playAuth == null ? null : MediaSource.createIdSource(targetVid, playAuth);
        },
        this::showPlaybackUnavailable);

// If window cleanup discards the target's pending request but the page still wants it:
// open.cancelPrefetch();
// On exit or if episode/authorization changes:
// open.close();
```

The code above uses application-provided `playInfoRepository` and `access` APIs as placeholders. The model callback can construct a model source with `VideoItem.createVideoModelItem` and `VideoItem.toMediaSource`; supply it through a `Supplier<MediaSource>` that returns `null` if the model URL or permission is no longer valid. Validate that the actual model belongs to the target before constructing the source. Suppliers run on the main thread and should only read local state. Set the same playback scene, audio/subtitle configuration and resume position for both branches as your existing player code does.

Use a page-owned controller and player pool if another page can hold a player
with the same VID. This example does not check whether a previously prepared
player matches the newly selected playback configuration.

| Condition | Page behavior |
| --- | --- |
| Valid model already available | Bind the model and start once. |
| Same target request is active | Keep it during page transition. Wait at most the demo budget after the page asks to play; ignore a second `playWhenReady` call. |
| Request absent, failed, cancelled or over budget | Leave the wait, cancel the owned request if still active, and start once with a valid VID source. If there is no valid fallback, report playback unavailable. |
| Model callback arrives after fallback or the page closes | Ignore it for this open. A later open may use a still-valid cached result. |

The model provider should issue one request per matching in-flight target and must report its own cancellations. `close()` invalidates pending callbacks; the page still uses its normal `VideoView.stopPlayback()` and release lifecycle. A timeout requests cancellation before starting the VID path. If the transport has already sent the request, cancellation cannot retract it from the server. This example prevents a second **player start**, not an SDK GetPlayInfo retry or an already-sent network request.

To compile the example, run `./gradlew :solutions:vod-mini-drama:compileDebugJavaWithJavac`
from `Client/Android`.
