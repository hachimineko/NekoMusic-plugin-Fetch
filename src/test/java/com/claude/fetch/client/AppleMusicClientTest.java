package com.claude.fetch.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppleMusicClientTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void prefersDolbyAtmosBeforeLosslessTiers() {
        assertEquals(List.of("atmos", "hires", "lossless"), AppleMusicClient.NATIVE_QUALITY_CHAIN);
    }

    @Test
    void parsesHlsAttributesWithQuotedCommasAndUrls() {
        Map<String, String> attributes = AppleMusicClient.parseAttributes(
                "METHOD=SAMPLE-AES-CTR,KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\","
                        + "URI=\"data:text/plain;base64,AAAA\"");

        assertEquals("SAMPLE-AES-CTR", attributes.get("METHOD"));
        assertEquals("urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", attributes.get("KEYFORMAT"));
        assertEquals("data:text/plain;base64,AAAA", attributes.get("URI"));
    }

    @Test
    void selectsAac256VariantInsteadOfAlacOrHeAac() {
        String master = """
                #EXTM3U
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-alac-stereo-96000-24",NAME="Hi-Res",BIT-DEPTH=24,SAMPLE-RATE=96000
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-stereo-256",NAME="AAC",BIT-DEPTH=16,SAMPLE-RATE=44100
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-HE-stereo-64",NAME="HE-AAC"
                #EXT-X-STREAM-INF:BANDWIDTH=9000000,AUDIO="audio-alac-stereo-96000-24",CODECS="alac"
                https://cdn.example/alac.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=256000,AUDIO="audio-stereo-256",CODECS="mp4a.40.2"
                https://cdn.example/aac.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=64000,AUDIO="audio-HE-stereo-64",CODECS="mp4a.40.5"
                https://cdn.example/he.m3u8
                """;

        AppleMusicClient.Variant variant = AppleMusicClient.selectAacVariant(
                master, "https://aod.itunes.apple.com/song/master.m3u8");

        assertEquals("https://cdn.example/aac.m3u8", variant.url());
        assertEquals(1000, variant.score());
    }

    @Test
    void parsesCatalogSongAndArtworkSize() {
        String json = """
                {
                  "id": "697195462",
                  "type": "songs",
                  "attributes": {
                    "name": "One More Time",
                    "artistName": "Daft Punk",
                    "albumName": "Discovery",
                    "durationInMillis": 320357,
                    "artwork": {
                      "url": "https://is1-ssl.mzstatic.com/image/thumb/x/{w}x{h}bb.jpg"
                    }
                  }
                }
                """;

        AppleMusicClient.AppleSongCandidate candidate =
                AppleMusicClient.toCandidate(mapper.valueToTree(parse(json)));

        assertEquals(697195462L, candidate.id());
        assertEquals("One More Time", candidate.title());
        assertEquals("Daft Punk", candidate.artist());
        assertEquals("Discovery", candidate.album());
        assertEquals(320357, candidate.durationMs());
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/x/600x600bb.jpg",
                candidate.coverUrl());
    }

    @Test
    void rejectsNonSongCatalogItems() throws Exception {
        assertNull(AppleMusicClient.toCandidate(mapper.readTree(
                "{\"id\":\"1\",\"type\":\"albums\",\"attributes\":{\"name\":\"Album\"}}")));
        assertTrue(mapper.readTree(
                "{\"id\":\"1\",\"type\":\"songs\",\"attributes\":{\"name\":\"Song\"}}").isObject());
    }

    private Object parse(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
