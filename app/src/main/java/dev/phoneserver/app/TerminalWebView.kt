package dev.phoneserver.app

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView

/** Android IME owns composition; xterm only renders output and handles selection. */
class TerminalWebView(context: Context, private val input: (String)->Unit) : WebView(context) {
    override fun onCheckIsTextEditor()=true
    private fun keyValue(event: KeyEvent): String? {
        val special=when(event.keyCode) {
            KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"
            KeyEvent.KEYCODE_DEL -> "\u007f"
            KeyEvent.KEYCODE_FORWARD_DEL -> "\u001b[3~"
            KeyEvent.KEYCODE_TAB -> "\t"
            KeyEvent.KEYCODE_ESCAPE -> "\u001b"
            KeyEvent.KEYCODE_DPAD_UP -> "\u001b[A"
            KeyEvent.KEYCODE_DPAD_DOWN -> "\u001b[B"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "\u001b[C"
            KeyEvent.KEYCODE_DPAD_LEFT -> "\u001b[D"
            else -> null
        }
        if(special!=null) return special
        val char=event.unicodeChar
        if(char<=0 || char>0x10ffff) return null
        var value=String(Character.toChars(char))
        if(event.isCtrlPressed && value.length==1) value=(value[0].uppercaseChar().code and 31).toChar().toString()
        if(event.isAltPressed) value="\u001b$value"
        return value
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val value=keyValue(event) ?: return super.dispatchKeyEvent(event)
        if(event.action==KeyEvent.ACTION_DOWN) input(value)
        return true
    }
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions=EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart=0; outAttrs.initialSelEnd=0
        return object: BaseInputConnection(this,true) {
            private val composing=SpannableStringBuilder()
            override fun getEditable(): Editable=composing
            private fun flush() { if(composing.isNotEmpty()) { val value=composing.toString(); composing.clear(); input(value) } }
            override fun commitText(text: CharSequence?,newCursorPosition: Int): Boolean {
                super.commitText(text,newCursorPosition); flush(); return true
            }
            override fun finishComposingText(): Boolean { super.finishComposingText(); flush(); return true }
            override fun deleteSurroundingText(beforeLength: Int,afterLength: Int): Boolean {
                if(composing.isNotEmpty()) return super.deleteSurroundingText(beforeLength,afterLength)
                if(beforeLength>0) input("\u007f".repeat(beforeLength.coerceAtMost(4096)))
                if(afterLength>0) input("\u001b[3~".repeat(afterLength.coerceAtMost(4096)))
                return true
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                val value=keyValue(event) ?: return false
                if(event.action==KeyEvent.ACTION_DOWN) { finishComposingText(); input(value) }
                return true
            }
            override fun performEditorAction(actionCode: Int): Boolean { finishComposingText(); input("\r"); return true }
        }
    }
}
