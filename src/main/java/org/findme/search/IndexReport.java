package org.findme.search;

import org.findme.model.ScanResult;

import java.util.List;

/** 无正文权限、格式不支持或没有非空段落时计入 skipped。 */
public record IndexReport(int indexed, int paragraphs, int skipped, List<ScanResult.Failure> failures) {
    public IndexReport {
        failures = List.copyOf(failures);
    }
}
