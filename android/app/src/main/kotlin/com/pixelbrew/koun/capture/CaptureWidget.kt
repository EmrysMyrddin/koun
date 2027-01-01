package com.pixelbrew.koun.capture

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.pixelbrew.koun.R
import com.pixelbrew.koun.model.Recorder

/** "Capturer" on the home screen: tap to record, tap again to stop. */
class CaptureWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val capture by Recorder.capture.collectAsState()
            Content(recording = capture != null)
        }
    }

    @Composable
    private fun Content(recording: Boolean) {
        val label = if (recording) "Arrêter" else "Capturer"
        Row(
            GlanceModifier
                .fillMaxSize()
                .cornerRadius(28.dp)
                .background(ColorProvider(if (recording) DANGER else ACCENT))
                .clickable(actionStartActivity(CaptureActivity.intent(LocalContext.current)))
                .padding(horizontal = 16.dp)
                .semantics { contentDescription = if (recording) "Arrêter l'enregistrement" else "Enregistrer un message" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                ImageProvider(R.drawable.ic_mic),
                contentDescription = null,
                colorFilter = ColorFilter.tint(ColorProvider(Color.White)),
                modifier = GlanceModifier.size(24.dp),
            )
            Spacer(GlanceModifier.width(8.dp))
            Text(label, style = TextStyle(color = ColorProvider(Color.White), fontSize = 16.sp, fontWeight = FontWeight.Medium))
        }
    }

    companion object {
        private val ACCENT = Color(0xFF4353D9)
        private val DANGER = Color(0xFFC93A2E)

        /** The recording started or stopped: every widget follows. */
        suspend fun refresh(context: Context) = CaptureWidget().updateAll(context)
    }
}

class CaptureWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = CaptureWidget()
}
