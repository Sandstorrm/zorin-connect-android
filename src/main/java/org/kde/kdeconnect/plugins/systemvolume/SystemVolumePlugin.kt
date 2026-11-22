/*
 * SPDX-FileCopyrightText: 2018 Nicolas Fella <nicolas.fella@gmx.de>
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.systemvolume

import android.util.Log
import kotlinx.serialization.SerializationException
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.helpers.calculateNewVolume
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import com.zorinos.zorin_connect.R
import java.util.concurrent.ConcurrentHashMap

@LoadablePlugin
class SystemVolumePlugin : Plugin() {
    interface SinkListener {
        fun sinksChanged()
    }

    private val sinkMap: ConcurrentHashMap<String, Sink> = ConcurrentHashMap()
    private val listeners: MutableList<SinkListener> = mutableListOf()

    /** Volume change asked for before the computer's outputs were known; applied when they arrive. */
    @Volatile private var pendingStepPercent = 0

    override val displayName: String
        get() = context.resources.getString(R.string.pref_plugin_systemvolume)

    override val description: String
        get() = context.resources.getString(R.string.pref_plugin_systemvolume_desc)

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        if ("sinkList" in np) {
            sinkMap.clear()

            val sinkArray = np.getJsonArray("sinkList")
            for (sinkObj in sinkArray.orEmpty()) {
                try {
                    val sink = Sink(sinkObj)
                    sinkMap[sink.name] = sink
                } catch (e: SerializationException) {
                    Log.e("KDEConnect", "Skipping invalid sink", e)
                }
            }

            synchronized(listeners) {
                for (l in listeners) {
                    l.sinksChanged()
                }
            }

            val pending = pendingStepPercent
            if (pending != 0) {
                pendingStepPercent = 0
                changeVolume(pending)
            }
        } else {
            val name = np.getString("name")
            val sink = sinkMap[name]
            if (sink != null) {
                if ("volume" in np) {
                    sink.setVolume(np.getInt("volume"))
                }
                if ("muted" in np) {
                    sink.setMute(np.getBoolean("muted"))
                }
                if ("enabled" in np) {
                    sink.isDefault = np.getBoolean("enabled")
                }
            }
        }
        return true
    }

    /**
     * Changes the computer's output volume by [stepPercent] of its range (negative lowers it).
     * Uses the default output, or the only/first one when the computer does not say which is the default.
     * Returns the new volume in percent, or null when the computer's outputs are not known yet; the change
     * is then applied as soon as they arrive.
     */
    fun changeVolume(stepPercent: Int): Int? {
        val sink = getDefaultSink(this) ?: sinkMap.values.firstOrNull()
        if (sink == null || sink.maxVolume <= 0) {
            pendingStepPercent += stepPercent
            requestSinks()
            return null
        }
        val newVolume = calculateNewVolume(sink.volume, sink.maxVolume, stepPercent)
        if (newVolume != sink.volume) {
            sendVolume(sink.name, newVolume)
            sink.setVolume(newVolume) // do not wait for the computer's echo, so quick presses add up
        }
        return (newVolume * 100.0 / sink.maxVolume).toInt()
    }

    private fun requestSinks() {
        val np = NetworkPacket(PACKET_TYPE_SYSTEMVOLUME_REQUEST)
        np["requestSinks"] = true
        device.sendPacket(np)
    }

    internal fun sendVolume(name: String, volume: Int) {
        val np = NetworkPacket(PACKET_TYPE_SYSTEMVOLUME_REQUEST)
        np["volume"] = volume
        np["name"] = name
        device.sendPacket(np)
    }

    internal fun sendMute(name: String, mute: Boolean) {
        val np = NetworkPacket(PACKET_TYPE_SYSTEMVOLUME_REQUEST)
        np["muted"] = mute
        np["name"] = name
        device.sendPacket(np)
    }

    internal fun sendEnable(name: String) {
        val np = NetworkPacket(PACKET_TYPE_SYSTEMVOLUME_REQUEST)
        np["enabled"] = true
        np["name"] = name
        device.sendPacket(np)
    }

    override val supportedPacketTypes: Array<String> = arrayOf(PACKET_TYPE_SYSTEMVOLUME)
    override val outgoingPacketTypes: Array<String> = arrayOf(PACKET_TYPE_SYSTEMVOLUME_REQUEST)

    val sinks: MutableCollection<Sink>
        get() = sinkMap.values

    internal fun addSinkListener(listener: SinkListener) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    internal fun removeSinkListener(listener: SinkListener) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }

    companion object {
        private const val PACKET_TYPE_SYSTEMVOLUME = "kdeconnect.systemvolume"
        private const val PACKET_TYPE_SYSTEMVOLUME_REQUEST = "kdeconnect.systemvolume.request"
    }
}
