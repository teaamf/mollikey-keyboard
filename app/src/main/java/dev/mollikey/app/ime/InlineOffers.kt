package dev.mollikey.app.ime

/** Main-thread batches of Android-owned chip views; no autofill values are read or stored. */
internal class InlineOffers<T : Any>(private val publish: (List<T>) -> Unit) {
    private var revision = 0L

    fun clear() { revision++; publish(emptyList()) }

    /** Each callback belongs to this response and becomes inert when another response/field replaces it. */
    fun begin(count: Int): (Int, T?) -> Unit {
        require(count >= 0)
        clear()
        val owner = revision
        val values = MutableList<T?>(count) { null }
        val received = BooleanArray(count)
        var pending = count
        return callback@{ index, value ->
            if (owner != revision || index !in values.indices || received[index]) return@callback
            values[index] = value; received[index] = true
            if (--pending == 0) publish(values.filterNotNull())
        }
    }
}
