package com.example.voicecompanion.engine

internal enum class UnitCategory(val label: String) {
    LENGTH("length"),
    MASS("weight"),
    VOLUME("volume"),
    TEMPERATURE("temperature"),
}

/** A unit that converts to and from its category's base unit (metre, gram, millilitre, Celsius). */
internal class UnitDef(
    val category: UnitCategory,
    val singular: String,
    val plural: String,
    val toBase: (Double) -> Double,
    val fromBase: (Double) -> Double,
)

internal object Conversions {
    private fun linear(category: UnitCategory, singular: String, plural: String, factor: Double) =
        UnitDef(category, singular, plural, { it * factor }, { it / factor })

    private val units: Map<String, UnitDef> = buildMap {
        fun add(def: UnitDef, vararg aliases: String) {
            for (alias in aliases) put(alias, def)
        }
        val length = UnitCategory.LENGTH
        add(linear(length, "millimeter", "millimeters", 0.001), "mm", "millimeter", "millimeters", "millimetre", "millimetres")
        add(linear(length, "centimeter", "centimeters", 0.01), "cm", "centimeter", "centimeters", "centimetre", "centimetres")
        add(linear(length, "meter", "meters", 1.0), "m", "meter", "meters", "metre", "metres")
        add(linear(length, "kilometer", "kilometers", 1000.0), "km", "kilometer", "kilometers", "kilometre", "kilometres")
        add(linear(length, "inch", "inches", 0.0254), "inch", "inches")
        add(linear(length, "foot", "feet", 0.3048), "ft", "foot", "feet")
        add(linear(length, "yard", "yards", 0.9144), "yd", "yard", "yards")
        add(linear(length, "mile", "miles", 1609.344), "mi", "mile", "miles")

        val mass = UnitCategory.MASS
        add(linear(mass, "milligram", "milligrams", 0.001), "mg", "milligram", "milligrams")
        add(linear(mass, "gram", "grams", 1.0), "g", "gram", "grams", "gramme", "grammes")
        add(linear(mass, "kilogram", "kilograms", 1000.0), "kg", "kilogram", "kilograms", "kilo", "kilos")
        add(linear(mass, "ounce", "ounces", 28.349523125), "oz", "ounce", "ounces")
        add(linear(mass, "pound", "pounds", 453.59237), "lb", "lbs", "pound", "pounds")

        // Cooking measures are the US ones, and the reply says so.
        val volume = UnitCategory.VOLUME
        add(linear(volume, "milliliter", "milliliters", 1.0), "ml", "milliliter", "milliliters", "millilitre", "millilitres")
        add(linear(volume, "liter", "liters", 1000.0), "l", "liter", "liters", "litre", "litres")
        add(linear(volume, "US teaspoon", "US teaspoons", 4.92892159375), "tsp", "teaspoon", "teaspoons")
        add(linear(volume, "US tablespoon", "US tablespoons", 14.78676478125), "tbsp", "tablespoon", "tablespoons")
        add(linear(volume, "US fluid ounce", "US fluid ounces", 29.5735295625), "floz")
        add(linear(volume, "US cup", "US cups", 236.5882365), "cup", "cups")
        add(linear(volume, "US gallon", "US gallons", 3785.411784), "gallon", "gallons")

        val temperature = UnitCategory.TEMPERATURE
        add(UnitDef(temperature, "degree Celsius", "degrees Celsius", { it }, { it }), "c", "celsius", "centigrade")
        add(
            UnitDef(temperature, "degree Fahrenheit", "degrees Fahrenheit", { (it - 32) * 5 / 9 }, { it * 9 / 5 + 32 }),
            "f", "fahrenheit",
        )
        add(UnitDef(temperature, "kelvin", "kelvin", { it - 273.15 }, { it + 273.15 }), "k", "kelvin")
    }

    /** A regex alternation of every unit name, longest first so "miles" wins over "mi". */
    val unitPattern: String = units.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

    fun lookup(name: String): UnitDef? = units[name]
}

internal object DatePhrases {
    val months: Map<String, Int> = mapOf(
        "january" to 1, "jan" to 1, "february" to 2, "feb" to 2, "march" to 3, "mar" to 3,
        "april" to 4, "apr" to 4, "may" to 5, "june" to 6, "jun" to 6, "july" to 7, "jul" to 7,
        "august" to 8, "aug" to 8, "september" to 9, "sept" to 9, "sep" to 9, "october" to 10, "oct" to 10,
        "november" to 11, "nov" to 11, "december" to 12, "dec" to 12,
    )

    /** Holidays that fall on the same date every year. */
    val holidays: Map<String, Pair<Int, Int>> = mapOf(
        "christmas" to (12 to 25), "christmas day" to (12 to 25), "christmas eve" to (12 to 24),
        "new years day" to (1 to 1), "new years eve" to (12 to 31),
        "halloween" to (10 to 31), "valentines day" to (2 to 14),
    )

    val monthPattern: String = months.keys.sortedByDescending { it.length }.joinToString("|")
    val holidayPattern: String = holidays.keys.sortedByDescending { it.length }.joinToString("|")
}
