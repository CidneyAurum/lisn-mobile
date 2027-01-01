package com.glass.lisn.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.glass.lisn.ui.theme.Accent

/** 无封面时的本地唱片，不访问图片服务。 */
@Composable
internal fun RecordArtwork() {
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xff2c7374), Color(0xff112a32)))),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize(.84f)) {
            val radius = size.minDimension / 2f
            val ink = Color(0xff090f13)
            val reflection = Color(0xff344951)
            drawCircle(Brush.linearGradient(listOf(ink, reflection, ink, ink, reflection, ink)), radius)
            for (i in 16..36) drawCircle(Color(0x183aa9b2), radius * i / 37f, style = Stroke(width = 1.3f))
            drawCircle(Accent, radius * .37f)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("聆", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = Color(0xff0a3436))
            Text("L I S N", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xff0a3436))
        }
    }
}
