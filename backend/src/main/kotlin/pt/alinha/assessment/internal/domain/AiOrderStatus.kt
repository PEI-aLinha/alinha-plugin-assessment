package pt.alinha.assessment.internal.domain

/** Where the AI's proposed order of a roadmap stands (RF22). A roadmap without one reads as `unavailable`. */
enum class AiOrderStatus { PENDING, READY, FAILED }
