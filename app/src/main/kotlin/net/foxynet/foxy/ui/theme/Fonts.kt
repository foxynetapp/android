package net.foxynet.foxy.ui.theme

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import net.foxynet.foxy.R

/** Geist (UI), Geist Mono (addresses, logs, numbers in tables), Vazirmatn (Persian): variable fonts, bundled. */
@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int) = FontFamily(
    listOf(400, 500, 600, 700).map { w ->
        Font(res, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    },
)

object Fonts {
    val sans = variable(R.font.geist)
    val mono = variable(R.font.geist_mono)
    val persian = variable(R.font.vazirmatn)
}
