package com.arphoto.capture.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.arphoto.capture.quality.QualityLevel
import com.arphoto.capture.quality.QualityReport

/** Always-visible capture quality chip: green, amber or red. */
@Composable
fun QualityChip(report: QualityReport, modifier: Modifier = Modifier) {
    val color = when (report.level) {
        QualityLevel.OK -> Color(0xFF2E7D32)
        QualityLevel.WARN -> Color(0xFFF9A825)
        QualityLevel.BLOCK -> Color(0xFFC62828)
    }
    Surface(
        color = color.copy(alpha = 0.92f),
        shape = RoundedCornerShape(50),
        modifier = modifier
    ) {
        Text(
            text = report.message,
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}
