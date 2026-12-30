package org.findme.service;

import org.findme.access.*;
import org.findme.ai.*;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;
import org.findme.service.FilingQueue.*;
import org.findme.storage.*;
import org.findme.storage.WorkspaceCatalog.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class FilingQueueTest {
    @TempDir Path temp;
    private final FilingQueue queue = new FilingQueue(Runnable::run);
    private WorkspaceStore links;
    private WorkspaceCatalog catalog;
    private FilingStore filing;
    private ScanRepository repo;
    private long ws, source;
    private Key key;
    private FileMetadata doc, privateFile;
    private static final String HIGH = """
        {"categoryId":2,"level":"high","reason":"网络协议","tags":["TCP","本周待交"]}
        """;
    private static final String MAYBE = """
        {"categoryId":1,"level":"review","reason":"只有课程线索","tags":[]}
        """;

    @BeforeEach void setup() throws Exception {
        repo = new ScanRepository(temp.resolve("db/library.db"));
        var root = Files.createDirectory(temp.resolve("个人目录"));
        var scope = new ScanSource(root,AccessLevel.CONTENT,Map.of(Path.of("仅属性"),AccessLevel.METADATA),Set.of(),true);
        source = repo.saveProfile(0,"私人资料",scope,false);
        doc = FileMetadataReader.read(scope,Files.writeString(root.resolve("作业.txt"),"TCP 本周待交 姓名：张三"));
        privateFile = FileMetadataReader.read(scope,Files.writeString(
                Files.createDirectory(root.resolve("仅属性")).resolve("其他.txt"),"秘密正文"));
        repo.replaceFiles(source,List.of(doc,privateFile));
        links = new WorkspaceStore(repo);
        ws = links.create("课程","按课程分类").id();
        catalog = new WorkspaceCatalog(repo);
        filing = new FilingStore(repo);
        filing.applyOutline(ws,"计网/实验\n计网/实验");
        key = new Key(repo,ws);
        queue.attach(links,repo);
    }
    @AfterEach void close() { queue.close(); }

    private void waitForQueue() throws Exception {
        for (int n=0;n<500 && queue.busy(key);n++) Thread.sleep(10);
        assertFalse(queue.busy(key),queue.status(key));
    }
    private void run(Mode mode) throws Exception {
        assertTrue(queue.enqueue(key,mode,null));
        waitForQueue();
    }
    private Item item() throws Exception { return catalog.view(ws).items().getFirst(); }
    private List<FilingStore.Entry> log() throws Exception { return filing.history(ws,catalog.view(ws)); }

    @Test void automaticAndSecondPassThenUndoPreservesManualTags() throws Exception {
        var calls = new CopyOnWriteArrayList<String>();
        links.add(ws,doc);
        var mine = catalog.createTag(0,"本周待交");
        catalog.edit(item(),0,Set.of(mine));
        queue.configure(new FilingModel((task,json) -> {
            calls.add(json);
            return json.contains("TCP") ? HIGH : MAYBE;
        },true));
        run(Mode.PENDING);
        assertEquals(2,calls.size());
        assertFalse(calls.getFirst().contains("TCP"));
        assertTrue(calls.getFirst().contains("按课程分类"));
        assertFalse(calls.toString().contains("张三"));
        assertFalse(calls.toString().contains("个人目录"));
        assertEquals(Origin.AUTO,item().origin());
        assertEquals(2,item().categoryId());
        assertEquals(2,item().tags().size());
        assertTrue(catalog.view(ws).tags().stream().anyMatch(t -> t.content() && t.name().equals("AI · TCP")));
        var entry = log().getFirst();
        filing.resolve(item(),entry.id(),"撤销");
        assertEquals(Origin.PENDING,item().origin());
        assertEquals(Set.of(mine),item().tags());
        assertEquals("已撤销",log().getFirst().state());
        assertFalse(links.add(ws,doc));
        assertEquals(2,calls.size());
    }

    @Test void pendingSurvivesReopenAndManualDecisionIsProtected() throws Exception {
        var calls = new AtomicInteger();
        queue.configure(new FilingModel((task,json) -> {calls.incrementAndGet();return MAYBE;},false));
        links.add(ws,doc);
        waitForQueue();
        assertEquals(1,calls.get());
        var reopened = new FilingStore(new ScanRepository(temp.resolve("db/library.db")));
        var log = reopened.history(ws,catalog.view(ws));
        assertEquals("待确认",log.getFirst().state());
        run(Mode.PENDING);
        assertEquals(1,calls.get());
        reopened.resolve(item(),log.getFirst().id(),"采纳");
        assertEquals(Origin.MANUAL,item().origin());
        run(Mode.ALL);
        assertEquals(1,calls.get());
        catalog.edit(item(),2,Set.of());
        assertThrows(IllegalArgumentException.class,() -> filing.resolve(item(),log().getFirst().id(),"撤销"));
    }

    @Test void noBodyOnMetadataOnlyAndNoExtraRequestForConfidentDecision() throws Exception {
        var calls = new CopyOnWriteArrayList<String>();
        queue.configure(new FilingModel((task,json) -> {calls.add(json);return json.contains("其他") ? MAYBE : HIGH;},true));
        links.add(ws,privateFile);
        links.add(ws,doc);
        waitForQueue();
        assertEquals(3,calls.size());
        assertFalse(calls.toString().contains("秘密正文"));
        assertFalse(calls.toString().contains("TCP"));
        assertTrue(catalog.view(ws).tags().isEmpty());
    }

    @Test void planIsOnlyADraftAndBadLineRollsBack() throws Exception {
        links.add(ws,doc);
        queue.configure(new FilingModel((task,json) -> "{\"paths\":[\"Java/作业\"]}",false));
        run(Mode.OUTLINE);
        assertEquals(List.of("Java/作业"),queue.draft(key).paths());
        assertEquals(2,catalog.view(ws).categories().size());
        assertThrows(IllegalArgumentException.class,() -> filing.applyOutline(ws,"Java/作业\n错/误/层"));
        assertEquals(2,catalog.view(ws).categories().size());
        filing.applyOutline(ws,"Java/课设\nJava/课设");
        assertEquals(4,catalog.view(ws).categories().size());
        assertEquals("按课程分类",filing.settings(ws).instructions());
        assertEquals("",filing.settings(links.create("另一个区").id()).instructions());
    }

    @Test void isolationAndFailureRetry() throws Exception {
        filing.configure(ws,new FilingStore.Settings("私有规则",false,false));
        queue.configure(new FilingModel((task,json) -> HIGH.replace(":2,",":999,"),false));
        links.add(ws,doc);
        waitForQueue();
        assertTrue(log().isEmpty());
        run(Mode.PENDING);
        assertEquals("失败",log().getFirst().state());
        queue.configure(new FilingModel((task,json) -> HIGH,true));
        run(Mode.RETRY);
        assertEquals(Origin.AUTO,item().origin());
        assertTrue(item().tags().isEmpty());
        assertThrows(IOException.class,() -> new FilingModel((task,json) -> HIGH,false).decide("",
                catalog.view(ws).categories(),new FilingModel.Evidence("a","txt",1,"","目录","内容"),true));
    }

    @Test void neverReusesAPersonalTaskTagEvenIfItHasTheSameName() throws Exception {
        links.add(ws,doc);
        catalog.createTag(ws,"AI · TCP");
        queue.configure(new FilingModel((task,json) -> json.contains("TCP") ? HIGH : MAYBE,true));
        run(Mode.PENDING);
        assertEquals(Origin.AUTO,item().origin());
        assertTrue(item().tags().isEmpty());
        assertFalse(catalog.view(ws).tags().getFirst().content());
    }

    @Test void ignoreLocksUnclassifiedAndUndoRestoresEligibility() throws Exception {
        links.add(ws,doc);
        queue.configure(new FilingModel((task,json) -> MAYBE,false));
        run(Mode.PENDING);
        filing.resolve(item(),log().getFirst().id(),"忽略");
        assertEquals(Origin.MANUAL,item().origin());
        assertEquals(0,item().categoryId());
        filing.resolve(item(),log().getFirst().id(),"撤销");
        assertEquals(Origin.PENDING,item().origin());
    }

    @Test void revisedInstructionsInvalidatePendingResponse() throws Exception {
        links.add(ws,doc);
        queue.configure(new FilingModel((task,json) -> MAYBE,false));
        run(Mode.PENDING);
        var entry = log().getFirst();
        filing.configure(ws,new FilingStore.Settings("按文档用途",true,true));
        assertEquals("已失效",log().getFirst().state());
        assertThrows(IllegalArgumentException.class,() -> filing.resolve(item(),entry.id(),"采纳"));
    }

    @Test void cancelledRequestThatIgnoresInterruptCannotWrite() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        queue.configure(new FilingModel((task,json) -> {
            started.countDown();
            try { release.await(3,TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            return HIGH;
        },false));
        links.add(ws,doc);
        assertTrue(started.await(3,TimeUnit.SECONDS));
        queue.cancel(key);
        release.countDown();
        run(Mode.OUTLINE);
        assertEquals(Origin.PENDING,item().origin());
        assertTrue(log().isEmpty());
    }

    @Test void ignoresLateReplyAfterManualChangeOrRevocation() throws Exception {
        links.add(ws,doc);
        var t = filing.prepare(item(),catalog.view(ws).categories(),filing.settings(ws));
        var decision = new FilingModel.Decision(1,"high","课程",List.of());
        catalog.edit(item(),2,Set.of());
        assertThrows(IllegalArgumentException.class,() -> filing.record(t,decision,() -> true));
        assertEquals(Origin.MANUAL,item().origin());
        links.add(ws,privateFile);
        var ticket = filing.prepare(filing.view(ws,privateFile).items().getFirst(),t.choices(),t.settings());
        repo.revoke(source);
        assertThrows(IllegalArgumentException.class,() -> filing.record(ticket,decision,() -> true));
        assertTrue(log().isEmpty());
    }
}
