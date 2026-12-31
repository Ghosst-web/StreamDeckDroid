package io.streamdeckdroid.media.android

internal object AnnexB {
    /** Separa unidades NAL delimitadas por 00 00 00 01, conservando el prefijo. */
    fun split(data: ByteArray): List<ByteArray> {
        val starts = (0..data.size - 4).filter {
            data[it] == 0.toByte() && data[it + 1] == 0.toByte() && data[it + 2] == 0.toByte() && data[it + 3] == 1.toByte()
        }
        return starts.mapIndexed { i, start -> data.copyOfRange(start, starts.getOrElse(i + 1) { data.size }) }
    }
}
