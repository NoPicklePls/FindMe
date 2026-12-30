package org.findme.service;

import com.sun.jna.*;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** WinCred 只操作当前文件库对应的一条通用凭据。无明文文件回退。 */
final class WindowsCredential {
    private static final int GENERIC = 1, LOCAL_MACHINE = 2, NOT_FOUND = 1168;
    private final WString target;

    WindowsCredential(String libraryId) {
        target = new WString("FindMe/DeepSeek/" + libraryId);
    }

    interface WinCred extends StdCallLibrary {
        WinCred API = Native.load("Advapi32", WinCred.class);
        boolean CredReadW(WString name, int type, int flags, PointerByReference result);
        boolean CredWriteW(Credential value, int flags);
        boolean CredDeleteW(WString name, int type, int flags);
        void CredFree(Pointer buffer);
    }

    // 与 wincred.h 中的 CREDENTIALW 顺序一致，FILETIME 占两个 DWORD。
    @Structure.FieldOrder({"flags","type","name","comment","low","high","size","blob","persist",
            "count","attributes","alias","user"})
    public static class Credential extends Structure {
        public int flags, type;
        public WString name, comment;
        public int low, high, size;
        public Pointer blob;
        public int persist, count;
        public Pointer attributes;
        public WString alias, user;
        public Credential() {}
        Credential(Pointer p) { super(p); read(); }
    }

    String read() throws IOException {
        var result = new PointerByReference();
        if (!WinCred.API.CredReadW(target, GENERIC, 0, result)) {
            if (Native.getLastError() == NOT_FOUND) return "";
            throw new IOException("无法读取 Windows 凭据");
        }
        Pointer buffer = result.getValue();
        try {
            var value = new Credential(buffer);
            if (value.size <= 0 || value.size > 1024 || value.size % 2 != 0 || value.blob == null)
                throw new IOException("保存的密钥格式无效");
            byte[] bytes = value.blob.getByteArray(0, value.size);
            try { return new String(bytes, StandardCharsets.UTF_16LE); }
            finally { Arrays.fill(bytes, (byte)0); value.blob.clear(value.size); }
        } finally { WinCred.API.CredFree(buffer); }
    }

    void write(String secret) throws IOException {
        var value = new Credential();
        value.name = target;
        value.user = new WString("DeepSeek");
        value.type = GENERIC;
        value.persist = LOCAL_MACHINE;
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_16LE);
        try (var memory = new Memory(bytes.length)) {
            memory.write(0, bytes, 0, bytes.length);
            value.blob = memory;
            value.size = bytes.length;
            try {
                if (!WinCred.API.CredWriteW(value, 0)) throw new IOException("Windows 无法保存密钥");
            } finally { memory.clear(); }
        } finally { Arrays.fill(bytes, (byte)0); }
    }

    void delete() throws IOException {
        if (!WinCred.API.CredDeleteW(target, GENERIC, 0) && Native.getLastError() != NOT_FOUND)
            throw new IOException("Windows 无法删除密钥");
    }
}
