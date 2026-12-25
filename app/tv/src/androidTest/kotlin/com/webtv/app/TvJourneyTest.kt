package com.webtv.app

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToLog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.webtv.core.ServerAddress
import com.webtv.core.WebTvApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run against a disposable server/database so personal watch history stays untouched. */
@RunWith(AndroidJUnit4::class)
class TvJourneyTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun connectBrowsePlaySeekPauseAndResume() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val address = arguments.getString("testServer").orEmpty()
        assumeTrue("Supply testServer pointing to a disposable WebTV library", address.isNotEmpty())
        val server = ServerAddress.normalize(address)
        val api = WebTvApi(server)
        val video = api.library().videos.first()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val preferences = instrumentation.targetContext.getSharedPreferences("webtv", 0)
        val originalServer = preferences.getString("server", null)
        preferences.edit().clear().commit()
        if (arguments.getString("skipSetup") == "true") preferences.edit().putString("server", server).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                if (arguments.getString("skipSetup") != "true") {
                    compose.onNode(hasSetTextAction()).performTextInput(server)
                    compose.onNodeWithText("Connect").performClick()
                }
                try {
                    compose.waitUntil(20_000) { compose.onAllNodes(hasText(video.name)).fetchSemanticsNodes().isNotEmpty() }
                } catch (failure: Exception) {
                    compose.onRoot(useUnmergedTree = true).printToLog("WebTvJourney")
                    throw failure
                }
                compose.onNodeWithText(video.name).assertIsFocused()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                compose.waitUntil(30_000) { compose.onAllNodes(hasText("Playing ·", substring = true)).fetchSemanticsNodes().isNotEmpty() }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                compose.waitUntil(10_000) { compose.onAllNodes(hasText("Paused ·", substring = true)).fetchSemanticsNodes().isNotEmpty() }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(10_000) { compose.onAllNodes(hasText("Resume at", substring = true)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(video.name).assertIsFocused()
                // Saves are serialized off the UI thread; allow their network response to arrive.
                var saved = 0.0
                repeat(20) {
                    if (saved < 5.0) {
                        kotlinx.coroutines.delay(250)
                        saved = api.library().videos.first { item -> item.id == video.id }.position
                    }
                }
                assertTrue("Seek/pause progress must reach the shared server", saved >= 5.0)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                compose.waitUntil(30_000) { compose.onAllNodes(hasText("Playing ·", substring = true)).fetchSemanticsNodes().isNotEmpty() }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }
            if (arguments.getString("completionMarker") == "true") {
                val finished = kotlinx.coroutines.CompletableDeferred<Unit>()
                ProgressQueue.enqueue {
                    try { api.saveProgress(video.id, 0.0, true); finished.complete(Unit) }
                    catch (error: Exception) { finished.completeExceptionally(error) }
                }
                finished.await()
            }
        } finally {
            val restore = arguments.getString("restoreServer") ?: originalServer
            preferences.edit().clear().apply { if (restore != null) putString("server", restore) }.commit()
        }
    }
}
