package com.crushword.study

import android.appwidget.AppWidgetManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crushword.data.Candidate
import com.crushword.data.ProgressRepository
import kotlinx.coroutines.launch

/** 速览/卡片点击的只读详情：不改进度，只展示并发音。 */
class BrowseDetailActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val wordId = intent.getStringExtra(EXTRA_WORD_ID)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                DetailScreen(widgetId = widgetId, wordId = wordId, onClose = { finish() })
            }
        }
    }

    companion object {
        const val EXTRA_WIDGET_ID = "widgetId"
        const val EXTRA_WORD_ID = "wordId"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScreen(widgetId: Int, wordId: String?, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var card by remember { mutableStateOf<Candidate?>(null) }
    LaunchedEffect(widgetId, wordId) {
        val repo = ProgressRepository.get(context)
        card = if (wordId != null) repo.cardById(wordId) else repo.currentCard(widgetId)
    }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("速览详情") }, actions = { TextButton(onClick = onClose) { Text("关闭") } })
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(card?.w.orEmpty(), style = MaterialTheme.typography.displayMedium)
            Spacer(Modifier.height(12.dp))
            Text(card?.ph.orEmpty(), color = Color(0xFF9AA4B8), fontSize = 18.sp)
            Spacer(Modifier.height(28.dp))
            Text(
                card?.d.orEmpty(), fontSize = 20.sp, textAlign = TextAlign.Center,
                color = Color(0xFFE6E9F0),
            )
            Spacer(Modifier.height(40.dp))
            Button(onClick = {
                card?.let { scope.launch { SpeakActivity.start(context, it.w, it.wordId) } }
            }) { Text("🔊 朗读") }
        }
    }
}
