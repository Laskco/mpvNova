package app.mpvnova.player

/** Recover a movie year without changing the display title or guessing a different movie. */
internal object TmdbFilenameYear {
    private const val MAX_FILENAME_LENGTH = 1024
    private val extension = Regex("""(?i)\.(mkv|mp4|m4v|webm|avi|mov|ts|m2ts)$""")
    private val year = Regex("""(?:^|[ ._\-(\[])((?:18|19|20|21)\d{2})(?=$|[ ._\-)\]])""")
    private val separators = Regex("[._]+")
    private val releaseSuffix = Regex(
        """(?i)^(?:v[1-9]\b|UHD|BD|BluRay|Blu-ray|BDRip|BRRip|WEB-DL|WEBRip|HDTV|DVD|REMUX|TS|TC|CAM|""" +
            """2160p|1080p|720p|480p|x264|x265|HEVC|H264|H265|AV1|HDR|DV|MULTI)(?:$|[ ._\-\[(\)\]])""",
    )
    private val leadingBracketGroup = Regex("""^(?:\[[^\]]+\]\s*)+""")
    private const val MIN_SERIES_IDENTITY_LEN = 3

    @Suppress("ReturnCount") // Never extract years from paths or unrecognized filename formats.
    fun matchingYear(title: String, filename: String?): Int? {
        val stem = cleanMediaStem(filename) ?: return null
        val titleIdentity = seriesTitleIdentity(title)
        val candidates = year.findAll(stem).mapNotNull { match ->
            val prefix = prefixBeforeYear(stem, match)
            val releaseTail = hasReleaseTail(stem, match)
            match.groupValues[1].toIntOrNull().takeIf { releaseTail && seriesTitleIdentity(prefix) == titleIdentity }
        }
        return candidates.singleOrNull()
    }

    /**
     * Extract a standalone movie (title, year) from a TVDB Season 0 special filename such as
     * `No Game No Life Zero (2017) v3 (BD 1080p ...).mkv`, only when the prefix clearly belongs
     * to [seriesTitle] and is followed by release metadata.
     */
    @Suppress("ReturnCount") // Fail closed unless filename uniquely identifies a related movie + year.
    fun matchingSpecialMovie(seriesTitle: String, filename: String?): Pair<String, Int>? {
        val stem = cleanMediaStem(filename) ?: return null
        val seriesNorm = normalizedTmdbTitle(seriesTitle)
        if (seriesNorm.length < MIN_SERIES_IDENTITY_LEN) return null
        val candidates = year.findAll(stem).mapNotNull { match ->
            val prefix = prefixBeforeYear(stem, match).replace(leadingBracketGroup, "").trim(' ', '-')
            val parsedYear = match.groupValues[1].toIntOrNull()
            val prefixNorm = normalizedTmdbTitle(prefix)
            val related = prefixNorm.length > seriesNorm.length && prefixNorm.startsWith(seriesNorm)
            if (parsedYear != null && related && hasReleaseTail(stem, match)) {
                prefix to parsedYear
            } else {
                null
            }
        }
        return candidates.singleOrNull()
    }

    private fun cleanMediaStem(filename: String?): String? {
        val name = filename?.takeIf { it.length <= MAX_FILENAME_LENGTH }
            ?.let(MediaTitleResolver::titleSourceFromExtra) ?: return null
        if (name.contains('/') || name.contains('\\') || !extension.containsMatchIn(name)) return null
        return name.replace(extension, "")
    }

    private fun prefixBeforeYear(stem: String, match: MatchResult): String =
        stem.substring(0, match.range.first)
            .replace(separators, " ")
            .let(::cleanTitleBrackets)
            .trim(' ', '-')

    private fun hasReleaseTail(stem: String, match: MatchResult): Boolean {
        val suffix = stem.substring(match.range.last + 1).trimStart(' ', '.', '_', '-', '(', ')', '[', ']')
        return suffix.isEmpty() || releaseSuffix.containsMatchIn(suffix)
    }
}
