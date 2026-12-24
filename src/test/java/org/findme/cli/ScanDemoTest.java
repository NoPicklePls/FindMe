package org.findme.cli;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScanDemoTest {
    @Test
    void repeatedDemosAreIndependent() throws Exception {
        String expected = """
                {"status":"ok","saved":3,"skipped":1,"revokedSourceFiles":0,"otherSourceFiles":1}""";
        assertEquals(expected, ScanDemo.run());
        assertEquals(expected, ScanDemo.run());
    }
}
