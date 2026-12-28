/*
 * Copyright 2026 interactive instruments GmbH
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package de.ii.xtraplatform.blobs.infra

import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BlobSourceFsPutSpec extends Specification {

    static final Path KEY = Path.of("tiles/3/5.glb")

    @TempDir
    Path root

    BlobSourceFs source

    def setup() {
        source = new BlobSourceFs(root)
    }

    def "a blob is created and replaced, no temporary files remain"() {
        when:
        source.put(KEY, stream("first, longer content"))
        source.put(KEY, stream("second"))

        then:
        text(KEY) == "second"
        files() == ["5.glb"]
    }

    def "a blob is not visible before it is complete"() {
        given:
        def during = [:]
        def content = onEnd(stream("content")) {
            during.has = source.has(KEY)
            during.size = source.size(KEY)
            during.walk = source.walk(Path.of(""), 5, { p, a -> a.isValue() }).toList()
            during.files = files().size()
        }

        when:
        source.put(KEY, content)

        then: "the content is already being written, but not under the name of the blob"
        during.files == 1
        !during.has
        during.size == -1
        during.walk.isEmpty()

        and:
        text(KEY) == "content"
    }

    def "the previous content is available until the new content is complete"() {
        given:
        source.put(KEY, stream("old"))
        String during = null

        when:
        source.put(KEY, onEnd(stream("new")) { during = text(KEY) })

        then:
        during == "old"
        text(KEY) == "new"
    }

    def "the previous content is kept, if the new content cannot be read"() {
        given:
        source.put(KEY, stream("old"))

        when:
        source.put(KEY, onEnd(stream("new")) { throw new IOException("aborted") })

        then:
        thrown(IOException)
        text(KEY) == "old"
        files() == ["5.glb"]
    }

    def "concurrent readers and writers never see incomplete content"() {
        given:
        byte[] content = new byte[2_000_000]
        Arrays.fill(content, (byte) 7)
        def executor = Executors.newFixedThreadPool(8)

        when:
        def tasks = (1..8).collect { nr ->
            ({
                def seen = [] as Set
                20.times {
                    if (nr % 2 == 0) {
                        source.put(KEY, new ByteArrayInputStream(content))
                    } else {
                        source.content(KEY).ifPresent { is -> is.withCloseable { seen << it.readAllBytes().length } }
                    }
                }
                seen
            } as Callable<Set<Integer>>)
        }
        def sizes = executor.invokeAll(tasks, 60, TimeUnit.SECONDS).collectMany { it.get() } as Set

        then:
        (sizes - [content.length]).isEmpty()
        files() == ["5.glb"]

        cleanup:
        executor.shutdownNow()
    }

    def "a symbolic link is kept, the linked file is replaced"() {
        given:
        Path linked = Files.writeString(Files.createDirectories(root.resolve("other")).resolve("linked.glb"), "old")
        Files.createDirectories(root.resolve(KEY).getParent())
        Files.createSymbolicLink(root.resolve(KEY), linked)

        when:
        source.put(KEY, stream("new"))

        then:
        Files.isSymbolicLink(root.resolve(KEY))
        Files.readString(linked) == "new"
    }

    def "a new blob has the default permissions"() {
        given:
        Path other = Files.writeString(root.resolve("other.txt"), "other")

        when:
        source.put(KEY, stream("content"))

        then:
        Files.getPosixFilePermissions(root.resolve(KEY)) == Files.getPosixFilePermissions(other)
    }

    def "the permissions of an existing blob are kept"() {
        given:
        source.put(KEY, stream("old"))
        def permissions = PosixFilePermissions.fromString("rw-------")
        Files.setPosixFilePermissions(root.resolve(KEY), permissions)

        when:
        source.put(KEY, stream("new"))

        then:
        text(KEY) == "new"
        Files.getPosixFilePermissions(root.resolve(KEY)) == permissions
    }

    def "a blob in a directory without write permission is overwritten"() {
        given:
        source.put(KEY, stream("old"))
        Path dir = root.resolve(KEY).getParent()
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"))

        when:
        source.put(KEY, stream("new"))

        then:
        text(KEY) == "new"

        cleanup:
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"))
    }

    private static InputStream stream(String content) {
        return new ByteArrayInputStream(content.getBytes("UTF-8"))
    }

    // calls the action after the content has been read, but before the end of the stream is reported
    private static InputStream onEnd(InputStream content, Closure<?> action) {
        return new FilterInputStream(content) {
            @Override
            int read(byte[] bytes, int offset, int length) throws IOException {
                int count = super.read(bytes, offset, length)
                if (count < 0) {
                    action.call()
                }
                return count
            }

            @Override
            long transferTo(OutputStream out) throws IOException {
                long count = super.transferTo(out)
                action.call()
                return count
            }
        }
    }

    private String text(Path key) {
        return source.content(key).get().withCloseable { new String(it.readAllBytes(), "UTF-8") }
    }

    private List<String> files() {
        return Files.list(root.resolve(KEY).getParent()).withCloseable { it.map { f -> f.fileName.toString() }.sorted().toList() }
    }
}
