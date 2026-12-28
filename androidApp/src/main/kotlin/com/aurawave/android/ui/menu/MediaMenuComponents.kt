package com.aurawave.android.ui.menu

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import com.aurawave.android.ui.component.AdaptiveModalBottomSheet
import com.aurawave.shared.ui.components.MenuSheetColumn
import com.aurawave.shared.ui.components.ModalSheetState
import com.aurawave.shared.ui.components.rememberModalSheetState
import com.aurawave.shared.ui.menu.LocalContextMenuAnchor
import com.aurawave.shared.ui.menu.MediaContextMenu
import com.aurawave.shared.ui.menu.MediaMenuModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaMenuBottomSheet(
    onDismissRequest: () -> Unit,
    expanded: Boolean = true,
    scrollContent: Boolean = true,
    model: MediaMenuModel? = null,
    canDismiss: () -> Boolean = { true },
    sheetState: ModalSheetState =
        rememberModalSheetState(SheetValue.Hidden, confirmValueChange = { it != SheetValue.Hidden || canDismiss() }),
    content: @Composable ColumnScope.() -> Unit,
) {
    val dismiss = { if (canDismiss()) onDismissRequest() }
    val anchor = LocalContextMenuAnchor.current
    if (anchor.isMouseInput && model != null) {
        MediaContextMenu(model = model, expanded = expanded, offset = anchor.offset, onDismiss = dismiss)
        return
    }
    if (!expanded) return

    AdaptiveModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState) {
        if (scrollContent) MenuSheetColumn(content = content) else content()
    }
}
