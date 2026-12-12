import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.downloader.Request as NpRequest

val http = OkHttpClient()
var t0 = 0L
class D : Downloader() {
    override fun execute(r: NpRequest): Response {
        val s = System.currentTimeMillis()
        val body = r.dataToSend()?.toRequestBody() ?: if (r.httpMethod() == "POST") ByteArray(0).toRequestBody() else null
        val b = okhttp3.Request.Builder().method(r.httpMethod(), body).url(r.url()).header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0")
        r.headers().forEach { (k, v) -> b.removeHeader(k); v.forEach { b.addHeader(k, it) } }
        http.newCall(b.build()).execute().use { x ->
            val txt = x.body?.string()
            println("   +${s - t0}ms  ${System.currentTimeMillis() - s}ms  ${x.code}  ${r.httpMethod()} ${r.url().take(110)}  (${txt?.length ?: 0} bytes)")
            return Response(x.code, x.message, x.headers.toMultimap(), txt, x.request.url.toString())
        }
    }
}
fun main() {
    NewPipe.init(D(), Localization("en", "US"), ContentCountry("US"))
    for (id in listOf("dQw4w9WgXcQ", "jNQXAC9IVRw", "9bZkp7q19f0", "dQw4w9WgXcQ")) {
        t0 = System.currentTimeMillis()
        println("== $id")
        val i = runCatching { StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id") }
        println("TOTAL ${System.currentTimeMillis() - t0}ms ok=${i.isSuccess} videoOnly=${i.getOrNull()?.videoOnlyStreams?.size} audio=${i.getOrNull()?.audioStreams?.size} err=${i.exceptionOrNull()?.message?.take(200)}")
        i.getOrNull()?.videoOnlyStreams?.take(3)?.forEach { println("   stream ${it.height}p ${it.codec} ${it.deliveryMethod} ${it.content.take(80)}") }
    }
}
