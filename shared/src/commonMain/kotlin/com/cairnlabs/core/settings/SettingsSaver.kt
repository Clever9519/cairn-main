package com.cairnlabs.core.settings

/**
 * P12.3b 2.6: a settings change is applied at once and written in the background. If the write fails (a full or
 * failing disk), the change is put back, so the switch never looks on while the file still says off (or the other
 * way: an auto-wipe turned off that comes back on at the next start).
 *
 * The put-back runs only while the failed change is still the one applied: a newer change, or the host's own (the
 * wipe stand-down), wins, and its own write decides. [apply] sets the host's settings and what follows them (the idle
 * timeout, the panic sensor); [io] runs the write off the main thread, [main] brings the answer back.
 */
class SettingsSaver(
    private val store: AppSettingsStore,
    private val current: () -> AppSettings,
    private val apply: (AppSettings) -> Unit,
    private val io: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
) {
    /** Main thread. [onNotSaved] gets the settings put back, on the main thread, when the write failed. */
    fun save(next: AppSettings, onNotSaved: (restored: AppSettings) -> Unit = {}) {
        apply(next)
        io {
            if (runCatching { store.write(next) }.isFailure) {
                // What the next start will read: not the settings before this change, which may not have been
                // written either (two changes failing in a row).
                val onDisk = store.read()
                main {
                    if (current() === next) {
                        apply(onDisk)
                        onNotSaved(onDisk)
                    }
                }
            }
        }
    }

    companion object {
        /** Said once on the page whose switch went back. */
        const val NOT_SAVED =
            "The change could not be saved, so the setting is back as it was. If the phone's storage is full, free some space and try again."
    }
}
