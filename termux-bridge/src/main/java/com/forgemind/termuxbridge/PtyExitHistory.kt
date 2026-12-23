package com.forgemind.termuxbridge

/** Under the BridgePtys monitor. Retain only exit codes, never file descriptors or leases. */
internal class PtyExitHistory(private val limit: Int = 128) {
    private val codes = LinkedHashMap<Pair<Int,String>,Int>()
    fun put(owner: Int, id: String, code: Int) {
        codes[owner to id] = code
        if (codes.size > limit) codes.remove(codes.keys.first())
    }
    fun get(owner: Int, id: String): Int? = codes[owner to id]
    fun remove(owner: Int, id: String) { codes.remove(owner to id) }
    companion object {
        fun hasRoom(active: Int) = active < 16
    }
}
