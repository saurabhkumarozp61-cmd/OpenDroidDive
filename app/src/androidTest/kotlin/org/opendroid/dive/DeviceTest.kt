package org.opendroid.dive

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.opendroid.dive.core.*

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun consentIsExplicitAndOptional() {
        compose.onNodeWithText("Start Coach").assertIsNotEnabled()
        compose.onNodeWithText("Review accessibility use").performScrollTo().performClick()
        compose.onNodeWithText("Decline").performClick()
        compose.onNodeWithText("Start Coach").assertIsNotEnabled()
    }
    @Test fun offlineDefaultAndModelSwitch() {
        compose.onNodeWithText("Offline").assertIsSelected()
        compose.onNodeWithText("OpenAI").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("OpenAI").assertIsSelected()
        compose.onNodeWithText("Offline").assertIsNotSelected()
        compose.onNodeWithText("Routine model ID", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Start Coach").assertIsNotEnabled()
    }
    @Test fun schemaIsPackaged() {
        assertEquals(AgentAction.Home, ActionSchema.decode("""{"action":{"type":"home"}}"""))
    }
    @Test fun pixelsMaskedBeforeEncode() {
        val frame = Bitmap.createBitmap(200,400,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val edit = UiNode(0,null,"EditText","",Box(30,100,100,180), editable = true)
        DefaultMasks.redact(frame, ScreenState("org.opendroid.practice",0,200,400,listOf(edit)),
            Rect(0,230,140,270))
        for (y in listOf(10,130,250,390)) assertEquals(Color.BLACK,frame.getPixel(50,y))
        assertEquals(Color.WHITE,frame.getPixel(160,200))
        frame.recycle()
    }
}
