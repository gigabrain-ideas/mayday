package mayday.organization.domain.model

import mayday.shared.domain.model.Invalid

private val SLUG = Regex("^[a-z0-9][a-z0-9-]{0,62}$")

fun slugify(name: String): String =
    name
        .lowercase()
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .take(63)
        .ifEmpty { "x" }

fun validSlug(slug: String): String {
    if (!SLUG.matches(slug)) throw Invalid("Slug must use lowercase letters, digits and dashes")
    return slug
}
