package org.koitharu.kotatsu.favourites.ui.duplicates

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.sheet.BaseAdaptiveSheet
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.databinding.SheetDuplicatesBinding
import org.koitharu.kotatsu.settings.compose.DropSauceTheme
import javax.inject.Inject

/**
 * Library-wide duplicate scan with confirm-only merging, opened from the Favourites menu.
 * See [MergeDuplicatesViewModel] for the flow; the add-time warning is [DuplicatesSheet].
 */
@AndroidEntryPoint
class MergeDuplicatesSheet : BaseAdaptiveSheet<SheetDuplicatesBinding>() {

	@Inject
	lateinit var coil: ImageLoader

	private val viewModel by viewModels<MergeDuplicatesViewModel>()

	override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?): SheetDuplicatesBinding {
		return SheetDuplicatesBinding.inflate(inflater, container, false)
	}

	override fun onViewBindingCreated(binding: SheetDuplicatesBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		binding.composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		binding.composeView.setContent {
			DropSauceTheme {
				val state by viewModel.state.collectAsState()
				MergeDuplicatesContent(
					state = state,
					imageLoader = coil,
					onSelectKeeper = viewModel::selectKeeper,
					onMerge = viewModel::merge,
				)
			}
		}
		viewModel.state.observe(viewLifecycleOwner) { state ->
			// Dismissing mid-merge would leave the user guessing which copies survived.
			isCancelable = (state as? MergeDuplicatesState.Groups)?.mergingKey == null
		}
		viewModel.onMerged.observeEvent(viewLifecycleOwner) { title ->
			val context = context ?: return@observeEvent
			Toast.makeText(
				context,
				getString(R.string.merge_duplicates_done, title),
				Toast.LENGTH_LONG,
			).show()
		}
		viewModel.onError.observeEvent(viewLifecycleOwner) { e ->
			Toast.makeText(binding.root.context, e.getDisplayMessage(resources), Toast.LENGTH_LONG).show()
		}
	}

	override fun onStart() {
		super.onStart()
		expandExpressively()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		viewBinding?.root?.updatePadding(bottom = insets.getInsets(typeMask).bottom)
		return insets.consume(v, typeMask, bottom = true)
	}

	companion object {

		const val TAG = "merge_duplicates"
	}
}
