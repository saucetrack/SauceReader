package org.koitharu.kotatsu.core.os

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Document picker that opens in the Downloads folder. Backup files (.tachibk, .proto.gz,
 * .bk.zip) have no registered MIME type, so they are invisible in the picker's Recent view,
 * and backups left inside another app's Android/data folder are hidden from other apps by
 * scoped storage. Landing in Downloads puts users where a copied backup is actually visible.
 * Launchers pass a single wildcard MIME type: pairing it with application wildcard in EXTRA_MIME_TYPES
 * made Samsung Files filter out unknown extensions (.tachibk/.proto.gz) entirely. The
 * initial URI is a tree document URI for primary:Download, the form Samsung Files honours
 * for ACTION_OPEN_DOCUMENT.
 */
class OpenDocumentDownloadsContract : ActivityResultContracts.OpenDocument() {

	override fun createIntent(context: Context, input: Array<String>): Intent {
		return super.createIntent(context, input).apply {
			putExtra(
				DocumentsContract.EXTRA_INITIAL_URI,
				DocumentsContract.buildTreeDocumentUri(
					EXTERNAL_STORAGE_AUTHORITY,
					"primary:Download",
				),
			)
		}
	}

	private companion object {
		const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
	}
}
