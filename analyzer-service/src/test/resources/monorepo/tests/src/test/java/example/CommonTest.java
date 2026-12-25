package example;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class CommonTest {
    @Test
    public void reportsServiceName() {
        assertEquals("api ready", Common.message("api"));
    }
}
