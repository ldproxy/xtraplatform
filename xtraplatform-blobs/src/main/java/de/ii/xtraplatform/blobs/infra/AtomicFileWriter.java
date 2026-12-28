/*
 * Copyright 2026 interactive instruments GmbH
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package de.ii.xtraplatform.blobs.infra;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Creates or replaces files in a single step. The content is written to a temporary file in the
 * same directory, which then replaces the target. Concurrent readers see either the old or the new
 * content, but never an incomplete file.
 */
final class AtomicFileWriter {

  private static final Logger LOGGER = LoggerFactory.getLogger(AtomicFileWriter.class);
  private static final String TMP_PREFIX = ".xtraplatform-tmp-";

  private AtomicFileWriter() {}

  static void write(Path file, InputStream content) throws IOException {
    // keep symbolic links, only replace the file they point to
    Path target = Files.isSymbolicLink(file) && Files.exists(file) ? file.toRealPath() : file;

    if (Files.isWritable(target.getParent())) {
      replace(target, content);
    } else {
      overwrite(target, content);
    }
  }

  /** Temporary files may be left behind, if the application is killed. */
  static boolean isTemporary(Path path) {
    return Objects.nonNull(path.getFileName())
        && path.getFileName().toString().startsWith(TMP_PREFIX);
  }

  private static void replace(Path target, InputStream content) throws IOException {
    Path tmp = target.resolveSibling(TMP_PREFIX + UUID.randomUUID());

    try {
      overwrite(tmp, content);
      copyPermissions(target, tmp);
      move(tmp, target);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  private static void move(Path tmp, Path target) throws IOException {
    try {
      Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
    } catch (FileSystemException e) {
      // not every file can be replaced, for example a file that is mounted into a container
      if (LOGGER.isTraceEnabled()) {
        LOGGER.trace("Cannot replace {}, overwriting it: {}", target, e.getMessage());
      }
      try (InputStream content = Files.newInputStream(tmp)) {
        overwrite(target, content);
      }
    }
  }

  private static void overwrite(Path target, InputStream content) throws IOException {
    try (OutputStream file = Files.newOutputStream(target)) {
      content.transferTo(file);
    }
  }

  private static void copyPermissions(Path from, Path to) throws IOException {
    PosixFileAttributeView source = Files.getFileAttributeView(from, PosixFileAttributeView.class);

    if (Objects.nonNull(source) && Files.exists(from)) {
      try {
        Files.setPosixFilePermissions(to, source.readAttributes().permissions());
      } catch (NoSuchFileException e) {
        // deleted in the meantime, use the default permissions
        LOGGER.trace("{} does not exist anymore", from);
      }
    }
  }
}
