package net.calibredroid.ui.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.calibredroid.local.CategoryField
import net.calibredroid.local.CategoryItem
import net.calibredroid.ui.theme.CalibredroidTheme

@Composable
fun BrowseRoute(
    viewModel: BrowseViewModel,
    onBack: () -> Unit,
    /** Called with the library search for the picked author, series, tag… */
    onPick: (query: String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    BrowseScreen(
        uiState = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onPick = { item -> onPick(BrowseViewModel.queryFor(state.field, item)) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(
    uiState: BrowseUiState,
    onAction: (BrowseAction) -> Unit,
    onBack: () -> Unit,
    onPick: (CategoryItem) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Browse") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ScrollableTabRow(selectedTabIndex = BROWSE_FIELDS.indexOf(uiState.field).coerceAtLeast(0), edgePadding = 8.dp) {
                BROWSE_FIELDS.forEach { field ->
                    Tab(
                        selected = field == uiState.field,
                        onClick = { onAction(BrowseAction.SelectField(field)) },
                        text = { Text(field.label) },
                    )
                }
            }
            OutlinedTextField(
                value = uiState.filter,
                onValueChange = { onAction(BrowseAction.SetFilter(it)) },
                placeholder = { Text("Filter ${uiState.field.label.lowercase()}") },
                leadingIcon = { Icon(Icons.Default.FilterList, contentDescription = null) },
                trailingIcon = {
                    if (uiState.filter.isNotEmpty()) IconButton(onClick = { onAction(BrowseAction.SetFilter("")) }) {
                        Icon(Icons.Default.Clear, contentDescription = "Clear filter")
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )
            when (val items = uiState.items) {
                BrowseItems.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                is BrowseItems.Error -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(items.message, color = MaterialTheme.colorScheme.error)
                    Button(onClick = { onAction(BrowseAction.Retry) }, modifier = Modifier.padding(top = 12.dp)) { Text("Retry") }
                }
                is BrowseItems.Success -> {
                    val visible = uiState.visible
                    if (visible.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                if (items.items.isEmpty()) "No ${uiState.field.label.lowercase()} in this library" else "Nothing matches the filter",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(visible, key = { it.name }) { item ->
                                ListItem(
                                    headlineContent = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                    trailingContent = {
                                        Text("${item.count}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    },
                                    modifier = Modifier.clickable { onPick(item) },
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun BrowseScreenPreview() {
    CalibredroidTheme {
        BrowseScreen(
            uiState = BrowseUiState(
                field = CategoryField.AUTHORS,
                items = BrowseItems.Success(listOf(CategoryItem("Isaac Asimov", 12, 4.0), CategoryItem("Octavia E. Butler", 3, 0.0))),
            ),
            onAction = {},
            onBack = {},
            onPick = {},
        )
    }
}
