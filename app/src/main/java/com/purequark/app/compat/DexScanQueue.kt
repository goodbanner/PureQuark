package com.purequark.app.compat

/** Serialize scans and coalesce manual full-scan requests made during a scan. */
internal class DexScanQueue {
    @Volatile var running = false
        private set
    private var repeatFullScan = false

    @Synchronized fun request(force: Boolean): Boolean {
        if (running) {
            repeatFullScan = repeatFullScan || force
            return false
        }
        running = true
        return true
    }

    /** True keeps ownership for one queued full scan; false releases the worker. */
    @Synchronized fun complete(): Boolean {
        if (repeatFullScan) {
            repeatFullScan = false
            return true
        }
        running = false
        return false
    }
}
