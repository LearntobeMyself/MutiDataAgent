package com.mutidataagent.rag;

import java.io.IOException;
import java.io.InputStream;

public final class NoticeFixture {

    public static final String FILE_NAME = "mda-it-notice.pdf";
    public static final String TOKEN = "MDA-IT-NOTICE-4188";
    public static final String QUESTION = "文档里 MDA-IT-NOTICE-4188 代表什么游客须知？";

    private NoticeFixture() {
    }

    public static byte[] bytes() {
        try (InputStream input = NoticeFixture.class.getResourceAsStream("/fixtures/mda-it-notice.pdf")) {
            if (input == null) {
                throw new IllegalStateException("Missing test fixture /fixtures/mda-it-notice.pdf");
            }
            return input.readAllBytes();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read test fixture /fixtures/mda-it-notice.pdf", ex);
        }
    }
}
