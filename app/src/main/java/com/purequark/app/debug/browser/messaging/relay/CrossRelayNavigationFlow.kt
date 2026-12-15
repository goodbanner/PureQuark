package com.purequark.app.debug.browser.messaging.relay

import org.json.JSONObject

/** Run two autonomous navigation rounds after the original source-change regression. */
internal class CrossRelayNavigationFlow(
    private val command: (String, () -> Unit) -> Unit,
    private val sample: (String, (JSONObject) -> Boolean, () -> Unit) -> Unit,
    private val navigate: (String, () -> Unit) -> Unit,
    private val next: () -> Unit,
) {
    fun start() = round("self_reload", "begin", acceptedBefore = 4, staleExpected = 4) {
        round("self_cross", "begin_alternate", acceptedBefore = 6, staleExpected = 6, next)
    }

    private fun round(phase: String, begin: String, acceptedBefore: Int, staleExpected: Int, complete: () -> Unit) {
        command("hold") {
            sample("held_$phase", { it.optInt("held") == 2 && it.optInt("accepted") == acceptedBefore }) {
                navigate(phase) {
                    command("release") {
                        sample("stale_$phase", { it.optInt("staleRejected") >= staleExpected && it.optInt("live", -1) == 0 }) {
                            command(begin) {
                                sample("fresh_$phase", { it.optInt("accepted") == acceptedBefore + 2 && it.optInt("live") == 2 }, complete)
                            }
                        }
                    }
                }
            }
        }
    }
}
