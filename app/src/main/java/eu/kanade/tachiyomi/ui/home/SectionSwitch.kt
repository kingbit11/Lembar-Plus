package eu.kanade.tachiyomi.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Tab yang harus dibuka setelah pindah antara bagian komik dan anime. */
object SectionSwitch {
    var comicTab by mutableStateOf<Int?>(null)
    var animeTab by mutableStateOf<Int?>(null)
}
