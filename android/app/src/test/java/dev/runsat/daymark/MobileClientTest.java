package dev.runsat.daymark;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class MobileClientTest {
    @Test public void retryAfterIsBoundedAndToleratesMissingHeaders() {
        assertEquals(0, MobileClient.retrySeconds(null));
        assertEquals(0, MobileClient.retrySeconds("bad header"));
        assertEquals(0, MobileClient.retrySeconds("-5"));
        assertEquals(120, MobileClient.retrySeconds("120"));
        assertEquals(86_400, MobileClient.retrySeconds("750000"));
    }
}
