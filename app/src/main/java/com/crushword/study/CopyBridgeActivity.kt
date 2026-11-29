package com.crushword.study

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.crushword.data.Preferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 前台透明页：只做写剪贴板 + Toast，然后 finish。规避 Android 10+ 后台剪贴板限制。 */
class CopyBridgeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cancelTransition()
        val word = intent.getStringExtra(EXTRA_WORD).orEmpty()
        val ph = intent.getStringExtra(EXTRA_PH).orEmpty()
        val def = intent.getStringExtra(EXTRA_DEF).orEmpty()
        lifecycleScope.launch {
            val template = Preferences.get(this@CopyBridgeActivity).copyTemplate.first()
            val text = template
                .replace("{word}", word)
                .replace("{ph}", ph)
                .replace("{def}", def)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("CrushWord", text.trim()))
            Toast.makeText(this@CopyBridgeActivity, "已复制：$word", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun cancelTransition() {
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val EXTRA_WORD = "word"
        const val EXTRA_PH = "ph"
        const val EXTRA_DEF = "def"
        fun start(context: Context, word: String, ph: String = "", def: String = "") {
            val i = Intent(context, CopyBridgeActivity::class.java)
                .putExtra(EXTRA_WORD, word)
                .putExtra(EXTRA_PH, ph)
                .putExtra(EXTRA_DEF, def)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        }
    }
}
