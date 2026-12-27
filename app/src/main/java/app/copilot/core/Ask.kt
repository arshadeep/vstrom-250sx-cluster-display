package app.copilot.core

sealed interface Request {
    data class FindFuel(val food: Boolean, val withinKm: Double) : Request
    data object MarkBump : Request
    data object MuteStreet : Request
    data object FuelLeft : Request
    data object NextTurn : Request
    data object HowFar : Request
    data object EndRide : Request

    companion object {
        private val WORDS = mapOf("five" to 5, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "hundred" to 100)

        fun parse(said: String): Request? {
            val s = " " + said.lowercase().replace(Regex("[^a-z0-9. ]"), " ").replace(Regex("\\s+"), " ") + " "
            fun has(vararg w: String) = w.any { " $it " in s }
            val food = has("food", "eat", "restaurant", "cafe", "coffee", "tea", "chai", "breakfast", "lunch", "dinner", "snack", "snacks")
            val fuel = has("fuel", "petrol", "gas", "pump", "bunk")
            return when {
                has("pothole", "speed breaker", "speed bump", "speedbreaker", "bump") -> MarkBump
                has("mute", "ignore") && has("street", "road", "this") -> MuteStreet
                has("end", "stop", "cancel") && has("ride", "navigation", "route", "navigating") -> EndRide
                fuel && has("how much", "left", "range", "enough") -> FuelLeft
                fuel || food && has("find", "stop", "where", "get", "need", "want") -> {
                    val n = Regex(" (\\d+(?:\\.\\d+)?) ?(k|km|kms|kilometer|kilometers|kilometre|kilometres) ").find(s)?.groupValues?.get(1)?.toDoubleOrNull()
                        ?: WORDS.entries.firstOrNull { has("${it.key} kilometers", "${it.key} kilometres", "${it.key} km") }?.value?.toDouble()
                    FindFuel(food, (n ?: 30.0).coerceIn(1.0, 300.0))
                }
                has("next turn", "repeat", "again", "where do i go") -> NextTurn
                has("how far", "how long", "eta", "arrive", "arrival") -> HowFar
                else -> null
            }
        }
    }
}
