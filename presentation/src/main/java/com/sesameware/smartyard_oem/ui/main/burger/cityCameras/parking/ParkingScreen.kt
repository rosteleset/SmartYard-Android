package com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.sesameware.domain.model.response.ParkingArea
import com.sesameware.domain.model.response.ParkingDetail
import com.sesameware.domain.model.response.ParkingPoint
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.freeText
import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.updatedText
import com.sesameware.smartyard_oem.ui.main.settings.accessAddress.detailGateAccess.compose.BrandedOutlinedButton
import com.sesameware.smartyard_oem.ui.main.settings.accessAddress.detailGateAccess.compose.HeroScreen
import com.sesameware.smartyard_oem.ui.rememberBottomNavInsets
import org.threeten.bp.LocalDateTime
import kotlin.math.roundToInt

// Same look as the "Result" view of the web "Парковка" tab
private val FreeSpaceColor = Color(0xFF28A745)
private const val FREE_SPACE_FILL_ALPHA = 0.35f
private val AreaColor = Color.White

@Composable
fun ParkingScreen(
    title: String,
    subtitle: String,
    state: ParkingState,
    onBackClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onRouteClick: (() -> Unit)?, // null when the camera has no coordinates
    modifier: Modifier = Modifier
) {
    HeroScreen(
        title = title,
        subtitle = subtitle,
        onBackClick = onBackClick,
        modifier = modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = 40.dp, end = 16.dp, bottom = 16.dp + rememberBottomNavInsets()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (state) {
                is ParkingState.Content -> ParkingContent(state.detail, state.frame)
                ParkingState.Unavailable -> ParkingUnavailable(onBackClick)
                ParkingState.Loading, ParkingState.Error -> Unit
            }
            if (state is ParkingState.Content || state is ParkingState.Error) {
                Spacer(modifier = Modifier.height(4.dp))
                if (onRouteClick != null) {
                    BrandedOutlinedButton(
                        title = stringResource(R.string.parking_route),
                        onClick = onRouteClick,
                        modifier = Modifier
                    )
                }
                ParkingButton(stringResource(R.string.parking_refresh), onRefreshClick)
            }
        }
    }
}

@Composable
private fun ParkingContent(detail: ParkingDetail, frame: Bitmap) {
    val resources = LocalContext.current.resources
    val now = LocalDateTime.now()
    val summary = detail.summary
    val isOld = summary.isOld(now)

    Column {
        Text(
            text = summary.freeText(resources),
            color = colorResource(if (isOld) R.color.no_accent else R.color.marker_parking),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = summary.updatedText(resources, now),
            color = colorResource(R.color.no_accent),
            fontSize = 14.sp
        )
        if (isOld) {
            Text(
                text = stringResource(R.string.parking_old_warning),
                color = colorResource(R.color.no_accent),
                fontSize = 14.sp
            )
        }
    }

    ParkingFrame(detail, frame)

    detail.areas.forEach { area -> AreaItem(area) }
}

@Composable
private fun ParkingFrame(detail: ParkingDetail, frame: Bitmap) {
    val image = remember(frame) { frame.asImageBitmap() }
    // Zoom survives a refresh unless the frame size changes
    var zoom by remember(detail.frameWidth, detail.frameHeight) { mutableStateOf(ZoomState()) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(detail.frameWidth.toFloat() / detail.frameHeight)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black)
            .pointerInput(detail.frameWidth, detail.frameHeight) {
                // Pinch always zooms; a single finger pans only when zoomed in, so the page still scrolls at 1x
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.size > 1 || zoom.scale > MIN_ZOOM) {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            zoom = zoom.transform(
                                centroid = event.calculateCentroid(useCurrent = false) - center,
                                pan = event.calculatePan(),
                                zoom = event.calculateZoom(),
                                viewSize = size.toSize()
                            )
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(detail.frameWidth, detail.frameHeight) {
                detectTapGestures(onDoubleTap = { tap ->
                    val center = Offset(size.width / 2f, size.height / 2f)
                    zoom = zoom.toggle(tap - center, size.toSize())
                })
            }
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.offset.x
                    translationY = zoom.offset.y
                }
        ) {
            val transform = FrameTransform(detail.frameWidth, detail.frameHeight, size)
            drawImage(
                image = image,
                dstOffset = IntOffset(transform.frameOffset.x.roundToInt(), transform.frameOffset.y.roundToInt()),
                dstSize = IntSize(transform.frameSize.width.roundToInt(), transform.frameSize.height.roundToInt()),
                filterQuality = FilterQuality.Medium
            )
            // Lines and names keep their on-screen size at any zoom
            val lineWidth = 1.5.dp.toPx() / zoom.scale
            detail.areas.forEach { area ->
                area.freeSpaces.forEach { space ->
                    val path = polygonPath(space, transform)
                    drawPath(path, FreeSpaceColor.copy(alpha = FREE_SPACE_FILL_ALPHA))
                    drawPath(path, FreeSpaceColor, style = Stroke(width = lineWidth))
                }
                drawPath(polygonPath(area.points, transform), AreaColor, style = Stroke(width = lineWidth))
            }
            detail.areas.forEach { area -> drawAreaName(area, transform, 12.sp.toPx() / zoom.scale) }
        }
    }
}

private fun polygonPath(points: List<ParkingPoint>, transform: FrameTransform): Path = Path().apply {
    points.forEachIndexed { index, point ->
        val p = transform.toView(point.x, point.y)
        if (index == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
    }
    close()
}

// The name is drawn at the top-left corner of the Area outline
private fun DrawScope.drawAreaName(area: ParkingArea, transform: FrameTransform, textSize: Float) {
    val corner = area.points.minByOrNull { it.x + it.y } ?: return
    val position = transform.toView(corner.x, corner.y)
    val paint = Paint().apply {
        color = android.graphics.Color.WHITE
        isAntiAlias = true
        typeface = Typeface.DEFAULT_BOLD
        this.textSize = textSize
        setShadowLayer(textSize / 4, 0f, 0f, android.graphics.Color.BLACK)
    }
    drawContext.canvas.nativeCanvas.drawText(area.name, position.x + textSize / 3, position.y + textSize * 1.2f, paint)
}

@Composable
private fun AreaItem(area: ParkingArea) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colorResource(R.color.light_background))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.parking_area_free, area.name, area.free, area.capacity),
            color = colorResource(R.color.accent),
            fontSize = 14.sp
        )
    }
}

@Composable
private fun ParkingUnavailable(onBackClick: () -> Unit) {
    Text(
        text = stringResource(R.string.parking_unavailable),
        color = colorResource(R.color.accent),
        fontSize = 17.sp,
        modifier = Modifier.padding(vertical = 8.dp)
    )
    Spacer(modifier = Modifier.height(4.dp))
    ParkingButton(stringResource(R.string.parking_back), onBackClick)
}

@Composable
private fun ParkingButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            backgroundColor = colorResource(R.color.brand),
            contentColor = colorResource(R.color.on_filled)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(57.dp) // same as BrandedOutlinedButton
    ) {
        Text(text = text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}
