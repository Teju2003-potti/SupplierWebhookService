package com.domesly.supplierwebhook.service.enrichment;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;

final class UpstreamTimeoutDetector {

    private UpstreamTimeoutDetector() {}

    static boolean isTimeout(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            if (cursor instanceof SocketTimeoutException || cursor instanceof HttpTimeoutException) {
                return true;
            }
            String message = cursor.getMessage();
            if (message != null && message.toLowerCase().contains("timed out")) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }
}
