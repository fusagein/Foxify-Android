package app.foxify.vpn.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Authentic `@tabler/icons` v3.28.1 (`https://tabler.io/icons`, MIT License)
 * 24x24 SVG vector icons parsed directly from upstream SVG `<path d="...">` data.
 * License notice bundled at `assets/notices/TABLER-LICENSE.txt`.
 */
object TablerIcons {

    private fun outlineIcon(
        name: String,
        vararg paths: String,
        strokeWidth: Float = 2f
    ): ImageVector {
        val builder = ImageVector.Builder(
            name = "Tabler.$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        )
        val strokeBrush = SolidColor(Color.White)
        for (p in paths) {
            val nodes = PathParser().parsePathString(p).toNodes()
            builder.addPath(
                pathData = nodes,
                pathFillType = PathFillType.NonZero,
                fill = null,
                stroke = strokeBrush,
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
        return builder.build()
    }

    private fun filledIcon(name: String, vararg paths: String): ImageVector {
        val builder = ImageVector.Builder(
            name = "TablerFilled.$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        )
        val fillBrush = SolidColor(Color.White)
        for (p in paths) {
            val nodes = PathParser().parsePathString(p).toNodes()
            builder.addPath(
                pathData = nodes,
                pathFillType = PathFillType.NonZero,
                fill = fillBrush,
                stroke = null
            )
        }
        return builder.build()
    }

    // Navigation
    val Shield: ImageVector by lazy {
        outlineIcon(
            "shield",
            "M12 3a12 12 0 0 0 8.5 3a12 12 0 0 1 -8.5 15a12 12 0 0 1 -8.5 -15a12 12 0 0 0 8.5 -3"
        )
    }

    val ShieldCheck: ImageVector by lazy {
        outlineIcon(
            "shield-check",
            "M11.46 20.846a12 12 0 0 1 -7.96 -14.846a12 12 0 0 0 8.5 -3a12 12 0 0 0 8.5 3a12 12 0 0 1 -.09 7.06",
            "M15 19l2 2l4 -4"
        )
    }

    val World: ImageVector by lazy {
        outlineIcon(
            "world",
            "M3 12a9 9 0 1 0 18 0a9 9 0 0 0 -18 0",
            "M3.6 9h16.8",
            "M3.6 15h16.8",
            "M11.5 3a17 17 0 0 0 0 18",
            "M12.5 3a17 17 0 0 1 0 18"
        )
    }

    val ChartBar: ImageVector by lazy {
        outlineIcon(
            "chart-bar",
            "M3 13a1 1 0 0 1 1 -1h4a1 1 0 0 1 1 1v6a1 1 0 0 1 -1 1h-4a1 1 0 0 1 -1 -1z",
            "M15 9a1 1 0 0 1 1 -1h4a1 1 0 0 1 1 1v10a1 1 0 0 1 -1 1h-4a1 1 0 0 1 -1 -1z",
            "M9 5a1 1 0 0 1 1 -1h4a1 1 0 0 1 1 1v14a1 1 0 0 1 -1 1h-4a1 1 0 0 1 -1 -1z",
            "M4 20h14"
        )
    }

    val Settings: ImageVector by lazy {
        outlineIcon(
            "settings",
            "M10.325 4.317c.426 -1.756 2.924 -1.756 3.35 0a1.724 1.724 0 0 0 2.573 1.066c1.543 -.94 3.31 .826 2.37 2.37a1.724 1.724 0 0 0 1.065 2.572c1.756 .426 1.756 2.924 0 3.35a1.724 1.724 0 0 0 -1.066 2.573c.94 1.543 -.826 3.31 -2.37 2.37a1.724 1.724 0 0 0 -2.572 1.065c-.426 1.756 -2.924 1.756 -3.35 0a1.724 1.724 0 0 0 -2.573 -1.066c-1.543 .94 -3.31 -.826 -2.37 -2.37a1.724 1.724 0 0 0 -1.065 -2.572c-1.756 -.426 -1.756 -2.924 0 -3.35a1.724 1.724 0 0 0 1.066 -2.573c-.94 -1.543 .826 -3.31 2.37 -2.37c1 .608 2.296 .07 2.572 -1.065z",
            "M9 12a3 3 0 1 0 6 0a3 3 0 0 0 -6 0"
        )
    }

    // Power & Throughput
    val Power: ImageVector by lazy {
        outlineIcon(
            "power",
            "M7 6a7.75 7.75 0 1 0 10 0",
            "M12 4l0 8",
            strokeWidth = 2.2f
        )
    }

    val ArrowDown: ImageVector by lazy {
        outlineIcon(
            "arrow-down",
            "M12 5l0 14",
            "M18 13l-6 6",
            "M6 13l6 6",
            strokeWidth = 2.2f
        )
    }

    val ArrowUp: ImageVector by lazy {
        outlineIcon(
            "arrow-up",
            "M12 5l0 14",
            "M18 11l-6 -6",
            "M6 11l6 -6",
            strokeWidth = 2.2f
        )
    }

    val Bolt: ImageVector by lazy {
        outlineIcon(
            "bolt",
            "M13 3l0 7l6 0l-8 11l0 -7l-6 0l8 -11"
        )
    }

    // Chevrons
    val ChevronRight: ImageVector by lazy {
        outlineIcon("chevron-right", "M9 6l6 6l-6 6")
    }

    val ChevronLeft: ImageVector by lazy {
        outlineIcon("chevron-left", "M15 6l-6 6l6 6")
    }

    val ChevronDown: ImageVector by lazy {
        outlineIcon("chevron-down", "M6 9l6 6l6 -6")
    }

    val ChevronUp: ImageVector by lazy {
        outlineIcon("chevron-up", "M6 15l6 -6l6 6")
    }

    // Server Directory & Actions
    val Search: ImageVector by lazy {
        outlineIcon(
            "search",
            "M10 10m-7 0a7 7 0 1 0 14 0a7 7 0 1 0 -14 0",
            "M21 21l-6 -6"
        )
    }

    val ArrowsSort: ImageVector by lazy {
        outlineIcon(
            "arrows-sort",
            "M3 9l4 -4l4 4m-4 -4v14",
            "M21 15l-4 4l-4 -4m4 4v-14"
        )
    }

    val Refresh: ImageVector by lazy {
        outlineIcon(
            "refresh",
            "M20 11a8.1 8.1 0 0 0 -15.5 -2m-.5 -4v4h4",
            "M4 13a8.1 8.1 0 0 0 15.5 2m.5 4v-4h-4"
        )
    }

    val Activity: ImageVector by lazy {
        outlineIcon(
            "activity",
            "M3 12h4l3 8l4 -16l3 8h4"
        )
    }

    val Star: ImageVector by lazy {
        outlineIcon(
            "star",
            "M12 17.75l-6.172 3.245l1.179 -6.873l-5 -4.867l6.9 -1l3.086 -6.253l3.086 6.253l6.9 1l-5 4.867l1.179 6.873z"
        )
    }

    val StarFilled: ImageVector by lazy {
        filledIcon(
            "star-filled",
            "M8.243 7.34l-6.38 .925l-.113 .023a1 1 0 0 0 -.44 1.684l4.622 4.499l-1.09 6.355l-.013 .11a1 1 0 0 0 1.464 .944l5.706 -3l5.693 3l.1 .046a1 1 0 0 0 1.352 -1.1l-1.091 -6.355l4.624 -4.5l.078 -.085a1 1 0 0 0 -.633 -1.62l-6.38 -.926l-2.852 -5.78a1 1 0 0 0 -1.794 0l-2.853 5.78z"
        )
    }

    // Logs, Account & Settings Groups
    val Copy: ImageVector by lazy {
        outlineIcon(
            "copy",
            "M7 7m0 2.667a2.667 2.667 0 0 1 2.667 -2.667h8.666a2.667 2.667 0 0 1 2.667 2.667v8.666a2.667 2.667 0 0 1 -2.667 2.667h-8.666a2.667 2.667 0 0 1 -2.667 -2.667z",
            "M4.012 16.737a2.005 2.005 0 0 1 -1.012 -1.737v-10c0 -1.1 .9 -2 2 -2h10c.75 0 1.158 .385 1.5 1"
        )
    }

    val Trash: ImageVector by lazy {
        outlineIcon(
            "trash",
            "M4 7l16 0",
            "M10 11l0 6",
            "M14 11l0 6",
            "M5 7l1 12a2 2 0 0 0 2 2h8a2 2 0 0 0 2 -2l1 -12",
            "M9 7v-3a1 1 0 0 1 1 -1h4a1 1 0 0 1 1 1v3"
        )
    }

    val User: ImageVector by lazy {
        outlineIcon(
            "user",
            "M8 7a4 4 0 1 0 8 0a4 4 0 0 0 -8 0",
            "M6 21v-2a4 4 0 0 1 4 -4h4a4 4 0 0 1 4 4v2"
        )
    }

    val Logout: ImageVector by lazy {
        outlineIcon(
            "logout",
            "M14 8v-2a2 2 0 0 0 -2 -2h-7a2 2 0 0 0 -2 2v12a2 2 0 0 0 2 2h7a2 2 0 0 0 2 -2v-2",
            "M9 12h12l-3 -3",
            "M18 15l3 -3"
        )
    }

    val Login: ImageVector by lazy {
        outlineIcon(
            "login",
            "M15 8v-2a2 2 0 0 0 -2 -2h-7a2 2 0 0 0 -2 2v12a2 2 0 0 0 2 2h7a2 2 0 0 0 2 -2v-2",
            "M21 12h-13l3 -3",
            "M11 15l-3 -3"
        )
    }

    val Adjustments: ImageVector by lazy {
        outlineIcon(
            "adjustments",
            "M4 10a2 2 0 1 0 4 0a2 2 0 0 0 -4 0",
            "M6 4v4",
            "M6 12v8",
            "M10 16a2 2 0 1 0 4 0a2 2 0 0 0 -4 0",
            "M12 4v10",
            "M12 18v2",
            "M16 7a2 2 0 1 0 4 0a2 2 0 0 0 -4 0",
            "M18 4v1",
            "M18 9v11"
        )
    }

    val Server: ImageVector by lazy {
        outlineIcon(
            "server",
            "M3 4m0 3a3 3 0 0 1 3 -3h12a3 3 0 0 1 3 3v2a3 3 0 0 1 -3 3h-12a3 3 0 0 1 -3 -3z",
            "M3 12m0 3a3 3 0 0 1 3 -3h12a3 3 0 0 1 3 3v2a3 3 0 0 1 -3 3h-12a3 3 0 0 1 -3 -3z",
            "M7 8l0 .01",
            "M7 16l0 .01"
        )
    }

    val License: ImageVector by lazy {
        outlineIcon(
            "license",
            "M15 21h-9a3 3 0 0 1 -3 -3v-1h10v2a2 2 0 0 0 4 0v-14a2 2 0 1 1 2 2h-2m2 -4h-11a3 3 0 0 0 -3 3v11",
            "M9 7l4 0",
            "M9 11l4 0"
        )
    }

    val ExternalLink: ImageVector by lazy {
        outlineIcon(
            "external-link",
            "M12 6h-6a2 2 0 0 0 -2 2v10a2 2 0 0 0 2 2h10a2 2 0 0 0 2 -2v-6",
            "M11 13l9 -9",
            "M15 4h5v5"
        )
    }

    val Lock: ImageVector by lazy {
        outlineIcon(
            "lock",
            "M5 13a2 2 0 0 1 2 -2h10a2 2 0 0 1 2 2v6a2 2 0 0 1 -2 2h-10a2 2 0 0 1 -2 -2v-6z",
            "M11 16a1 1 0 1 0 2 0a1 1 0 0 0 -2 0",
            "M8 11v-4a4 4 0 1 1 8 0v4"
        )
    }

    val Mail: ImageVector by lazy {
        outlineIcon(
            "mail",
            "M3 7a2 2 0 0 1 2 -2h14a2 2 0 0 1 2 2v10a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-10z",
            "M3 7l9 6l9 -6"
        )
    }

    val BrandGoogle: ImageVector by lazy {
        outlineIcon(
            "brand-google",
            "M20.945 11a9 9 0 1 1 -3.284 -5.997l-2.655 2.392a5.5 5.5 0 1 0 2.119 6.605h-4.125v-3h7.945z"
        )
    }

    val Key: ImageVector by lazy {
        outlineIcon(
            "key",
            "M16.555 3.843l3.602 3.602a2.877 2.877 0 0 1 0 4.069l-2.643 2.643a2.877 2.877 0 0 1 -4.069 0l-.301 -.301l-6.558 6.558a2 2 0 0 1 -1.239 .578l-.175 .008h-1.172a1 1 0 0 1 -.993 -.883l-.007 -.117v-1.172a2 2 0 0 1 .467 -1.284l.119 -.13l.414 -.414h2v-2h2v-2l2.144 -2.144l-.301 -.301a2.877 2.877 0 0 1 0 -4.069l2.643 -2.643a2.877 2.877 0 0 1 4.069 0z",
            "M15 9h.01"
        )
    }

    val Check: ImageVector by lazy {
        outlineIcon("check", "M5 12l5 5l10 -10", strokeWidth = 2.4f)
    }

    val X: ImageVector by lazy {
        outlineIcon("x", "M18 6l-12 12", "M6 6l12 12", strokeWidth = 2.2f)
    }

    val AlertTriangle: ImageVector by lazy {
        outlineIcon(
            "alert-triangle",
            "M12 9v4",
            "M10.363 3.591l-8.106 13.534a1.914 1.914 0 0 0 1.636 2.871h16.214a1.914 1.914 0 0 0 1.636 -2.87l-8.106 -13.536a1.914 1.914 0 0 0 -3.274 0z",
            "M12 16h.01"
        )
    }
}

@Composable
fun TablerIcon(
    icon: ImageVector,
    tint: Color,
    size: Dp = 20.dp,
    contentDescription: String? = null,
    modifier: Modifier = Modifier
) {
    Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size)
    )
}
