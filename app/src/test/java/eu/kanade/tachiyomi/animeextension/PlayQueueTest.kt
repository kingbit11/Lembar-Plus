package eu.kanade.tachiyomi.animeextension

import eu.kanade.tachiyomi.animesource.model.SEpisode
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PlayQueueTest {

    private fun episode(version: String, season: Int, number: Int) = SEpisode.create().also {
        val prefix = if (season > 1) "S$season " else ""
        it.url = "$version-$season-$number"
        it.name = "${prefix}Episode $number [$version]"
        it.episode_number = number.toFloat()
    }

    // Seperti daftar dari CloudStream: per versi, terbaru lebih dulu
    private val order = watchOrder(
        listOf("Subbed", "Dubbed").flatMap { version ->
            listOf(
                episode(version, 2, 2),
                episode(version, 2, 1),
                episode(version, 1, 2),
                episode(version, 1, 1),
            )
        },
    )

    private fun queueAt(url: String) = PlayQueue(
        source = null,
        anime = SavedAnime(sourceId = 1, url = "anime", title = "Anime"),
        episodes = order,
        index = order.indexOfFirst { it.url == url },
    )

    private fun PlayQueue.urlAt(index: Int?) = index?.let { episodes[it].url }

    @Test
    fun `next stays in the same season and version`() {
        val queue = queueAt("Subbed-2-1")
        queue.urlAt(queue.nextIndex()) shouldBe "Subbed-2-2"
    }

    @Test
    fun `next and previous cross seasons without changing version`() {
        val last = queueAt("Dubbed-1-2")
        last.urlAt(last.nextIndex()) shouldBe "Dubbed-2-1"

        val first = queueAt("Subbed-2-1")
        first.urlAt(first.previousIndex()) shouldBe "Subbed-1-2"
    }

    @Test
    fun `there is no next after the last episode of a version`() {
        queueAt("Subbed-2-2").nextIndex() shouldBe null
    }
}
