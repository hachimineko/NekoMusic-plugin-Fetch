package com.claude.fetch.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AppleNativeAuthTest {

    @TempDir
    Path tempDir;

    @Test
    void startsBundledHelperAndHandlesStatusAndValidation() throws Exception {
        try (AppleNativeAuth auth = new AppleNativeAuth(new ObjectMapper(), tempDir)) {
            assumeTrue(auth.isPlatformSupported(), "当前平台未打包 Apple ID 登录助手");

            AppleNativeAuth.Status status = auth.status();
            assertTrue(status.available());
            assertFalse(status.ready());
            assertTrue(status.accounts().isEmpty());

            AppleNativeAuth.AccountData accountData = auth.accountData();
            assertTrue(accountData.available());
            assertFalse(accountData.ready());
            assertTrue(accountData.accounts().isEmpty());
            assertNull(accountData.profile());
            assertNull(accountData.subscription());

            AppleNativeAuth.NativeAuthException credentials = assertThrows(
                    AppleNativeAuth.NativeAuthException.class,
                    () -> auth.startLogin("", ""));
            assertEquals("credentials", credentials.code());

            assertEquals("", auth.tryCurrentMediaUserToken(false));
            auth.logout();
        }
    }
}
