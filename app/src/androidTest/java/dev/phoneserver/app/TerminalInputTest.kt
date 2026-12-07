package dev.phoneserver.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TerminalInputTest {
    @Test fun koreanCompositionCommitsOnceAndHardwareInputDoesNotReachDom() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val output=StringBuilder()
        inst.runOnMainSync {
            val view=TerminalWebView(inst.targetContext) { output.append(it) }
            val input=view.onCreateInputConnection(EditorInfo())
            input.setComposingText("ㅎ",1); input.setComposingText("하",1); input.setComposingText("한",1)
            input.commitText("한",1); input.finishComposingText()
            input.commitText("글",1); input.finishComposingText()
            input.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER))
            input.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER))
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_U))
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_U))
            input.deleteSurroundingText(1,0)
            view.destroy()
        }
        assertEquals("한글\ru\u007f",output.toString())
    }
}
