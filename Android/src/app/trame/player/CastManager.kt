package app.trame.player

import android.os.Handler
import android.os.Looper
import org.videolan.libvlc.RendererDiscoverer
import org.videolan.libvlc.RendererItem
import org.videolan.libvlc.interfaces.ILibVLC

internal class CastManager(
    libVLC: ILibVLC,
    private val onDevicesChanged: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val discoverers = mutableListOf<RendererDiscoverer>()
    private val found = linkedMapOf<String, RendererItem>()
    var active: RendererItem? = null
        private set

    val devices: List<RendererItem>
        get() = found.values.toList()

    init {
        val descriptions = runCatching { RendererDiscoverer.list(libVLC) }.getOrNull().orEmpty()
        for (desc in descriptions) {
            runCatching {
                val discoverer = RendererDiscoverer(libVLC, desc.name)
                discoverer.setEventListener { event ->
                    val item = event.item ?: return@setEventListener
                    when (event.type) {
                        RendererDiscoverer.Event.ItemAdded -> {
                            item.retain()
                            main.post {
                                found[item.name]?.release()
                                found[item.name] = item
                                onDevicesChanged()
                            }
                        }
                        RendererDiscoverer.Event.ItemDeleted -> {
                            main.post {
                                val removed = found.remove(item.name)
                                if (active?.name == item.name) active = null
                                removed?.release()
                                onDevicesChanged()
                            }
                        }
                    }
                }
                if (discoverer.start()) {
                    discoverers.add(discoverer)
                } else {
                    discoverer.setEventListener(null)
                    discoverer.release()
                }
            }
        }
    }

    fun select(item: RendererItem?) {
        active = item
    }

    fun close() {
        for (d in discoverers) {
            runCatching { d.stop() }
            d.setEventListener(null)
            d.release()
        }
        discoverers.clear()
        active = null
        for (item in found.values) item.release()
        found.clear()
    }
}
