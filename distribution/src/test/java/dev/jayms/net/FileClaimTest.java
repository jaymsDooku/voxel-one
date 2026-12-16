package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.net.ServerSocket;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class FileClaimTest {
    @TempDir Path root;

    private static MultiplayerServer open(Path path, int port) throws Exception {
        return new MultiplayerServer("127.0.0.1",port,path,new AccountStore(null),SSLContext.getDefault(),71);
    }

    public static void main(String[] args) throws Exception {
        try (var owner = open(Path.of(args[0]),0)) {
            owner.persist();
            Runtime.getRuntime().halt(23);
        } catch (IOException refusal) {
            if (!"Resource in use".equals(refusal.getMessage())) throw refusal;
        }
    }

    private int contender(Path save) throws Exception {
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("java.class.path"),getClass().getName(),save.toString())
                .inheritIO().start();
        try {
            assertTrue(child.waitFor(15,TimeUnit.SECONDS));
            return child.exitValue();
        } finally {
            child.destroyForcibly();
        }
    }

    @Test void duplicateCannotDropLiveLockAndProcessDeathReleasesIt() throws Exception {
        Path save = root.resolve("owner.dat");
        try (var owner = open(save,0)) {
            owner.persist();
            assertThrows(IOException.class, () -> open(save,0));
            assertEquals(0,contender(save));
            if (File.separatorChar != '\\') {
                Path alias = Files.createSymbolicLink(root.resolve("alias.dat"),save);
                assertThrows(IOException.class, () -> open(alias,0));
            }
        }
        assertEquals(23,contender(save));
        try (var recovered = open(save,0)) { recovered.persist(); }
    }

    @Test void bindAndRecoveryFailuresReleaseClaims() throws Exception {
        var save = root.resolve("retry.dat");
        Files.writeString(save,"bad");
        assertThrows(IOException.class, () -> open(save,0));
        Files.delete(save);
        try (var busy = new ServerSocket(0)) {
            assertThrows(IOException.class, () -> open(save,busy.getLocalPort()));
        }
        try (var recovered = open(save,0)) { recovered.persist(); }
    }
}
