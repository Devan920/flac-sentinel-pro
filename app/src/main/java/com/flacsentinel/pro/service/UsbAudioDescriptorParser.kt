package com.flacsentinel.pro.service

/**
 * Result of inspecting raw USB Configuration & Class-Specific Audio (UAC1/UAC2) descriptors
 * from an opened `UsbDeviceConnection`.
 */
data class UsbAudioDescriptorCapabilities(
    val supportedSampleRates: List<Int> = emptyList(),
    val supportedBitDepths: List<Int> = emptyList(),
    val isUac2: Boolean = false,
    val hasAudioControlInterface: Boolean = false,
    val hasAudioStreamingInterface: Boolean = false
)

/**
 * Pure Kotlin USB Audio Class (UAC1 & UAC2) raw descriptor parser for extracting native hardware
 * PCM sample rates (44.1 kHz – 384 kHz) and bit resolutions (16/24/32-bit).
 */
object UsbAudioDescriptorParser {

    private const val USB_CLASS_AUDIO = 0x01
    private const val AUDIO_SUBCLASS_CONTROL = 0x01
    private const val AUDIO_SUBCLASS_STREAMING = 0x02
    private const val UAC_PROTOCOL_2_0 = 0x20

    private const val USB_DT_INTERFACE = 0x04
    private const val USB_DT_CS_INTERFACE = 0x24
    private const val UAC_AS_FORMAT_TYPE = 0x02
    private const val UAC_FORMAT_TYPE_I = 0x01

    val STANDARD_AUDIOPHILE_RATES = listOf(44100, 48000, 88200, 96000, 176400, 192000, 384000)

    fun parseRawAudioDescriptors(rawDescriptors: ByteArray?): UsbAudioDescriptorCapabilities {
        if (rawDescriptors == null || rawDescriptors.size < 4) {
            return UsbAudioDescriptorCapabilities()
        }

        val rates = LinkedHashSet<Int>()
        val bitDepths = LinkedHashSet<Int>()
        var isUac2 = false
        var hasAudioControl = false
        var hasAudioStreaming = false

        var currentClass = 0
        var currentSubClass = 0
        var currentProtocol = 0

        var offset = 0
        while (offset + 1 < rawDescriptors.size) {
            val length = rawDescriptors[offset].toInt() and 0xFF
            if (length < 2 || offset + length > rawDescriptors.size) {
                break
            }
            val descriptorType = rawDescriptors[offset + 1].toInt() and 0xFF

            if (descriptorType == USB_DT_INTERFACE && length >= 9) {
                val numEndpoints = rawDescriptors[offset + 4].toInt() and 0xFF
                currentClass = rawDescriptors[offset + 5].toInt() and 0xFF
                currentSubClass = rawDescriptors[offset + 6].toInt() and 0xFF
                currentProtocol = rawDescriptors[offset + 7].toInt() and 0xFF

                if (currentClass == USB_CLASS_AUDIO) {
                    if (currentSubClass == AUDIO_SUBCLASS_CONTROL) {
                        hasAudioControl = true
                        if (currentProtocol == UAC_PROTOCOL_2_0) {
                            isUac2 = true
                        }
                    } else if (currentSubClass == AUDIO_SUBCLASS_STREAMING && numEndpoints > 0) {
                        hasAudioStreaming = true
                        if (currentProtocol == UAC_PROTOCOL_2_0) {
                            isUac2 = true
                        }
                    }
                }
            } else if (
                descriptorType == USB_DT_CS_INTERFACE &&
                currentClass == USB_CLASS_AUDIO &&
                currentSubClass == AUDIO_SUBCLASS_STREAMING &&
                length >= 6
            ) {
                val subtype = rawDescriptors[offset + 2].toInt() and 0xFF
                val formatType = rawDescriptors[offset + 3].toInt() and 0xFF
                if (subtype == UAC_AS_FORMAT_TYPE && formatType == UAC_FORMAT_TYPE_I) {
                    if (currentProtocol == UAC_PROTOCOL_2_0 || length == 6) {
                        // UAC 2.0 Format Type I Descriptor (6 bytes)
                        val bitRes = rawDescriptors[offset + 5].toInt() and 0xFF
                        val subslotSize = rawDescriptors[offset + 4].toInt() and 0xFF
                        addSupportedBitDepth(bitDepths, bitRes, subslotSize)
                    } else if (length >= 8) {
                        // UAC 1.0 Format Type I Descriptor
                        val subframeSize = rawDescriptors[offset + 5].toInt() and 0xFF
                        val bitRes = rawDescriptors[offset + 6].toInt() and 0xFF
                        addSupportedBitDepth(bitDepths, bitRes, subframeSize)

                        val samFreqType = rawDescriptors[offset + 7].toInt() and 0xFF
                        if (samFreqType == 0 && length >= 14) {
                            val minRate = readU24Le(rawDescriptors, offset + 8)
                            val maxRate = readU24Le(rawDescriptors, offset + 11)
                            for (stdRate in STANDARD_AUDIOPHILE_RATES) {
                                if (stdRate in minRate..maxRate) {
                                    rates.add(stdRate)
                                }
                            }
                        } else if (samFreqType > 0) {
                            var freqIdx = 0
                            while (freqIdx < samFreqType && offset + 8 + (freqIdx * 3) + 2 < offset + length) {
                                val freq = readU24Le(rawDescriptors, offset + 8 + (freqIdx * 3))
                                if (freq in 8000..768000) {
                                    rates.add(freq)
                                }
                                freqIdx++
                            }
                        }
                    }
                }
            }

            offset += length
        }

        return UsbAudioDescriptorCapabilities(
            supportedSampleRates = rates.sorted(),
            supportedBitDepths = bitDepths.sorted(),
            isUac2 = isUac2,
            hasAudioControlInterface = hasAudioControl,
            hasAudioStreamingInterface = hasAudioStreaming
        )
    }

    private fun addSupportedBitDepth(
        outDepths: MutableSet<Int>,
        bitResolution: Int,
        slotBytes: Int
    ) {
        when (bitResolution) {
            16, 24, 32 -> outDepths.add(bitResolution)
            else -> when (slotBytes) {
                2 -> outDepths.add(16)
                3 -> outDepths.add(24)
                4 -> outDepths.add(32)
            }
        }
    }

    private fun readU24Le(bytes: ByteArray, index: Int): Int {
        return (bytes[index].toInt() and 0xFF) or
            ((bytes[index + 1].toInt() and 0xFF) shl 8) or
            ((bytes[index + 2].toInt() and 0xFF) shl 16)
    }
}
