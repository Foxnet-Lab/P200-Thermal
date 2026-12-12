package io.github.libuvc.example

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Browses the P200's SD card over the camera's local-only Wi-Fi network.
 * lighttpd serves an autoindex listing at /mmcblk1p1/DCIM/ — images are shown
 * as thumbnails, tapping one opens [PhotoViewerActivity]. The process stays
 * bound to the camera Network by MainActivity for the whole Wi-Fi session. */
class MediaBrowserActivity : Activity() {
    private data class Entry(val name: String, val href: String, val isDir: Boolean)

    private val host: String by lazy { intent.getStringExtra("host") ?: "192.168.1.1" }
    private val executor = Executors.newFixedThreadPool(4)
    private val handler = Handler(Looper.getMainLooper())
    private val items = ArrayList<Entry>()
    private val thumbs = HashMap<String, Bitmap?>()
    private lateinit var grid: GridView
    private lateinit var statusView: TextView
    private lateinit var pathView: TextView
    private var dir = "/mmcblk1p1/DCIM/"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_media_browser)
        /* Edge-to-edge: let the content draw under the system bars, then pad
         * the root by the reported insets. */
        window.setDecorFitsSystemWindows(false)
        val root = findViewById<View>(R.id.media_root)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        title = "Camera files"
        grid = findViewById(R.id.media_grid)
        statusView = findViewById(R.id.media_status)
        pathView = findViewById(R.id.media_path)
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val view = convertView ?: layoutInflater.inflate(R.layout.media_item, parent, false)
                val img = view.findViewById<ImageView>(R.id.media_item_icon)
                val label = view.findViewById<TextView>(R.id.media_item_name)
                val entry = items[position]
                label.text = entry.name
                if (entry.isDir) {
                    img.setImageResource(android.R.drawable.ic_menu_manage)
                } else {
                    val thumb = thumbs[entry.href]
                    if (thumb != null) img.setImageBitmap(thumb)
                    else img.setImageResource(android.R.drawable.ic_menu_gallery)
                }
                return view
            }
        }
        grid.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            val entry = items[pos]
            if (entry.isDir) {
                load(resolve(entry.href))
            } else if (entry.name.endsWith(".jpg", true) || entry.name.endsWith(".jpeg", true) ||
                entry.name.endsWith(".png", true)) {
                startActivity(Intent(this, PhotoViewerActivity::class.java).apply {
                    putExtra("url", urlFor(resolve(entry.href)))
                    putExtra("name", entry.name)
                })
            } else {
                download(entry)
            }
        }
        findViewById<View>(R.id.media_up).setOnClickListener {
            val parent = dir.trimEnd('/').substringBeforeLast('/') + "/"
            if (parent != dir) load(parent)
        }
        load(dir)
    }

    private fun urlFor(path: String) = "http://$host$path"

    private fun resolve(href: String): String {
        if (href.startsWith("/")) return href
        return dir.trimEnd('/') + "/" + href
    }

    private fun fetch(url: String, limit: Int): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 15000
        conn.instanceFollowRedirects = true
        try {
            val input = conn.inputStream
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) break
                out.write(buf, 0, n)
            }
            input.close()
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            return out.toByteArray()
        } finally {
            conn.disconnect()
        }
    }

    private fun load(path: String) {
        dir = path
        pathView.text = path
        statusView.text = "Loading $path …"
        items.clear()
        (grid.adapter as BaseAdapter).notifyDataSetChanged()
        executor.execute {
            try {
                val html = String(fetch(urlFor(path), 2 * 1024 * 1024), Charsets.UTF_8)
                val found = ArrayList<Entry>()
                val regex = Regex("""href="([^"]+)"""")
                for (match in regex.findAll(html)) {
                    val href = match.groupValues[1]
                    if (href == "../" || href == "/" || href.startsWith("?") || href.startsWith("#")) continue
                    val isDir = href.endsWith("/")
                    val name = href.trimEnd('/').substringAfterLast('/')
                    if (name.isBlank()) continue
                    found.add(Entry(name, href, isDir))
                }
                found.sortWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
                handler.post {
                    items.clear()
                    items.addAll(found)
                    (grid.adapter as BaseAdapter).notifyDataSetChanged()
                    statusView.text = "${found.size} items · tap an image to view"
                }
                /* Decode scaled-down thumbnails off the UI thread. */
                for (entry in found) {
                    if (entry.isDir) continue
                    val name = entry.name.lowercase()
                    if (!(name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png"))) continue
                    val bmp = try {
                        val conn = URL(urlFor(resolve(entry.href))).openConnection() as HttpURLConnection
                        conn.connectTimeout = 8000
                        conn.readTimeout = 15000
                        val opts = BitmapFactory.Options().apply { inSampleSize = 8; inPreferredConfig = Bitmap.Config.RGB_565 }
                        val b = conn.inputStream.use { BitmapFactory.decodeStream(it, null, opts) }
                        conn.disconnect()
                        b
                    } catch (e: Exception) { null }
                    handler.post {
                        thumbs[entry.href] = bmp
                        (grid.adapter as BaseAdapter).notifyDataSetChanged()
                    }
                }
            } catch (e: Exception) {
                handler.post { statusView.text = "Could not load: ${e.message}" }
            }
        }
    }

    private fun download(entry: Entry) {
        executor.execute {
            try {
                val data = fetch(urlFor(resolve(entry.href)), 100 * 1024 * 1024)
                val file = File(getExternalFilesDir(null), entry.name)
                file.writeBytes(data)
                handler.post {
                    Toast.makeText(this, "Saved ${file.name} (${data.size / 1024} KB) to ${file.parent}", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                handler.post { Toast.makeText(this, "Download failed: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
