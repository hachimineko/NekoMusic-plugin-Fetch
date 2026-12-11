package com.claude.fetch.client;

import com.claude.fetch.FetchConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;

class NeteaseApiFacadeTest {

    @Test
    void rejectsInvalidRequestPathsAndMissingCrypto() {
        NeteaseCloudMusicClient client = new NeteaseCloudMusicClient(new FetchConfig(), new ObjectMapper());

        assertThrows(IllegalArgumentException.class,
                () -> client.request("search/get", null, NeteaseCloudMusicClient.Crypto.API));
        assertThrows(IllegalArgumentException.class,
                () -> client.request("/api/search/get", null, null));
    }

    @Test
    void validatesFacadeArgumentsBeforeCallingTheNetwork() {
        NeteaseApiFacade facade = new NeteaseApiFacade(
                new NeteaseCloudMusicClient(new FetchConfig(), new ObjectMapper()));

        assertThrows(IllegalArgumentException.class, () -> facade.songDetail(List.of()));
        assertThrows(IllegalArgumentException.class, () -> facade.album(0));
        assertThrows(IllegalArgumentException.class, () -> facade.playlistCreate(" ", 0, "NORMAL"));
        assertThrows(IllegalArgumentException.class, () -> facade.likelist(0));
        assertThrows(IllegalArgumentException.class, () -> facade.userFollows(0, 20, 0));
        assertThrows(IllegalArgumentException.class,
                () -> facade.comments("BAD_RESOURCE", 1, 20, 0, 0));
    }
}
