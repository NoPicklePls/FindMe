package org.findme.storage;

import org.findme.model.FileMetadata;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.storage.WorkspaceCatalog.Origin;
import org.findme.storage.WorkspaceCatalog.View;
import org.findme.workspace.FileClassifier;
import org.findme.workspace.FileClassifier.Input;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/** 后台调用。分类器只能从当时提供的分类中选择，写入完全由本地服务负责。 */
public final class ClassificationService {
    public enum Status { APPLIED, SKIPPED, NO_MATCH, INVALID, STALE, FAILED }
    public record Result(Status status, String reason) {}

    private final WorkspaceCatalog catalog;
    private final FileClassifier classifier;

    public ClassificationService(ScanRepository repository, FileClassifier classifier) {
        this.catalog = new WorkspaceCatalog(repository);
        this.classifier = Objects.requireNonNull(classifier);
    }

    public Result classify(long workspaceId, FileMetadata file) {
        try {
            var view = catalog.view(workspaceId, file);
            for (var item : view.items()) {
                if (item.file().equals(file)) return classify(view, item);
            }
            return new Result(Status.STALE, "文件已失效或不在工作区");
        } catch (IllegalArgumentException | CancellationException e) {
            return new Result(Status.STALE, "工作区或授权已变更");
        } catch (SQLException e) {
            return new Result(Status.FAILED, "无法读取工作区");
        }
    }

    /** 按需处理已有工作区的待分类成员。一份失败不影响其余文件。 */
    public List<Result> classifyPending(long workspaceId) throws SQLException {
        var view = catalog.view(workspaceId);
        var results = new ArrayList<Result>();
        for (var item : view.items()) {
            if (Thread.currentThread().isInterrupted()) break;
            if (item.origin() == Origin.PENDING) results.add(classify(view, item));
        }
        return List.copyOf(results);
    }

    private Result classify(View view, Item item) {
        if (item.origin() != Origin.PENDING || item.categoryId() != 0 || view.categories().isEmpty()) {
            return new Result(Status.SKIPPED, "保留现有选择或尚未建立分类");
        }
        var file = item.file();
        try {
            var offer = catalog.checkPending(item, view.categories());
            var input = new Input(file.fileName(), file.extension(), file.sizeBytes(),
                    file.lastModifiedTime(), view.categories());
            FileClassifier.Suggestion suggestion;
            try {
                // 推理期间不持有数据库事务。无结果、异常和不合法的编号都不能改变工作区。
                suggestion = classifier.classify(input).orElse(null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Result(Status.SKIPPED, "归类已取消");
            } catch (Exception e) {
                return new Result(Status.FAILED, "归类器暂不可用");
            }
            if (suggestion == null) return new Result(Status.NO_MATCH, "未找到合适的分类");
            if (input.categories().stream().noneMatch(c -> c.id() == suggestion.categoryId())) {
                return new Result(Status.INVALID, "返回的分类不在候选中");
            }
            catalog.accept(item, suggestion.categoryId(), offer);
            return new Result(Status.APPLIED, suggestion.reason());
        } catch (IllegalArgumentException | CancellationException e) {
            return new Result(Status.STALE, "文件、授权或分类已变化");
        } catch (SQLException e) {
            return new Result(Status.FAILED, "工作区暂时不可用");
        }
    }
}
