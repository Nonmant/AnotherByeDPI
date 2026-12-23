package com.asterlike.zapret2ui.engine

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class QuicProfileFilesTest {
    private val youtube = VpnProfile("yt", "YouTube", listOf(
        TrafficRule("QUIC", "UDP", "Bundled QUIC", ttl = "64"),
        TrafficRule("Web", "TLS + HTTP", "OOB + TLS split", position = "1", ttl = "64")
    ))

    @Test fun soundCloudRulePrecedesWebFallbackAndRoundTrips() {
        val rules = youtube.rules.toMutableList()
        rules.add(1, TrafficRule("SoundCloud", domains = "soundcloud.com\nsndcdn.com\nsoundcloud.cloud",
            sni = "a-v2.sndcdn.com"))
        val profile = youtube.copy(rules = rules)
        val groups = profile.arguments().joinToString(" ").split(" --auto none ")
        assertEquals(3, groups.size)
        assertEquals("--proto tls --hosts :soundcloud.com sndcdn.com soundcloud.cloud " +
            "--fake -1 --ttl 5 --fake-sni a-v2.sndcdn.com", groups[1])
        assertEquals(profile.arguments(), profile.copy(raw = profile.commandText()).arguments())
    }

    @Test fun profilesCannotOverrideListenerOrReadArbitraryFiles() {
        for (raw in listOf("--ip 0.0.0.0", "--port 80", "--hosts /tmp/list", "--fake-data ../data",
            "--ttl 256", "--hosts \":invalid", "--unknown")) {
            assertThrows(RuntimeException::class.java) { youtube.copy(raw = raw).arguments() }
        }
    }

    @Test fun bundledProfileIsRecreatedAndKeepsTheWorkingUdpAndTcpGroups() {
        val directory = Files.createTempDirectory("quic-profile-test").toFile()
        try {
            fun command() = QuicProfileFiles.command(43210, directory, youtube) { File("src/main/assets/$it").readBytes() }
            val first = command()
            assertEquals(1250, File(directory, "google2.bin").length().toInt())
            assertEquals(1200, File(directory, "google3.bin").length().toInt())
            File(directory, "google2.bin").delete()
            assertEquals(first, command())
            val groups = first.joinToString(" ").split("--auto none")
            assertEquals(2, groups.size)
            assertTrue("--proto udp --pf 443 --udp-fake 4 --ttl 64" in groups[0])
            assertTrue("--udp-fake-tail" in groups[0])
            assertTrue(groups[0].endsWith("--udp-pad 32 "))
            assertEquals(" --proto tls,http --oob 1 --tlsrec -5+se --ttl 64", groups[1])
            assertThrows(IllegalStateException::class.java) {
                QuicProfileFiles.command(43210, directory, youtube) { ByteArray(1250) }
            }
        } finally { directory.deleteRecursively() }
    }
}
