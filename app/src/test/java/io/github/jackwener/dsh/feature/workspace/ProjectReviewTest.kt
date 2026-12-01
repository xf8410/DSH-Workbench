package io.github.jackwener.dsh.feature.workspace

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectReviewTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun tree() = tmp.newFolder().toPath()
    private fun text(p: Path, s: String) = Files.write(p, s.toByteArray())

    @Test fun newlineAndDirectoryRemovalHaveEvidence() {
        val r = tree()
        val d = Files.createDirectory(r.resolve("src"))
        text(d.resolve("main.kt"), "a\r\nb\r")
        text(r.resolve("empty.txt"), "")
        val a = ProjectReview.scan(r)
        assertEquals("a\r\nb\r", a.texts["src/main.kt"])
        assertEquals("", a.texts["empty.txt"])
        Files.delete(d.resolve("main.kt")); Files.delete(d)
        text(r.resolve("empty.txt"), "\n"); text(r.resolve("new.kt"), "b")
        val b = ProjectReview.scan(r)
        assertEquals(mapOf("empty.txt" to ProjectReview.Kind.Modified, "new.kt" to ProjectReview.Kind.Added, "src/main.kt" to ProjectReview.Kind.Deleted), ProjectReview.compare(a, b).associate { it.path to it.kind })
        assertEquals(ProjectReview.Kind.Added, ProjectReview.compare(b, a).single { it.path == "src/main.kt" }.kind)
    }

    @Test fun inaccessibleContentIsNotReportedAsDeletedOrAdded() {
        val r = tree()
        val d = Files.createDirectory(r.resolve("src")); text(d.resolve("nested.kt"), "a")
        text(r.resolve("main.kt"), "b")
        val all = ProjectReview.scan(r)
        for (budget in listOf(ProjectReview.Limits(entries = 0), ProjectReview.Limits(texts = 0), ProjectReview.Limits(bytes = 0))) {
            val partial = ProjectReview.scan(r, budget)
            assertTrue(ProjectReview.compare(all, partial).all { it.kind == ProjectReview.Kind.Unknown })
            assertTrue(ProjectReview.compare(partial, all).all { it.kind == ProjectReview.Kind.Unknown })
        }
        val shallow = ProjectReview.scan(r, ProjectReview.Limits(depth = 0))
        assertEquals(ProjectReview.Kind.Unknown, ProjectReview.compare(all, shallow).single().kind)
        Files.write(r.resolve("main.kt"), byteArrayOf(0, 1, 2))
        assertEquals(ProjectReview.Kind.Unknown, ProjectReview.compare(all, ProjectReview.scan(r)).single().kind)
    }

    @Test fun noLinkTraversalAndNoSecretConfig() {
        val r = tree(); val outside = tree(); text(outside.resolve("private.txt"), "sentinel")
        Files.createSymbolicLink(r.resolve("other"), outside)
        Files.createSymbolicLink(r.resolve("link.kt"), outside.resolve("private.txt"))
        text(r.resolve(".env"), "secret"); text(r.resolve("my-secret.kt"), "secret")
        text(r.resolve("ok.kt"), "ok")
        assertEquals(mapOf("ok.kt" to "ok"), ProjectReview.scan(r).texts)
        assertThrows(IllegalArgumentException::class.java) { ProjectReview.scan(r.resolve("other")) }
    }

    @Test fun invalidUtf8CostsActualBytesAndDoesNotSilentlyReplaceCharacters() {
        val r = tree(); Files.write(r.resolve("a.kt"), byteArrayOf(-1, -1, -1)); text(r.resolve("b.kt"), "abcd")
        val partial = ProjectReview.scan(r, ProjectReview.Limits(bytes = 6))
        assertEquals(3, partial.bytesRead); assertTrue(partial.texts.isEmpty())
        val full = ProjectReview.scan(r, ProjectReview.Limits(bytes = 7))
        assertEquals(7, full.bytesRead); assertEquals(mapOf("b.kt" to "abcd"), full.texts)
    }

    @Test fun cancellationIsNeverPublishedAsAnEmptySnapshot() {
        val r = tree(); text(r.resolve("a.kt"), "abc")
        assertThrows(CancellationException::class.java) { ProjectReview.scan(r) { throw CancellationException("stop") } }
    }
}