# Android MiniDrama: opening an episode

The home page's existing one-shot startup warmup does not hand over a player. It prepares from the beginning, then releases the player. The next-episode window in Detail and Explore uses `PreparedEpisode` for a different purpose: a matching request can take over the same player after the display Surface becomes valid. That path is disabled for the ad controller.

## Deep link and billboard

Use [DeeplinkPlayback](DEEPLINK_PLAYBACK.md) to finish source selection when the model request fails, is canceled, or exceeds the opening's wait budget. Do not clear the target model request while stopping unrelated media downloads.

An app can use `OpeningRequests` to share requests that are already in flight. The following is integration code; `RequestKey`, `repository`, `opening` and the prefetch scheduler are provided by the app. Use a separate key for list and episode model requests. Include the endpoint, drama and episode, page/cursor, locale, and an opaque account/entitlement revision as appropriate. Never include raw access tokens in logs.

```java
// One instance per account session; use immutable request keys with value equality.
OpeningRequests<RequestKey, MediaSource> models = new OpeningRequests<>();

// Route and page share this request as soon as the target and entitlement are known.
opening.prefetch(result -> models.get(targetKey,
        () -> repository.fetchPlayableModelOnMain(targetKey))
        .whenComplete((model, error) -> {
            if (error == null && model != null) result.onModel(model);
            else result.onUnavailable();
        }));
// Fetch non-target pages and display data independently. Do not await them to start.
```

`OpeningRequests` only shares in-flight work. Release or invalidate the opening when navigating away; do not cancel a shared request on behalf of another active opening. For a physical cancellation the repository must complete the request exceptionally. Only the app can verify the target and authorization.

## One optional candidate for the home feed

Use this reference only if the app knows the exact episode and the effective playback request before the click. Do not run it in parallel with the existing one-shot warmup. This example assumes the demo's default track selection and its local resume recorder. If the app uses a server resume point or custom audio/quality selection, apply the same settings offscreen before enabling handoff, or use a normal start. This sample does not enable a new default Home behavior.

```java
// On the main thread, keep one instance with the opening lifecycle.
PreparedEpisode candidate = new PreparedEpisode();
candidate.prepare(predictedSource, predictedSelectionKey);

// After resolving and validating the real playback source and permission:
videoView.bindDataSource(actualSource);
videoView.startPlaybackWhenSurfaceReady(source -> {
    Player match = isStillAuthorizedAndWithinBudget()
            ? candidate.take(source, actualSelectionKey) : null;
    candidate.close(); // releases only an abandoned candidate
    return match;      // null takes the normal playback path
});

// On target change, expiry or exit, close the candidate. On exit, also stop the view.
```

The app owns the timeout, continued entitlement check and target selection. Start with a single candidate on Wi-Fi; offscreen playback can download more than the media preload budget. Compare the page opening, `onPrepared`, and actual picture time separately. Verify that matching handoffs keep the player identity; a changed authorization, track selection, or resume point must fall back.
