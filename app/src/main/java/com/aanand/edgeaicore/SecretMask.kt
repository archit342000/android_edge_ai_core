package com.aanand.edgeaicore

/**
 * What the secret box shows while its secret is hidden (rule book 7.2): a fixed run of dots, then the last [SHOWN_END]
 * characters, so neither the secret nor its length shows. A secret of [SHOWN_END] characters or fewer shows only dots.
 * Plain Kotlin; never logs.
 */
object SecretMask {
    /** How many of the secret's last characters show. */
    const val SHOWN_END = 4

    /** How many dots stand for the rest, whatever its length (edge.mjs secret(): twelve). */
    const val DOTS = 12

    /** The dot that stands for a hidden character. */
    const val DOT = '•'

    /** The dots, then [ending]. */
    fun mask(secret: String): String = DOT.toString().repeat(DOTS) + ending(secret)

    /** The last [SHOWN_END] characters of [secret], or nothing when it is not longer than that. */
    fun ending(secret: String): String = if (secret.length > SHOWN_END) secret.takeLast(SHOWN_END) else ""
}
