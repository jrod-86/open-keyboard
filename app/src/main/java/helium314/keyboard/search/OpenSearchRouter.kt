// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

/**
 * Smart auto-category pack routing and curated starter topics for Open Search.
 *
 * [routeModules] inspects the user's query against clear domain keyword sets and,
 * when the query clearly belongs to one or more domains, prefers the installed
 * packs that serve that domain (e.g. medical questions search WikiMed & Military
 * Medicine instead of Cooking Q&A). When no domain matches, or none of the
 * preferred packs are installed, all installed packs are returned unchanged so
 * searches never silently lose results.
 *
 * [curatedStarterTopics] provides hand-picked 1-tap starter searches per installed
 * pack for the empty-search explore screen, optionally filtered to the pack(s)
 * the user selected.
 */
object OpenSearchRouter {

    /** A single tap-to-run starter card shown in the curated explore section. */
    data class StarterTopic(
        val packTitle: String,
        val packFileName: String,
        val label: String,
        val query: String,
    )

    /**
     * Domain keyword sets mapped to the ordered list of preferred pack name
     * tokens. Tokens are matched case-insensitively against installed pack file
     * names and titles (e.g. "wikimed" matches "wikimed_mini.zim", "wikipedia"
     * matches "wikipedia_top_mini.zim").
     */
    private val domainPreferences: List<Pair<List<String>, List<String>>> = listOf(
        // Medical / Trauma / Symptoms (never cooking, gardening, woodworking or mechanics!)
        listOf(
            "rash", "blister", "torso", "pain", "bleeding", "tourniquet", "shock", "fever",
            "infection", "symptom", "medicine", "wound", "burn", "fracture", "cpr", "choking",
            "allergy", "anaphylaxis", "heat stroke", "hypothermia", "headache", "nausea",
            "diabetes", "antibiotic", "blood", "artery", "chest", "breathing", "shingles",
            "virus", "bacteria",
        ) to listOf("wikimed", "military_medicine", "wikipedia"),
        // Veterinary / Pets / Livestock
        listOf(
            "dog", "cat", "puppy", "kitten", "pet", "vet", "horse", "cow", "chicken", "sheep",
            "goat", "chocolate", "grape", "raisin", "flea", "tick", "bark", "paw", "livestock",
        ) to listOf("wikivet", "wikimed", "wikipedia"),
        // Cooking / Food / Nutrition
        listOf(
            "mayonnaise", "recipe", "cook", "bake", "bread", "dough", "yeast", "sauce", "tomato",
            "preserve", "can", "canning", "ferment", "sourdough", "roast", "fry", "boil",
            "flour", "sugar", "salt", "meat", "spice", "kitchen", "food", "meal",
        ) to listOf("cooking_qa", "appropedia", "wikipedia"),
        // Home DIY / Plumbing / Electrical / Wood
        listOf(
            "toilet", "drywall", "breaker", "outlet", "wire", "plumbing", "pipe", "roof", "wall",
            "paint", "tile", "door", "window", "wood", "lumber", "saw", "joinery", "cabinet",
            "carpentry", "screw", "drill", "concrete",
        ) to listOf("home_improvement_qa", "woodworking_qa", "appropedia", "cd3wd"),
        // Motor Vehicles / Cars
        listOf(
            "car", "engine", "alternator", "battery", "brake", "radiator", "exhaust", "oil",
            "transmission", "tire", "tyre", "starter", "spark plug", "coolant", "gasket",
            "clutch", "truck", "vehicle", "hydroplan",
        ) to listOf("mechanics_qa", "wikipedia"),
        // Gardening / Plants / Soil / Compost
        listOf(
            "garden", "plant", "soil", "compost", "aphid", "pest", "prune", "seed", "weed",
            "mulch", "lawn", "tree", "crop", "leaf", "blossom", "fertilizer", "greenhouse",
            "vegetable", "herb",
        ) to listOf("gardening_qa", "appropedia", "sustainable_living_qa"),
        // Off-Grid / Survival / Wilderness / Water
        listOf(
            "biosand", "filter", "off-grid", "solar", "wilderness", "camp", "hike", "hiking",
            "survival", "creek", "shelter", "rainwater", "dehydrat", "stove",
            "water purification", "power outage", "homestead",
        ) to listOf("appropedia", "outdoors_qa", "cd3wd", "sustainable_living_qa", "military_medicine"),
        // Chemistry / Science
        listOf(
            "chemical", "element", "molecule", "acid", "base", "ph", "reaction", "periodic",
            "compound", "atom", "magnesium", "lithium", "sodium", "molar", "stoichiometry",
        ) to listOf("chemistry_mini", "wikipedia"),
        // Dictionary / Word Meaning
        listOf(
            "meaning of", "definition", "define", "synonym", "spelling", "difference between",
            "what does the word",
        ) to listOf("wiktionary_simple", "wikipedia"),
    )

    /**
     * Routes [query] to the installed packs that best serve its domain(s).
     * Returns up to 4 matched modules in preferred-domain order; if nothing
     * matches (or nothing preferred is installed), returns [installed] unchanged.
     */
    fun routeModules(
        query: String,
        installed: List<OpenSearchCatalog.InstalledModule>,
    ): List<OpenSearchCatalog.InstalledModule> {
        if (installed.isEmpty() || query.isBlank()) return installed
        val qLower = query.lowercase()
        val matched = ArrayList<OpenSearchCatalog.InstalledModule>(4)
        val seenNames = HashSet<String>()
        for ((keywords, preferredTokens) in domainPreferences) {
            val domainHit = keywords.any { matchesKeyword(qLower, it) }
            if (!domainHit) continue
            for (token in preferredTokens) {
                for (mod in installed) {
                    if (!matchesToken(mod, token)) continue
                    if (seenNames.add(mod.file.name)) {
                        matched += mod
                        if (matched.size >= 4) return matched
                    }
                }
            }
        }
        return if (matched.isNotEmpty()) matched else installed
    }

    /** Keyword match: word-boundary for single words (so "ph" != "phrase", "oil" != "boil"), plain contains for phrases. */
    private fun matchesKeyword(queryLower: String, keyword: String): Boolean {
        return if (keyword.all { it.isLetterOrDigit() }) {
            Regex("\\b" + Regex.escape(keyword) + "\\b").containsMatchIn(queryLower)
        } else {
            queryLower.contains(keyword)
        }
    }

    private fun matchesToken(mod: OpenSearchCatalog.InstalledModule, token: String): Boolean {
        val nameLower = mod.file.name.lowercase().removeSuffix(".zim")
        val titleLower = mod.title.lowercase()
        return nameLower.contains(token) || titleLower.contains(token)
    }

    /**
     * Hand-picked starter search cards for each installed pack. When [filterPaths]
     * is non-empty (user selected specific packs), only those packs' starters
     * are returned; otherwise every installed pack contributes its starters.
     */
    fun curatedStarterTopics(
        installed: List<OpenSearchCatalog.InstalledModule>,
        filterPaths: Set<String> = emptySet(),
    ): List<StarterTopic> {
        val out = ArrayList<StarterTopic>()
        for (mod in installed) {
            val path = mod.file.absolutePath
            if (filterPaths.isNotEmpty() && path !in filterPaths) continue
            val labels = starterLabelsFor(mod) ?: continue
            for (label in labels) {
                out += StarterTopic(
                    packTitle = mod.title,
                    packFileName = mod.file.name,
                    label = label,
                    query = label,
                )
            }
        }
        return out
    }

    /** Curated 1-tap starter labels per installed pack, matched by file name / title token. */
    private fun starterLabelsFor(mod: OpenSearchCatalog.InstalledModule): List<String>? {
        val nameLower = mod.file.name.lowercase().removeSuffix(".zim")
        val titleLower = mod.title.lowercase()
        fun has(token: String) = nameLower.contains(token) || titleLower.contains(token)
        return when {
            has("wikipedia") -> listOf("Photosynthesis", "Carbon monoxide", "Magnesium")
            has("wikimed") -> listOf("Tourniquet", "Heat stroke", "Shingles")
            has("wiktionary") -> listOf("Ubiquitous", "Affect vs effect")
            has("cooking") -> listOf(
                "Why did my mayonnaise split?",
                "How to water-bath can tomatoes",
                "Why did my bread dough not rise?",
            )
            has("home_improvement") -> listOf("Fix a running toilet", "Circuit breaker keeps tripping", "Patch drywall hole")
            has("mechanics") -> listOf("Car battery draining overnight", "Alternator vs battery", "Engine overheating")
            has("military_medicine") -> listOf("Tourniquet arterial bleeding", "Hemorrhagic shock", "Sucking chest wound")
            has("outdoors") -> listOf("Purify creek water", "Hypothermia first aid", "Emergency shelter")
            has("appropedia") -> listOf("Biosand water filter", "Solar food dehydrator", "Rocket stove")
            has("gardening") -> listOf(
                "Blossom-end rot on tomatoes",
                "Get rid of aphids",
                "Compost browns to greens ratio",
            )
            has("cd3wd") -> listOf("Solar water disinfection", "Hand pump repair", "Grain storage")
            has("woodworking") -> listOf("Prevent wood warping", "Sharpen hand plane", "Wood glue joints")
            has("sustainable_living") -> listOf("Rainwater harvesting", "Greywater system", "Low-energy heating")
            has("wikivet") -> listOf("Dog ate dark chocolate", "Grape toxicity in dogs", "Heatstroke in dogs")
            has("chemistry") -> listOf("pH scale and acids", "Periodic table", "Oxidation and reduction")
            else -> null
        }
    }
}