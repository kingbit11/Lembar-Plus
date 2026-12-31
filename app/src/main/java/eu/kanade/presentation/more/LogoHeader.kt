package eu.kanade.presentation.more

import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.R

@Composable
fun LogoHeader(
    iconPadding: PaddingValues = PaddingValues(),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(iconPadding)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.onSurface) {
            Icon(
                painter = painterResource(R.drawable.ic_mihon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .padding(12.dp)
                    .size(48.dp),
            )
        }
        Column(modifier = Modifier.padding(start = 16.dp)) {
            Text("Lembar Plus", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Baca komik & manhwa dengan tenang", style = MaterialTheme.typography.bodySmall)
            Text("oleh kingbit11 · berbasis Mihon & Animiru (GPL-3.0)", style = MaterialTheme.typography.labelSmall)
        }
    }
}
