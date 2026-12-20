package cl.caparazonpizza.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Bosque = Color(0xFF214737)
internal val Lima = Color(0xFFDDF2BF)
internal val Crema = Color(0xFFF8F5ED)
internal val Papel = Color(0xFFFFFDF7)

private val colores = lightColorScheme(
    primary = Bosque,
    onPrimary = Color.White,
    primaryContainer = Lima,
    onPrimaryContainer = Color(0xFF19371E),
    secondary = Color(0xFF805539),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF6E3D1),
    onSecondaryContainer = Color(0xFF4C2D1F),
    background = Crema,
    onBackground = Color(0xFF242B22),
    surface = Papel,
    onSurface = Color(0xFF242B22),
    surfaceVariant = Color(0xFFEBEEE2),
    onSurfaceVariant = Color(0xFF495247),
    outline = Color(0xFF737E71),
    outlineVariant = Color(0xFFDBDFD3),
    error = Color(0xFF9C3326),
    errorContainer = Color(0xFFFFDAD3),
    onErrorContainer = Color(0xFF410800)
)

@Composable
fun TemaPizza(contenido: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = colores,
        typography = Typography(
            displaySmall = TextStyle(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 40.sp,
                lineHeight = 46.sp
            ),
            headlineMedium = TextStyle(
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 29.sp,
                lineHeight = 35.sp
            ),
            titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
            titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 24.sp)
        ),
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp)
        ),
        content = contenido
    )
}
