package android.hardware.display;

/**
 * Framework-internal callback for IDisplayManager.createVirtualDisplay (hidden API).
 * Same shape as the platform's; only used as a token for create / release.
 * Adapted from ClosePaw (Apache-2.0), see NOTICE.
 */
oneway interface IVirtualDisplayCallback {
    void onPaused();
    void onResumed();
    void onStopped();
}
