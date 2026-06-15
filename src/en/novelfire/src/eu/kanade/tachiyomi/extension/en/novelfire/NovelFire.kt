package eu.kanade.tachiyomi.extension.en.novelfire

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.interceptor.rateLimit
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.asJsoup
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import rx.Observable
import java.text.SimpleDateFormat
import java.util.Locale

class NovelFire : HttpSource() {

    override val name = "NovelFire"
    override val lang = "en"
    override val baseUrl = "https://novelfire.net"
    override val supportsLatest = false

    override val client = network.cloudflareClient.newBuilder()
        .rateLimit(2)
        .build()

    override fun headersBuilder() = super.headersBuilder().add("Referer", "$baseUrl/")

    // Popular ---------------------------------------------------------------

    override fun popularMangaRequest(page: Int): Request = GET("$baseUrl/genre-all/sort-popular/status-all/all-novel?page=$page", headers)

    override fun popularMangaParse(response: Response): MangasPage {
        val document = response.asJsoup()
        val entries = document.select("li.novel-item").map(::novelFromElement)
        return MangasPage(entries, document.selectFirst("a[rel=next]") != null)
    }

    private fun novelFromElement(element: Element): SManga = SManga.create().apply {
        val link = element.selectFirst("a")!!
        setUrlWithoutDomain(link.attr("href"))
        title = link.attr("title").ifBlank { element.selectFirst("h4.novel-title")?.text().orEmpty() }
        thumbnail_url = element.selectFirst("img")?.let { it.absUrl("data-src").ifEmpty { it.absUrl("src") } }
    }

    // Search ----------------------------------------------------------------

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request = GET("$baseUrl/search?keyword=$query&page=$page", headers)

    override fun searchMangaParse(response: Response): MangasPage = popularMangaParse(response)

    // Latest (disabled) -----------------------------------------------------

    override fun latestUpdatesRequest(page: Int): Request = throw UnsupportedOperationException()
    override fun latestUpdatesParse(response: Response): MangasPage = throw UnsupportedOperationException()

    // Details ---------------------------------------------------------------

    override fun mangaDetailsParse(response: Response): SManga {
        val document = response.asJsoup()
        return SManga.create().apply {
            title = document.selectFirst("h1")?.text().orEmpty()
            author = document.selectFirst(".author a [itemprop=author], .author a")?.text()
            description = document.selectFirst(".summary .content")?.text()
            thumbnail_url = document.selectFirst("figure.cover img")?.absUrl("src")
            genre = document.select(".categories li a").joinToString { it.text() }
            status = when {
                document.selectFirst(".header-stats")?.text()?.contains("Completed", true) == true -> SManga.COMPLETED
                document.selectFirst(".header-stats")?.text()?.contains("Ongoing", true) == true -> SManga.ONGOING
                else -> SManga.UNKNOWN
            }
        }
    }

    // Chapters --------------------------------------------------------------

    override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> = Observable.fromCallable {
        val firstDoc = fetchDocument("$baseUrl${manga.url}/chapters?page=1")
        val lastPage = firstDoc.select(".pagination a")
            .mapNotNull { PAGE_REGEX.find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull() }
            .maxOrNull() ?: 1

        val chapters = parseChapterPage(firstDoc).toMutableList()
        for (page in 2..lastPage) {
            chapters += parseChapterPage(fetchDocument("$baseUrl${manga.url}/chapters?page=$page"))
        }
        chapters.asReversed()
    }

    override fun chapterListParse(response: Response): List<SChapter> = parseChapterPage(response.asJsoup()).asReversed()

    private fun parseChapterPage(document: Document): List<SChapter> = document.select("ul.chapter-list li a").map { a ->
        SChapter.create().apply {
            setUrlWithoutDomain(a.attr("href"))
            name = a.selectFirst("strong.chapter-title")?.text() ?: a.attr("title")
            chapter_number = CH_NUM_REGEX.find(a.attr("href"))?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
            a.selectFirst("time.chapter-update")?.attr("datetime")?.let { date_upload = parseDate(it) }
        }
    }

    // Text content ----------------------------------------------------------

    override fun pageListParse(response: Response): List<Page> {
        val content = response.asJsoup().selectFirst("#content") ?: return emptyList()
        content.select(".nf-ads, script, ins, iframe, .adsbygoogle, style").remove()
        return listOf(Page(0).apply { setHtmlContent(content.html()) })
    }

    override fun imageUrlParse(response: Response): String = throw UnsupportedOperationException()

    // Helpers ---------------------------------------------------------------

    private fun fetchDocument(url: String): Document = client.newCall(GET(url, headers)).execute().use { it.asJsoup() }

    private fun parseDate(value: String): Long = runCatching { DATE_FORMAT.parse(value)?.time ?: 0L }.getOrDefault(0L)

    companion object {
        private val PAGE_REGEX = Regex("[?&]page=(\\d+)")
        private val CH_NUM_REGEX = Regex("chapter-(\\d+(?:\\.\\d+)?)")
        private val DATE_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    }
}

private fun Page.setHtmlContent(content: String) {
    javaClass.getMethod("setHtml", String::class.java).invoke(this, content)
}
