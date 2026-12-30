package org.koitharu.kotatsu.explore.ui

import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.core.view.WindowInsetsCompat
import androidx.appcompat.view.ActionMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.compose.AndroidFragment
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.compose.ComposeHostBinding
import org.koitharu.kotatsu.core.ui.compose.ComposePageFragment
import org.koitharu.kotatsu.core.ui.list.ListSelectionController

/**
 * SauceReader Browse destination (0.1.2 layout, kept as-is per ZE): Sources tab embeds
 * the Explore source list; Extensions tab is an entry screen into the extension catalog.
 */
@AndroidEntryPoint
class BrowseFragment : ComposePageFragment() {

	override val selectionMenu = R.menu.mode_source

	private var exploreFragment: ExploreFragment? = null

	fun scrollToTop(smooth: Boolean) {
		exploreFragment?.scrollToTop(smooth)
	}

	/**
	 * Do not consume the insets: the embedded ExploreFragment needs the (nav-augmented)
	 * bottom inset for its list padding, otherwise the last sources stay hidden behind
	 * the floating bottom navigation pill and cannot be scrolled into view.
	 */
	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		super.onApplyWindowInsets(v, insets)
		return insets
	}

	// Selection lives in the embedded ExploreFragment; Browse itself has no selectable list.
	override fun onActionItemClicked(controller: ListSelectionController, mode: ActionMode?, item: MenuItem): Boolean = false

	override fun onViewBindingCreated(binding: ComposeHostBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		setPageContent {
			var selectedTab by rememberSaveable { mutableIntStateOf(0) }
			Column(modifier = Modifier.fillMaxSize()) {
				TabRow(selectedTabIndex = selectedTab) {
					Tab(
						selected = selectedTab == 0,
						onClick = { selectedTab = 0 },
						text = { Text(stringResource(R.string.sources)) },
					)
					Tab(
						selected = selectedTab == 1,
						onClick = { selectedTab = 1 },
						text = { Text(stringResource(R.string.extensions)) },
					)
				}
				Box(modifier = Modifier.fillMaxSize()) {
					if (selectedTab == 0) {
						AndroidFragment<ExploreFragment>(
							modifier = Modifier.fillMaxSize(),
						) { fragment ->
							exploreFragment = fragment
						}
					} else {
						ExtensionsEntry()
					}
				}
			}
		}
	}

	@Composable
	private fun ExtensionsEntry() {
		val bottomInset = pageInsets().bottom
		Column(
			modifier = Modifier
				.fillMaxSize()
				.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp + bottomInset),
			verticalArrangement = Arrangement.spacedBy(12.dp),
		) {
			Text(
				text = stringResource(R.string.manage_extensions_summary),
				style = MaterialTheme.typography.bodyLarge,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
			Button(
				onClick = { router.openSourcesCatalog() },
				modifier = Modifier.fillMaxWidth(),
			) {
				Text(stringResource(R.string.manage_extensions))
			}
			Button(
				onClick = { router.openExtensionStores() },
				modifier = Modifier.fillMaxWidth(),
			) {
				Text(stringResource(R.string.extension_stores))
			}
		}
	}
}
