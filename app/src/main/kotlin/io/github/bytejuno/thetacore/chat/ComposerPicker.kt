package io.github.bytejuno.thetacore.chat

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract

/** Choosing an attachment is part of composing. Do not signal a Home gesture to the task
 * indicator when a picker covers the chat. Actual backgrounding still goes through onStop. */
internal fun <I, O> ActivityResultContract<I, O>.composerPicker(): ActivityResultContract<I, O> =
    object : ActivityResultContract<I, O>() {
        override fun createIntent(context: Context, input: I) =
            this@composerPicker.createIntent(context, input).addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)

        override fun parseResult(resultCode: Int, intent: Intent?) =
            this@composerPicker.parseResult(resultCode, intent)

        override fun getSynchronousResult(context: Context, input: I) =
            this@composerPicker.getSynchronousResult(context, input)
    }
