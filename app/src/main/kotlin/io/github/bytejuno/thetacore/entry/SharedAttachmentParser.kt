package io.github.bytejuno.thetacore.entry

import android.content.ContentResolver
import android.net.Uri
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** Runs exclusively inside the existing disposable document parser process and its watchdog. */
internal fun writeSharedAttachmentResult(resolver: ContentResolver, uri: Uri, scratch: File, output: DataOutputStream) {
    val attachment = try {
        if (resolver.getType(uri)?.startsWith("image/") == true) {
            val bytes = resolver.openInputStream(uri)?.use { readBoundedImageStream(it) } ?: error("Missing content")
            val image = validateAndDecodeAndroidUserImage(bytes)
            SharedAttachment.Image(PendingUserImage(mimeType = image.mimeType, bytes = image.bytes))
        } else SharedAttachment.Document(readProviderDocument(resolver, uri, scratch))
    } catch (error: Exception) {
        output.writeUTF("ERROR"); output.writeUTF((error as? DocumentException)?.reason?.name ?: "INVALID")
        return
    }
    when (attachment) {
        is SharedAttachment.Image -> {
            val image = attachment.value
            output.writeUTF("IMAGE"); output.writeUTF(image.mimeType)
            val bytes = image.bytes; output.writeInt(bytes.size); output.write(bytes)
        }
        is SharedAttachment.Document -> {
            val doc = attachment.value
            output.writeUTF("DOCUMENT"); output.writeUTF("OK"); output.writeUTF(doc.name); output.writeUTF(doc.mime)
            val bytes = doc.text.toByteArray(Charsets.UTF_8)
            output.writeLong(doc.size); output.writeInt(bytes.size); output.write(bytes)
        }
    }
}

internal fun readSharedAttachmentResult(input: DataInputStream): SharedAttachment = when (input.readUTF()) {
    "DOCUMENT" -> SharedAttachment.Document(readDocumentParserResult(input))
    "IMAGE" -> {
        val mime = input.readUTF(); val size = input.readInt()
        require(mime in ALLOWED_USER_IMAGE_MIMES && size in 1..ImageLimits.BYTES)
        val bytes = ByteArray(size); input.readFully(bytes); require(input.read() == -1)
        // Pixels were fully decoded in the child; truncated or oversized IPC results cannot pass.
        SharedAttachment.Image(PendingUserImage(mimeType = mime, bytes = bytes))
    }
    "ERROR" -> throw DocumentException(DocumentFailure.valueOf(input.readUTF()))
    else -> throw DocumentException(DocumentFailure.INVALID)
}
