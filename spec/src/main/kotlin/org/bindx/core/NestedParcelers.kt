package org.bindx.core

import android.os.Parcel
import android.os.Parcelable
import kotlinx.parcelize.Parceler

/**
 * Explicit [Parceler]s for cross-file nested `@Parcelize` properties.
 *
 * Kotlin K2 `kotlin-parcelize` can emit different wire formats for cross-file nested `@Parcelize`
 * properties between incremental and clean builds (`Parcel.writeParcelable` vs direct
 * `writeInt(0/1) + writeToParcel`). Using `@WriteWith` with these parcelers pins every
 * cross-file nested property to `Parcel.writeParcelable` / `Parcel.readParcelable` regardless of
 * compilation mode.
 */
internal object NullableTextGenerationParamsParceler : Parceler<TextGenerationParams?> {
    @Suppress("DEPRECATION")
    override fun create(parcel: Parcel): TextGenerationParams? =
        readNullableParcelable { parcel.readParcelable(TextGenerationParams::class.java.classLoader) }

    override fun TextGenerationParams?.write(parcel: Parcel, flags: Int) {
        writeNullableParcelable(this) { parcel.writeParcelable(it, flags) }
    }
}

internal object NullableImageGenerationParamsParceler : Parceler<ImageGenerationParams?> {
    @Suppress("DEPRECATION")
    override fun create(parcel: Parcel): ImageGenerationParams? =
        readNullableParcelable { parcel.readParcelable(ImageGenerationParams::class.java.classLoader) }

    override fun ImageGenerationParams?.write(parcel: Parcel, flags: Int) {
        writeNullableParcelable(this) { parcel.writeParcelable(it, flags) }
    }
}

internal object NullableModelAssignedParceler : Parceler<ModelAssigned?> {
    @Suppress("DEPRECATION")
    override fun create(parcel: Parcel): ModelAssigned? =
        readNullableParcelable { parcel.readParcelable(ModelAssigned::class.java.classLoader) }

    override fun ModelAssigned?.write(parcel: Parcel, flags: Int) {
        writeNullableParcelable(this) { parcel.writeParcelable(it, flags) }
    }
}

internal inline fun <T : Parcelable> writeNullableParcelable(
    value: T?,
    write: (T?) -> Unit,
) {
    write(value)
}

internal inline fun <T : Parcelable> readNullableParcelable(
    read: () -> T?,
): T? = read()
