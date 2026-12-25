package enterprises.legitimate.rabbitears.kit

/**
 * The English possessive of [name], as every client forms it: `’` alone after a final `s` or `S`,
 * nothing after a final apostrophe, else `’s`. The server's fixtures/possessive.json holds the
 * cases. Every screen forms a possessive of a name here, never by its own template.
 */
fun possessive(name: String): String =
    when (name.lastOrNull()) {
        null,
        '’',
        '\'' -> name
        's',
        'S' -> "$name’"
        else -> "$name’s"
    }
