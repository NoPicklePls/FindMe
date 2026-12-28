package org.findme.workspace;

import java.util.List;
import java.time.Instant;
import java.util.Optional;

/**
 * 可替换的归类器。输入不含路径、正文、数据库对象或文件句柄。
 * 返回已有分类的编号，无法判断时返回 Optional.empty()。实现方负责设置推理超时。
 */
@FunctionalInterface
public interface FileClassifier {
    record Category(long id, long parentId, String name) {}
    record Input(String fileName, String extension, long sizeBytes, Instant lastModifiedTime,
                 List<Category> categories) {
        public Input {
            categories = List.copyOf(categories);
        }
    }
    record Suggestion(long categoryId, String reason) {}

    Optional<Suggestion> classify(Input input) throws Exception;
}
