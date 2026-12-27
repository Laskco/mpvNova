package app.mpvnova.player

internal data class PlayerTitlePresentation(
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
)

internal object PlayerTitleResolver {
    fun resolve(
        displayTitle: String?,
        sourceTitle: String?,
        mediaTitle: String?,
        fileName: String?,
    ): PlayerTitlePresentation? {
        val display = AnimeReleaseTitle.cleanSource(displayTitle, fileName)
        val source = AnimeReleaseTitle.cleanSource(sourceTitle, fileName)
        val media = AnimeReleaseTitle.cleanSource(mediaTitle, fileName)
        val filename = AnimeReleaseTitle.cleanSource(fileName, fileName)
        val sourceRelease = AnimeReleaseTitle.parse(sourceTitle)
        val release = sourceRelease ?: AnimeReleaseTitle.parse(fileName)
        return resolveCleaned(display, source, media, filename, release, sourceRelease != null)?.let { presentation ->
            presentation.copy(episodeTitle = presentation.episodeTitle ?: filenameEpisodeTitle(fileName, presentation))
        }
    }

    private fun resolveCleaned(
        displayTitle: String?,
        sourceTitle: String?,
        mediaTitle: String?,
        fileName: String?,
        release: PlayerTitlePresentation?,
        sourceIsFilename: Boolean,
    ): PlayerTitlePresentation? {
        return MediaTitleResolver.titleSourceFromExtra(displayTitle)
            ?.replace(FINAL_MEDIA_EXTENSION_PATTERN, "")?.let { fallbackTitle ->
            val candidates = listOfNotNull(sourceTitle, fallbackTitle, mediaTitle, fileName)
                .mapNotNull(::episodeTitleParts)
            val primaryParts = candidates.firstOrNull()
            if (primaryParts == null) {
                if (release != null && acceptsRelease(sourceTitle, release, fileName, sourceIsFilename)) {
                    val cleanedRelease = cleanEpisodeTitle(release)
                    cleanedRelease.copy(episodeTitle = cleanedRelease.episodeTitle
                        ?: embeddedEpisodeTitle(mediaTitle, cleanedRelease, sourceTitle, fileName))
                } else {
                    cleanTitleBrackets(fallbackTitle).takeIf { it.isNotBlank() }
                        ?.let { PlayerTitlePresentation(it) }
                }
            } else {
                val matchingParts = candidates.filter { candidate ->
                    candidate.season == primaryParts.season && candidate.episode == primaryParts.episode &&
                        compatibleEpisodeSeries(primaryParts.seriesTitle, candidate.seriesTitle)
                }
                val seriesTitle = matchingParts.firstOrNull { candidate ->
                    isExpandedEpisodeSeries(primaryParts.seriesTitle, candidate.seriesTitle)
                }?.seriesTitle ?: reconcileAbsoluteEpisode(primaryParts, release)
                val basePresentation = PlayerTitlePresentation(
                    title = seriesTitle.ifBlank { fallbackTitle },
                    season = primaryParts.season,
                    episode = primaryParts.episode,
                )
                // Clean each candidate before picking so a placeholder like "Episode 1"
                // in sourceTitle cannot shadow a real episode title in the filename.
                val episodeTitle = matchingParts.firstNotNullOfOrNull { candidate ->
                    candidate.episodeTitle?.let {
                        cleanEpisodeTitle(basePresentation.copy(episodeTitle = it)).episodeTitle
                    }?.takeUnless(::isReleaseMetadata)
                } ?: releaseEpisodeTitle(release, basePresentation)
                if (episodeTitle != null) {
                    basePresentation.copy(episodeTitle = episodeTitle)
                } else {
                    basePresentation.copy(
                        episodeTitle = embeddedEpisodeTitle(mediaTitle, basePresentation, sourceTitle, fileName),
                    )
                }
            }
        }?.let(::cleanEpisodeTitle)
    }

    private fun releaseEpisodeTitle(
        release: PlayerTitlePresentation?,
        identity: PlayerTitlePresentation,
    ): String? {
        if (release == null || release.episode != identity.episode) return null
        if (release.season != null && release.season != identity.season) return null
        if (!compatibleEpisodeSeries(identity.title, release.title)) return null
        val cleaned = release.episodeTitle?.let {
            cleanEpisodeTitle(identity.copy(episodeTitle = it)).episodeTitle
        } ?: return null
        return cleaned.takeUnless {
            isReleaseMetadata(it) || isReleaseGroupCredit(it) || sameSeriesTitle(it, identity.title)
        }
    }

    @Suppress("ReturnCount") // Only an explicit, matching leading marker can identify an episode-only filename.
    private fun filenameEpisodeTitle(filename: String?, identity: PlayerTitlePresentation): String? {
        val name = MediaTitleResolver.titleSourceFromExtra(filename)
            ?.replace(FINAL_MEDIA_EXTENSION_PATTERN, "") ?: return null
        val marker = SEASON_EPISODE_CAPTURE_PATTERN.find(name) ?: return null
        // Episode-only filenames can supply a subtitle, never a series identity.
        if (marker.range.first != 0 || marker.groupValues[1].toIntOrNull() != identity.season ||
            marker.groupValues[2].toIntOrNull() != identity.episode) return null
        val suffix = cleanEpisodeTitle(identity.copy(episodeTitle = name)).episodeTitle ?: return null
        val releaseTag = RELEASE_TAG_PATTERN.find(suffix)
        val title = normalizeTitle(releaseTag?.let { suffix.substring(0, it.range.first) } ?: suffix)
        return title?.takeUnless { isReleaseMetadata(it) || isReleaseGroupCredit(it) ||
            sameSeriesTitle(it, identity.title) }
    }

    private fun acceptsRelease(
        sourceTitle: String?, release: PlayerTitlePresentation, fileName: String?, sourceIsFilename: Boolean,
    ): Boolean =
        sourceTitle.isNullOrBlank() || sourceIsFilename ||
            sameSeriesTitle(sourceTitle, release.title) ||
            sourceTitle == MediaTitleResolver.titleFromFileName(fileName)

    private fun reconcileAbsoluteEpisode(primary: EpisodeTitleParts, release: PlayerTitlePresentation?): String {
        val title = release?.takeIf {
            it.season == primary.season && (it.episode == null || it.episode == primary.episode)
        }?.title
            ?: return primary.seriesTitle
        val redundantEpisode = Regex("""^${Regex.escape(title)}\s+-\s*\d{1,4}$""", RegexOption.IGNORE_CASE)
        return if (redundantEpisode.matches(primary.seriesTitle)) title else primary.seriesTitle
    }

    private fun embeddedEpisodeTitle(
        mediaTitle: String?, identity: PlayerTitlePresentation, sourceTitle: String?, fileName: String?,
    ): String? {
        val title = MediaTitleResolver.titleSourceFromExtra(mediaTitle)
            ?.takeIf { it.length <= MAX_EMBEDDED_TITLE_LENGTH }
            ?: return null
        val duplicatesSource = title == fileName || title == sourceTitle || sameSeriesTitle(title, identity.title)
        // Validate and remove a redundant identity before deciding whether the remainder is release metadata.
        val cleaned = cleanEpisodeTitle(identity.copy(episodeTitle = title)).episodeTitle
        return cleaned?.takeUnless { duplicatesSource || isReleaseMetadata(it) }
            ?.let(::cleanTitleBrackets)?.takeIf { it.any(Char::isLetter) }
    }

    private fun isReleaseMetadata(title: String): Boolean {
        val isPath = title.contains("://") || title.contains('\\')
        val isFilename = FINAL_MEDIA_EXTENSION_PATTERN.containsMatchIn(title) ||
            SEASON_EPISODE_CAPTURE_PATTERN.containsMatchIn(title)
        val isCredit = RELEASE_TAG_PATTERN.containsMatchIn(title) || ENCODER_CREDIT_PATTERN.containsMatchIn(title)
        return isPath || isFilename || isCredit
    }

    private fun episodeTitleParts(candidate: String?): EpisodeTitleParts? {
        val decoded = MediaTitleResolver.titleSourceFromExtra(candidate)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val withoutExtension = decoded.replace(FINAL_MEDIA_EXTENSION_PATTERN, "")
        return SEASON_EPISODE_CAPTURE_PATTERN.find(withoutExtension)?.let { seasonEpisode ->
            val seriesTitle = normalizeTitle(
                withoutExtension.substring(0, seasonEpisode.range.first)
            ) ?: return@let null
            val suffix = withoutExtension.substring(seasonEpisode.range.last + 1)
            val releaseTag = RELEASE_TAG_PATTERN.find(suffix)
            val episodeTitle = normalizeTitle(
                if (releaseTag == null) suffix else suffix.substring(0, releaseTag.range.first)
            )?.takeUnless(::looksLikeMediaExtension)
            EpisodeTitleParts(
                seriesTitle = seriesTitle,
                season = seasonEpisode.groupValues[1].toInt(),
                episode = seasonEpisode.groupValues[2].toInt(),
                episodeTitle = episodeTitle,
            )
        }
    }

    private fun normalizeTitle(value: String): String? {
        val safeValue = MediaTitleResolver.titleSourceFromExtra(value) ?: return null
        return safeValue
            .replace(RELEASE_SEPARATOR_PATTERN, " ")
            .let(::cleanTitleBrackets)
            .trim(' ', '-', '_', '.')
            .replace(RELEASE_WHITESPACE_PATTERN, " ")
            .trim()
            .let(MediaTitleResolver::titleSourceFromExtra)
    }

    private fun looksLikeMediaExtension(value: String): Boolean =
        value.lowercase() in MEDIA_EXTENSIONS

    private data class EpisodeTitleParts(
        val seriesTitle: String,
        val season: Int,
        val episode: Int,
        val episodeTitle: String?,
    )

    private val SEASON_EPISODE_CAPTURE_PATTERN =
        Regex("""(?i)(?:^|[ ._\-\[(])S(\d{1,2})E(\d{1,3})(?:E\d{1,3})?(?=$|[ ._\-\])])""")
    private val RELEASE_SEPARATOR_PATTERN = Regex("[._]+")
    private val RELEASE_WHITESPACE_PATTERN = Regex("\\s+")
    private val RELEASE_TAG_PATTERN = Regex(
        "(?i)\\[(?:dvd|dvdrip)(?=[ ._\\-\\]])|(?:^|[ ._\\-\\[(])(?:" +
            "2160p|1080p|720p|480p|web[-_. ]?dl|webrip|blu[-_. ]?ray|bluray|bd|bdrip|hdrip|remux|" +
            "nf|cr|amzn|hulu|dsnp|multi|repack|proper|x264|x265|" +
            "h[ ._-]?264|h[ ._-]?265|hevc|av1|aac|eac3|ddp?5[ ._-]?1|flac" +
            ")(?=$|[ ._\\-\\])])"
    )
    private val FINAL_MEDIA_EXTENSION_PATTERN =
        Regex("(?i)\\.(?:mkv|mp4|m4v|webm|avi|mov|ts|m2ts)$")
    private val MEDIA_EXTENSIONS = setOf("mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts")
    private const val MAX_EMBEDDED_TITLE_LENGTH = 512
    private val ENCODER_CREDIT_PATTERN = Regex(
        """(?i)\b(?:encoded|encoding|ripped|rip|muxed|uploaded|release)\s+by\b|\bwww\.|\.(?:com|net|org)\b""",
    )
}
