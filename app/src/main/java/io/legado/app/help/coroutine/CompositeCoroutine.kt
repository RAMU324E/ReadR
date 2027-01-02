package io.legado.app.help.coroutine

class CompositeCoroutine {

    private var resources: HashSet<Coroutine<*>>? = null

    fun add(coroutine: Coroutine<*>): Boolean {
        synchronized(this) {
            var set: HashSet<Coroutine<*>>? = resources
            if (set == null) {
                set = hashSetOf()
                resources = set
            }
            return set.add(coroutine)
        }
    }

    fun clear() {
        val set: HashSet<Coroutine<*>>?
        synchronized(this) {
            set = resources
            resources = null
        }

        set?.forEach { coroutine ->
            coroutine.cancel()
        }
    }
}