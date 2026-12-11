package app.absentmotion.ui.editor

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
internal fun <T> ColumnScope.DeskFolderContent(
    items: List<T>,
    query: String,
    texts: (T) -> Array<String>,
    key: (T) -> Any,
    tile: @Composable (T) -> Unit,
) {
    DeskGrid(Modifier.fillMaxWidth().weight(1f), top = query) {
        val visible = if (query.isBlank()) items else items.filter { matchesSearch(query, *texts(it)) }
        items(visible, key = key) { tile(it) }
    }
}
