package pt.alinha.assessment.internal.domain

/** Where the organization is with a roadmap action. */
enum class ActionStatus {
    TODO, IN_PROGRESS, DONE;

    /** The contract's value, e.g. `in-progress`. */
    val wire: String get() = name.lowercase().replace('_', '-')

    companion object {
        fun of(wire: String?): ActionStatus? = entries.firstOrNull { it.wire == wire }
    }
}
