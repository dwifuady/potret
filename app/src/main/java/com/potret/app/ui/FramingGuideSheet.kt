package com.potret.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.potret.app.ui.theme.PotretColors

@Composable
fun FramingGuideContent() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "QUICK FRAMING GUIDE",
            color = PotretColors.MutedText,
            fontSize = 11.sp,
            letterSpacing = 1.8.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "4 simple habits — Smart Frame coaches these live as you shoot.",
            color = PotretColors.WarmWhite,
            fontSize = 14.sp
        )

        Spacer(modifier = Modifier.height(2.dp))

        GuideCard(
            title = "1. Rule of Thirds",
            rule = "Place your subject on one of the 4 cross points instead of dead center. Match the white dot into the hollow ring until it turns gold.",
            drawDiagram = { drawRuleOfThirdsDiagram() }
        )

        GuideCard(
            title = "2. Portrait Eye-Line",
            rule = "Put the person's eyes on the top horizontal third with just a small amount of space above their head.",
            drawDiagram = { drawPortraitEyeLineDiagram() }
        )

        GuideCard(
            title = "3. Straight Horizon",
            rule = "Tilt until the center level bar snaps gold. Place the horizon on the top or bottom third—never cutting the photo in half.",
            drawDiagram = { drawHorizonDiagram() }
        )

        GuideCard(
            title = "4. Follow the Light",
            rule = "Face your subject toward the window or sun. Avoid placing bright windows directly behind them unless you want a silhouette.",
            drawDiagram = { drawLightDiagram() }
        )

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun GuideCard(
    title: String,
    rule: String,
    drawDiagram: DrawScope.() -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PotretColors.Obsidian)
            .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Canvas(
            modifier = Modifier
                .size(width = 76.dp, height = 58.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF17171B))
                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(10.dp))
        ) {
            drawDiagram()
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = PotretColors.WarmWhite,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = rule,
                color = PotretColors.MutedText,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }
}

private fun DrawScope.drawRuleOfThirdsDiagram() {
    val grid = Color.White.copy(alpha = 0.22f)
    val w = size.width; val h = size.height
    drawLine(grid, Offset(w / 3f, 0f), Offset(w / 3f, h), 1.dp.toPx())
    drawLine(grid, Offset(w * 2f / 3f, 0f), Offset(w * 2f / 3f, h), 1.dp.toPx())
    drawLine(grid, Offset(0f, h / 3f), Offset(w, h / 3f), 1.dp.toPx())
    drawLine(grid, Offset(0f, h * 2f / 3f), Offset(w, h * 2f / 3f), 1.dp.toPx())

    val pts = listOf(
        Offset(w / 3f, h / 3f),
        Offset(w * 2f / 3f, h / 3f),
        Offset(w / 3f, h * 2f / 3f),
        Offset(w * 2f / 3f, h * 2f / 3f)
    )
    pts.forEachIndexed { idx, p ->
        drawCircle(
            color = if (idx == 1) PotretColors.FocusGold else PotretColors.FocusGold.copy(alpha = 0.45f),
            radius = if (idx == 1) 4.5.dp.toPx() else 2.5.dp.toPx(),
            center = p
        )
    }
    drawCircle(
        color = PotretColors.FocusGold,
        radius = 8.dp.toPx(),
        center = pts[1],
        style = Stroke(width = 1.3.dp.toPx())
    )
}

private fun DrawScope.drawPortraitEyeLineDiagram() {
    val w = size.width; val h = size.height
    drawLine(PotretColors.FocusGold.copy(alpha = 0.8f), Offset(0f, h * 0.34f), Offset(w, h * 0.34f), 1.2.dp.toPx())
    drawCircle(
        color = Color.White.copy(alpha = 0.22f),
        radius = 11.dp.toPx(),
        center = Offset(w * 0.5f, h * 0.38f)
    )
    val shoulders = Path().apply {
        moveTo(w * 0.22f, h)
        quadraticTo(w * 0.5f, h * 0.56f, w * 0.78f, h)
        close()
    }
    drawPath(shoulders, color = Color.White.copy(alpha = 0.16f))
    drawCircle(PotretColors.FocusGold, radius = 2.dp.toPx(), center = Offset(w * 0.44f, h * 0.34f))
    drawCircle(PotretColors.FocusGold, radius = 2.dp.toPx(), center = Offset(w * 0.56f, h * 0.34f))
}

private fun DrawScope.drawHorizonDiagram() {
    val w = size.width; val h = size.height
    val groundY = h * 0.68f
    drawLine(PotretColors.FocusGold, Offset(0f, groundY), Offset(w, groundY), 1.5.dp.toPx())
    val hill = Path().apply {
        moveTo(0f, groundY)
        lineTo(w * 0.35f, h * 0.44f)
        lineTo(w * 0.62f, groundY)
        lineTo(w * 0.80f, h * 0.50f)
        lineTo(w, groundY)
        close()
    }
    drawPath(hill, color = Color.White.copy(alpha = 0.18f))
    drawCircle(PotretColors.FocusGold.copy(alpha = 0.75f), radius = 4.dp.toPx(), center = Offset(w * 0.72f, h * 0.26f))
}

private fun DrawScope.drawLightDiagram() {
    val w = size.width; val h = size.height
    drawCircle(PotretColors.FocusGold, radius = 5.dp.toPx(), center = Offset(w * 0.18f, h * 0.24f))
    val rayColor = PotretColors.FocusGold.copy(alpha = 0.55f)
    drawLine(rayColor, Offset(w * 0.26f, h * 0.30f), Offset(w * 0.48f, h * 0.48f), 1.2.dp.toPx())
    drawLine(rayColor, Offset(w * 0.23f, h * 0.38f), Offset(w * 0.44f, h * 0.58f), 1.2.dp.toPx())
    drawCircle(Color.White.copy(alpha = 0.32f), radius = 9.dp.toPx(), center = Offset(w * 0.64f, h * 0.56f))
    drawCircle(PotretColors.FocusGold.copy(alpha = 0.65f), radius = 3.dp.toPx(), center = Offset(w * 0.58f, h * 0.54f))
}
