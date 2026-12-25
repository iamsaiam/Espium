package com.aroet.espium

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.Modifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aroet.espium.data.DownloadStatus
import com.aroet.espium.ui.downloads.LiveDownloadControls
import com.aroet.espium.ui.downloads.DownloadRetryMenuItem
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveDownloadControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun activeAndPausedRecordingsExposePauseResumeAndStopActions() {
        val status = mutableStateOf(DownloadStatus.RECORDING)
        val toggleCalls = AtomicInteger()
        val stopCalls = AtomicInteger()
        composeRule.setContent {
            MaterialTheme {
                Row {
                    LiveDownloadControls(
                        status = status.value,
                        onToggleDownload = { toggleCalls.incrementAndGet() },
                        onStopRecording = { stopCalls.incrementAndGet() },
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Pause download").assertExists().performClick()
        composeRule.onNodeWithContentDescription("Stop live recording").assertExists().performClick()
        composeRule.runOnIdle {
            assertEquals(1, toggleCalls.get())
            assertEquals(1, stopCalls.get())
        }

        composeRule.runOnUiThread { status.value = DownloadStatus.PAUSED }
        composeRule.onNodeWithContentDescription("Resume download").assertExists().performClick()
        composeRule.onNodeWithContentDescription("Stop live recording").assertExists()
        composeRule.runOnIdle { assertEquals(2, toggleCalls.get()) }
    }

    @Test
    fun finalizingHidesStopAndTerminalStatusesHideAllActions() {
        val status = mutableStateOf(DownloadStatus.FINALIZING)
        composeRule.setContent {
            MaterialTheme {
                Row { LiveDownloadControls(status.value, {}, {}) }
            }
        }
        composeRule.onNodeWithContentDescription("Pause download").assertExists()
        composeRule.onNodeWithContentDescription("Stop live recording").assertDoesNotExist()

        composeRule.runOnUiThread { status.value = DownloadStatus.COMPLETED }
        composeRule.onNodeWithContentDescription("Pause download").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Resume download").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Stop live recording").assertDoesNotExist()
    }

    @Test
    fun controlsRemainVisibleAcrossLightDarkThemesAndCompactWidths() {
        val width = mutableStateOf(320.dp)
        val dark = mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                Row(Modifier.width(width.value)) {
                    LiveDownloadControls(DownloadStatus.RECORDING, {}, {})
                }
            }
        }

        assertControlsFit(width.value)
        composeRule.runOnUiThread {
            width.value = 480.dp
            dark.value = true
        }
        assertControlsFit(width.value)
    }

    @Test
    fun failedLiveDownloadCanBeRetriedFromItsMenu() {
        val retryCalls = AtomicInteger()
        composeRule.setContent {
            MaterialTheme {
                Box {
                    DropdownMenu(expanded = true, onDismissRequest = {}) {
                        DownloadRetryMenuItem { retryCalls.incrementAndGet() }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Retry").assertExists().performClick()
        assertEquals(1, retryCalls.get())
    }

    private fun assertControlsFit(width: Dp) {
        composeRule.onNodeWithContentDescription("Pause download").assertExists()
        composeRule.onNodeWithContentDescription("Stop live recording").assertExists()
        val maxRight = with(composeRule.density) { width.toPx() }
        val pauseRight = composeRule.onNodeWithContentDescription("Pause download").fetchSemanticsNode().boundsInRoot.right
        val stopRight = composeRule.onNodeWithContentDescription("Stop live recording").fetchSemanticsNode().boundsInRoot.right
        assertTrue("Pause action is clipped", pauseRight <= maxRight)
        assertTrue("Stop action is clipped", stopRight <= maxRight)
    }
}
