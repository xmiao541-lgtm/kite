package com.kite.proxy.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser

/**
 * 图标规格：优先使用 Material Rounded 图标（与 FlClash 的图标语言一致，实心、圆角、24dp 网格）；
 * Material 核心包里没有的图标（电源、地球、上下行、速度、文件夹等）用 24 网格路径自绘，
 * 同样按实心/圆头描边绘制，保证与 Material 图标观感统一。
 */
data class KiteIconSpec(
    val name: String,
    val vector: ImageVector? = null,
    val paths: List<String> = emptyList(),
    val filled: Boolean = false,
    val strokeWidth: Float = 2.0f,
) {
    companion object {
        fun material(name: String, vector: ImageVector) = KiteIconSpec(name = name, vector = vector)

        fun stroked(name: String, vararg paths: String, width: Float = 2.0f) =
            KiteIconSpec(name = name, paths = paths.toList(), filled = false, strokeWidth = width)

        fun filled(name: String, vararg paths: String) =
            KiteIconSpec(name = name, paths = paths.toList(), filled = true)
    }
}

@Composable
fun KiteIcon(
    icon: KiteIconSpec,
    contentDescription: String? = null,
    tint: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
) {
    val color = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurface else tint
    val vector = icon.vector
    if (vector != null) {
        Icon(
            imageVector = vector,
            contentDescription = contentDescription,
            tint = color,
            modifier = modifier,
        )
        return
    }
    Canvas(modifier) {
        val factor = size.minDimension / 24f
        val style = if (icon.filled) {
            Fill
        } else {
            Stroke(width = icon.strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        }
        scale(factor, factor, pivot = Offset.Zero) {
            icon.paths.forEach { d ->
                drawPath(PathParser().parsePathString(d).toPath(Path()), color, style = style)
            }
        }
    }
}

object KiteIcons {
    // ---- 品牌与状态 ----
    val Kite = KiteIconSpec.stroked(
        "kite",
        "M12 2.6L19.2 10.4L12 21.4L4.8 10.4Z",
        "M12 2.6V21.4",
        "M4.8 10.4H19.2",
    )
    val Power = KiteIconSpec.stroked(
        "power",
        "M12 3.4V11",
        "M7.4 6.5C5.3 8 4 10.4 4 13C4 17.4 7.6 21 12 21C16.4 21 20 17.4 20 13C20 10.4 18.7 8 16.6 6.5",
        width = 2.2f,
    )
    val Shield = KiteIconSpec.filled(
        "shield",
        "M12 2.4L20 5.6V11.6C20 16.3 16.7 20 12 21.6C7.3 20 4 16.3 4 11.6V5.6Z",
    )
    val Bolt = KiteIconSpec.filled(
        "bolt",
        "M13.4 2.4L5.4 13.2H10.9L9.8 21.6L18.6 10.4H12.8Z",
    )
    val Globe = KiteIconSpec.stroked(
        "globe",
        "M12 3.2A8.8 8.8 0 1 0 12 20.8A8.8 8.8 0 0 0 12 3.2Z",
        "M3.4 12H20.6",
        "M12 3.2C15.4 6.8 15.4 17.2 12 20.8",
        "M12 3.2C8.6 6.8 8.6 17.2 12 20.8",
        width = 1.8f,
    )
    val Gauge = KiteIconSpec.stroked(
        "gauge",
        "M4.2 17.5C4.2 13.2 7.7 9.7 12 9.7C16.3 9.7 19.8 13.2 19.8 17.5",
        "M12 15.2L15.9 10.5",
        width = 2.1f,
    )

    // ---- 导航 ----
    val Home = KiteIconSpec.material("home", Icons.Rounded.Home)
    val Nodes = KiteIconSpec.material("nodes", Icons.Rounded.List)
    val Subscription = KiteIconSpec.filled(
        "subscription",
        "M4 7C4 5.9 4.9 5 6 5H9.4L11.4 7.4H18C19.1 7.4 20 8.3 20 9.4V17C20 18.1 19.1 19 18 19H6C4.9 19 4 18.1 4 17Z",
    )
    val Settings = KiteIconSpec.material("settings", Icons.Rounded.Settings)

    // ---- 通用 ----
    val ChevronRight = KiteIconSpec.material("chevron_right", Icons.Rounded.KeyboardArrowRight)
    val ChevronDown = KiteIconSpec.material("chevron_down", Icons.Rounded.KeyboardArrowDown)
    val Check = KiteIconSpec.material("check", Icons.Rounded.Check)
    val Search = KiteIconSpec.material("search", Icons.Rounded.Search)
    val Close = KiteIconSpec.material("close", Icons.Rounded.Close)
    val Info = KiteIconSpec.material("info", Icons.Rounded.Info)
    val Warning = KiteIconSpec.material("warning", Icons.Rounded.Warning)
    val Refresh = KiteIconSpec.material("refresh", Icons.Rounded.Refresh)
    val Trash = KiteIconSpec.material("trash", Icons.Rounded.Delete)
    val ArrowLeft = KiteIconSpec.material("arrow_left", Icons.Rounded.ArrowBack)
    val Lock = KiteIconSpec.material("lock", Icons.Rounded.Lock)
    val Play = KiteIconSpec.material("play", Icons.Rounded.PlayArrow)
    val Pause = KiteIconSpec.stroked("pause", "M9 6V18", "M15 6V18", width = 3.0f)
    val Add = KiteIconSpec.material("add", Icons.Rounded.Add)
    val Star = KiteIconSpec.material("star", Icons.Rounded.Star)
    val Share = KiteIconSpec.material("share", Icons.Rounded.Share)
    val More = KiteIconSpec.material("more", Icons.Rounded.MoreVert)
    val Notifications = KiteIconSpec.material("notifications", Icons.Rounded.Notifications)
    val Person = KiteIconSpec.material("person", Icons.Rounded.Person)

    // ---- 业务 ----
    val Download = KiteIconSpec.stroked(
        "download",
        "M12 4V15",
        "M7.5 10.6L12 15.1L16.5 10.6",
        "M5 19.5H19",
        width = 2.1f,
    )
    val Upload = KiteIconSpec.stroked(
        "upload",
        "M12 15V4",
        "M7.5 8.4L12 3.9L16.5 8.4",
        "M5 19.5H19",
        width = 2.1f,
    )
    val Document = KiteIconSpec.stroked(
        "document",
        "M6.5 3.6H13.8L18.2 8V20.4H6.5Z",
        "M13.8 3.6V8H18.2",
        "M9.5 12.6H15.2",
        "M9.5 16.2H15.2",
    )
    val Sliders = KiteIconSpec.stroked(
        "sliders",
        "M4 7.5H20",
        "M4 16.5H20",
        "M9 5.3A2.2 2.2 0 1 1 9 9.7A2.2 2.2 0 1 1 9 5.3Z",
        "M15 14.3A2.2 2.2 0 1 1 15 18.7A2.2 2.2 0 1 1 15 14.3Z",
    )
    val Copy = KiteIconSpec.stroked(
        "copy",
        "M9 9H19V20H9Z",
        "M5 15.5V4H15.5",
    )
}
