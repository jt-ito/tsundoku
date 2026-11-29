package suwayomi.tachidesk.graphql.types

/** The service that solves Cloudflare challenges for the server; only one is used at a time. */
enum class ChallengeSolver {
    OFF,
    FLARESOLVERR,
    BYPARR,
    ;

    companion object {
        fun from(value: String): ChallengeSolver = entries.find { it.name.equals(value, ignoreCase = true) } ?: OFF
    }
}
