/*
 * Copyright (C) from 2022 The Play Framework Contributors <https://github.com/playframework>, 2011-2021 Lightbend Inc. <https://www.lightbend.com>
 */

package play.dev.filewatch;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;

/** A polling Play watch service. Polls in the background. */
public class PollingFileWatchService implements FileWatchService {
  private final int pollDelayMillis;

  private volatile boolean stopped;

  public PollingFileWatchService(int pollDelayMillis) {
    this.pollDelayMillis = pollDelayMillis;
  }

  private static Iterable<File> listRecursively(Iterable<File> files) {
    var paths = new HashSet<File>();
    for (var file : files) {
      var root = file.toPath();
      try {
        Files.walkFileTree(
            root,
            new SimpleFileVisitor<>() {
              @Override
              public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return visitFile(dir, attrs);
              }

              @Override
              public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
                if (!path.equals(root)) {
                  paths.add(path.toFile());
                }
                return FileVisitResult.CONTINUE;
              }

              @Override
              public FileVisitResult postVisitDirectory(Path dir, IOException error)
                  throws IOException {
                return error == null ? FileVisitResult.CONTINUE : visitFileFailed(dir, error);
              }

              @Override
              public FileVisitResult visitFileFailed(Path path, IOException error)
                  throws IOException {
                // A file can disappear while we walk the directory.
                if (error instanceof NoSuchFileException) {
                  return FileVisitResult.CONTINUE;
                }
                return super.visitFileFailed(path, error);
              }
            });
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
    }
    return paths;
  }

  @Override
  public FileWatcher watch(Iterable<File> filesToWatch, Runnable onChange) {
    stopped = false;

    var thread =
        new Thread(
            () -> {
              var state = WatchState.empty();
              while (!stopped) {
                var result =
                    SourceModificationWatch.watch(
                        () -> PollingFileWatchService.listRecursively(filesToWatch),
                        pollDelayMillis,
                        state,
                        () -> stopped);
                if (result.isTriggered()) {
                  onChange.run();
                }
                state = result.getState();
              }
            },
            "play-watch-service");
    thread.setDaemon(true);
    thread.start();

    return () -> stopped = true;
  }

  public int getPollDelayMillis() {
    return pollDelayMillis;
  }
}
