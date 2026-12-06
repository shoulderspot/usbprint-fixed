package com.usbprint.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.usbprint.core.CropEdit
import com.usbprint.core.CropHandle
import com.usbprint.core.CropRect

/** Drag the corners, edges or the inside of the frame. All touch maths lives in core/CropEdit (unit-tested). */
@Composable
fun CropEditor(image: ImageBitmap, crop: CropRect, onCrop: (CropRect) -> Unit, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(crop)
    val notify by rememberUpdatedState(onCrop)
    var handle by remember { mutableStateOf(CropHandle.NONE) }
    val slop = with(LocalDensity.current) { 30.dp.toPx() }.toDouble()

    BoxWithConstraints(modifier) {
        val boxW = constraints.maxWidth.toFloat(); val boxH = constraints.maxHeight.toFloat()
        val k = minOf(boxW / image.width, boxH / image.height)
        val iw = image.width * k; val ih = image.height * k
        val ox = (boxW - iw) / 2f; val oy = (boxH - ih) / 2f

        Canvas(Modifier.fillMaxSize().pointerInput(iw, ih) {
            detectDragGestures(
                onDragStart = { p -> handle = CropEdit.hit(p.x.toDouble(), p.y.toDouble(), current, ox.toDouble(), oy.toDouble(), iw.toDouble(), ih.toDouble(), slop) },
                onDragEnd = { handle = CropHandle.NONE },
                onDragCancel = { handle = CropHandle.NONE },
                onDrag = { change, d ->
                    change.consume()
                    if (handle != CropHandle.NONE) notify(CropEdit.drag(current, handle, d.x / iw.toDouble(), d.y / ih.toDouble()))
                }
            )
        }) {
            drawImage(image, dstOffset = IntOffset(ox.toInt(), oy.toInt()), dstSize = IntSize(iw.toInt(), ih.toInt()))
            val l = ox + (crop.l * iw).toFloat(); val r = ox + (crop.r * iw).toFloat()
            val t = oy + (crop.t * ih).toFloat(); val b = oy + (crop.b * ih).toFloat()
            val dim = Color(0xAA000000)
            drawRect(dim, Offset(ox, oy), Size(iw.toFloat(), t - oy))                       // top
            drawRect(dim, Offset(ox, b), Size(iw.toFloat(), oy + ih.toFloat() - b))          // bottom
            drawRect(dim, Offset(ox, t), Size(l - ox, b - t))                                // left
            drawRect(dim, Offset(r, t), Size(ox + iw.toFloat() - r, b - t))                  // right
            drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(width = 3f))
            for (i in 1..2) { // rule-of-thirds guides
                drawLine(Color(0x88FFFFFF), Offset(l + (r - l) * i / 3f, t), Offset(l + (r - l) * i / 3f, b), strokeWidth = 1f)
                drawLine(Color(0x88FFFFFF), Offset(l, t + (b - t) * i / 3f), Offset(r, t + (b - t) * i / 3f), strokeWidth = 1f)
            }
            for (cx in listOf(l, r)) for (cy in listOf(t, b)) drawCircle(Color.White, 14f, Offset(cx, cy))
        }
    }
}
