package com.forgemind.app.edge

/** Retaining closed keys lets the same composition finish its exit before disposal. */
object EdgeWindowMotion {
    const val ENTER_MS = 220
    const val EXIT_MS = 160
    const val RETAIN_MS = 180L
    fun renderedIds(retained: List<String>, open: List<String>): List<String> =
        (retained.filterNot { it in open } + open).distinct()
}
