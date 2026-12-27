package org.findme.cli;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OrganizeDemoTest {
    @Test
    void separatesCopiesFromRevisionsAndRemovesOnlyTheWorkspaceLink() throws Exception {
        String expected = """
                {"status":"ok","metadataOnly":1,"duplicateGroups":1,"duplicateFiles":2,"similarVersions":1,"savedLinks":1,"remainingLinks":0,"originalIntact":true}""";
        assertEquals(expected, OrganizeDemo.run());
        assertEquals(expected, OrganizeDemo.run());
    }
}
